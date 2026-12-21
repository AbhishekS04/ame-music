// @vitest-environment happy-dom
import { describe, expect, it } from 'vitest';
import { safeDecodeURIComponent, safeStorageGet, safeStorageSet } from './safe';

describe('safe helpers', () => {
  it('decodes valid URI components and falls back on malformed percent-encoding', () => {
    expect(safeDecodeURIComponent('PL%20123')).toBe('PL 123');
    expect(safeDecodeURIComponent('%E0%A4%A')).toBe('%E0%A4%A');
    expect(safeDecodeURIComponent('%ZZ')).toBe('%ZZ');
  });

  it('swallows storage errors when storage throws', () => {
    const throwingStorage = {
      getItem: () => {
        throw new DOMException('SecurityError');
      },
      setItem: () => {
        throw new DOMException('QuotaExceededError');
      },
    } as unknown as Storage;

    expect(safeStorageGet(throwingStorage, 'key')).toBeNull();
    expect(() => safeStorageSet(throwingStorage, 'key', 'value')).not.toThrow();
  });
});
