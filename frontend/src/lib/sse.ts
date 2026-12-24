export interface ParsedSseEvent {
  event: string;
  data: string;
}

/**
 * Incremental parser for text/event-stream frames over fetch ReadableStream.
 * Supports Bearer Authorization cross-origin (Vercel -> Backend) without putting JWTs in URLs.
 */
export class SseFrameParser {
  private buffer = '';

  feed(chunk: string): ParsedSseEvent[] {
    this.buffer += chunk.replace(/\r\n/g, '\n');
    const events: ParsedSseEvent[] = [];
    let separatorIndex = this.buffer.indexOf('\n\n');

    while (separatorIndex !== -1) {
      const rawBlock = this.buffer.slice(0, separatorIndex);
      this.buffer = this.buffer.slice(separatorIndex + 2);
      const parsed = this.parseBlock(rawBlock);
      if (parsed) {
        events.push(parsed);
      }
      separatorIndex = this.buffer.indexOf('\n\n');
    }
    return events;
  }

  private parseBlock(block: string): ParsedSseEvent | null {
    let eventName = 'message';
    const dataLines: string[] = [];

    for (const line of block.split('\n')) {
      if (!line || line.startsWith(':')) {
        continue;
      }
      if (line.startsWith('event:')) {
        eventName = line.slice(6).trim();
      } else if (line.startsWith('data:')) {
        dataLines.push(line.slice(5).trimStart());
      }
    }

    if (dataLines.length === 0) {
      return null;
    }
    return {
      event: eventName,
      data: dataLines.join('\n'),
    };
  }
}

export interface StreamSubscription {
  close: () => void;
}

export function subscribeOrderTrackingStream(
  url: string,
  token: string,
  onEvent: (evt: ParsedSseEvent) => void,
  onStatusChange: (status: 'connecting' | 'connected' | 'reconnecting' | 'closed', message?: string) => void
): StreamSubscription {
  const controller = new AbortController();
  let stopped = false;

  const connect = async (attempt: number) => {
    if (stopped) return;
    onStatusChange(attempt === 0 ? 'connecting' : 'reconnecting');

    try {
      const response = await fetch(url, {
        method: 'GET',
        headers: {
          Authorization: `Bearer ${token}`,
          Accept: 'text/event-stream',
        },
        signal: controller.signal,
      });

      if (!response.ok || !response.body) {
        throw new Error(`Tracking stream returned HTTP ${response.status}`);
      }

      onStatusChange('connected');
      const reader = response.body.getReader();
      const decoder = new TextDecoder();
      const parser = new SseFrameParser();

      while (!stopped) {
        const { value, done } = await reader.read();
        if (done) break;
        const text = decoder.decode(value, { stream: true });
        for (const evt of parser.feed(text)) {
          onEvent(evt);
        }
      }

      if (!stopped) {
        setTimeout(() => void connect(attempt + 1), Math.min(5000, 1000 * (attempt + 1)));
      }
    } catch (err) {
      if (stopped || (err instanceof DOMException && err.name === 'AbortError')) {
        onStatusChange('closed');
        return;
      }
      const message = err instanceof Error ? err.message : 'Stream disconnected';
      onStatusChange('reconnecting', message);
      setTimeout(() => void connect(attempt + 1), Math.min(5000, 1500 * (attempt + 1)));
    }
  };

  void connect(0);

  return {
    close: () => {
      stopped = true;
      controller.abort();
      onStatusChange('closed');
    },
  };
}
