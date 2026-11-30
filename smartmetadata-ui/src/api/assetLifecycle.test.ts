/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { persistSession } from '@/auth/token';
import { deleteAsyncAsset, exportTableDetailsInCSV, restoreAsset } from './assetLifecycle';

function lastFetch(): { url: string; init?: RequestInit } {
  const mock = vi.mocked(fetch);
  const call = mock.mock.calls.at(-1);
  if (!call) {
    throw new Error('fetch was not called');
  }
  return { url: String(call[0]), init: call[1] };
}

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

describe('assetLifecycle', () => {
  beforeEach(() => {
    localStorage.clear();
    persistSession(localStorage, { accessToken: 'tok', tokenType: 'Bearer' });
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    localStorage.clear();
  });

  it('deletes a table asynchronously at /v1/tables/async/{id} with official query flags', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => jsonResponse({ jobId: 'job-1' })));
    await deleteAsyncAsset('table', 'tbl-1', { hardDelete: false, recursive: true });
    expect(lastFetch().url).toContain('/api/v1/tables/async/tbl-1');
    expect(lastFetch().url).toContain('hardDelete=false');
    expect(lastFetch().url).toContain('recursive=true');
    expect(lastFetch().init?.method).toBe('DELETE');
  });

  it('restores via PUT /v1/tables/restore with {id}', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (_input: RequestInfo | URL, init?: RequestInit) => {
        expect(JSON.parse(String(init?.body ?? '{}'))).toEqual({ id: 'tbl-1' });
        return jsonResponse({ version: 0.2 });
      }),
    );
    const body = await restoreAsset('table', 'tbl-1');
    expect(lastFetch().url).toContain('/api/v1/tables/restore');
    expect(lastFetch().init?.method).toBe('PUT');
    expect(body.version).toBe(0.2);
  });

  it('exports a table through GET /v1/tables/name/{fqn}/exportAsync', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => jsonResponse({ jobId: 'exp-1' })));
    const job = await exportTableDetailsInCSV('svc.db.schema.t');
    expect(lastFetch().url).toContain('/api/v1/tables/name/');
    expect(lastFetch().url).toContain('/exportAsync');
    expect(lastFetch().init?.method ?? 'GET').toBe('GET');
    expect(job.jobId).toBe('exp-1');
  });
});
