import { describe, expect, it } from 'vitest';
import { resolveApiBaseUrl } from './api';

describe('resolveApiBaseUrl', () => {
  it('defaults to localhost only during local development', () => {
    expect(resolveApiBaseUrl(undefined, true)).toBe('http://localhost:8080');
    expect(resolveApiBaseUrl('', true)).toBe('http://localhost:8080');
  });

  it('refuses localhost and unset/placeholder URLs in production builds', () => {
    expect(resolveApiBaseUrl(undefined, false)).toBeNull();
    expect(resolveApiBaseUrl('', false)).toBeNull();
    expect(resolveApiBaseUrl('http://localhost:8080', false)).toBeNull();
    expect(resolveApiBaseUrl('http://127.0.0.1:8080', false)).toBeNull();
    expect(resolveApiBaseUrl('https://backend-pending.tomatolive.invalid', false)).toBeNull();
  });

  it('returns trimmed HTTPS URL when configured for production', () => {
    expect(resolveApiBaseUrl('https://api.tomatolive.example.com/', false)).toBe(
      'https://api.tomatolive.example.com'
    );
  });
});
