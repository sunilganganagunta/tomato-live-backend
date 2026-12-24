import { describe, expect, it } from 'vitest';
import { SseFrameParser } from './sse';

describe('SseFrameParser', () => {
  it('parses chunked SSE frames with event names and multi-line JSON payloads', () => {
    const parser = new SseFrameParser();

    const firstBatch = parser.feed(
      'event: initial_state\ndata: {"order_id":"123","status":"READY"}\n\nevent: rider_'
    );
    expect(firstBatch).toHaveLength(1);
    expect(firstBatch[0]).toEqual({
      event: 'initial_state',
      data: '{"order_id":"123","status":"READY"}',
    });

    const secondBatch = parser.feed(
      'location\ndata: {"lat":12.9716,"lng":77.5946}\n\n'
    );
    expect(secondBatch).toHaveLength(1);
    expect(secondBatch[0].event).toBe('rider_location');
    expect(JSON.parse(secondBatch[0].data)).toEqual({ lat: 12.9716, lng: 77.5946 });
  });

  it('ignores heartbeat comments and defaults unnamed frames to message', () => {
    const parser = new SseFrameParser();
    const events = parser.feed(': heartbeat\n\ndata: {"eta_minutes":7}\n\n');
    expect(events).toEqual([{ event: 'message', data: '{"eta_minutes":7}' }]);
  });
});
