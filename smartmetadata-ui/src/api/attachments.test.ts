/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { afterEach, describe, expect, it, vi } from 'vitest';
import { ASSET_TYPE_INLINE, uploadAsset } from './attachments';

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

describe('uploadAsset (official rest/assetAPI.ts uploadAsset)', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('POSTs multipart file, entityLink, and Inline assetType to /v1/attachments/upload', async () => {
    const fetchMock = vi.fn(async (_input: RequestInfo | URL, init?: RequestInit) => {
      const body = init?.body as FormData;
      expect(body.get('entityLink')).toBe('<#E::domain::Marketing::description>');
      expect(body.get('assetType')).toBe(ASSET_TYPE_INLINE);
      expect(body.get('file')).toBeInstanceOf(File);
      return jsonResponse({ url: '/api/v1/attachments/abc/download' });
    });
    vi.stubGlobal('fetch', fetchMock);
    const file = new File(['img'], 'cover.png', { type: 'image/png' });
    const result = await uploadAsset(file, '<#E::domain::Marketing::description>');
    expect(result.url).toBe('/api/v1/attachments/abc/download');
    expect(String(fetchMock.mock.calls[0]?.[0])).toContain('/v1/attachments/upload');
    expect((fetchMock.mock.calls[0]?.[1] as RequestInit).method).toBe('POST');
  });
});
