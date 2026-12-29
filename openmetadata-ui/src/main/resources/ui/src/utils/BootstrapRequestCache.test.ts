/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

import {
  BootstrapCacheOptions,
  BOOTSTRAP_CACHE_MAX_ENTRIES,
  clearBootstrapMemoryCacheForTests,
  getCachedBootstrapRequest,
  invalidateBootstrapRequest,
} from './BootstrapRequestCache';

// Caches `count` distinct keys, each read one millisecond after the last so that
// least-recently-used order is unambiguous.
const fillCache = async (
  prefix: string,
  count: number,
  clock: { now: number },
  cache = { getCachedBootstrapRequest }
) => {
  for (let index = 0; index < count; index++) {
    clock.now += 1;
    await cache.getCachedBootstrapRequest(
      `${prefix}:${index}`,
      () => Promise.resolve(index),
      { now: () => clock.now }
    );
  }
};

describe('BootstrapRequestCache', () => {
  beforeEach(() => {
    invalidateBootstrapRequest();
    window.sessionStorage.clear();
  });

  it('dedupes concurrent requests for the same key', async () => {
    let resolveFetcher: (value: string) => void = jest.fn();
    const fetcher = jest.fn(
      () =>
        new Promise<string>((resolve) => {
          resolveFetcher = resolve;
        })
    );

    const first = getCachedBootstrapRequest('bootstrap:dedupe', fetcher);
    const second = getCachedBootstrapRequest('bootstrap:dedupe', fetcher);

    resolveFetcher('ready');

    await expect(Promise.all([first, second])).resolves.toEqual([
      'ready',
      'ready',
    ]);
    expect(fetcher).toHaveBeenCalledTimes(1);
  });

  it('reuses sessionStorage values after memory invalidation', async () => {
    const fetcher = jest.fn().mockResolvedValue({ version: '1.0.0' });

    await expect(
      getCachedBootstrapRequest('bootstrap:version', fetcher)
    ).resolves.toEqual({ version: '1.0.0' });

    // Simulate a reload where memory is cold but sessionStorage remains.
    clearBootstrapMemoryCacheForTests();

    await expect(
      getCachedBootstrapRequest('bootstrap:version', fetcher)
    ).resolves.toEqual({ version: '1.0.0' });
    expect(fetcher).toHaveBeenCalledTimes(1);
  });

  it('returns stale data immediately and refreshes in the background', async () => {
    let now = 1_000;
    const fetcher = jest
      .fn()
      .mockResolvedValueOnce('initial')
      .mockResolvedValueOnce('refreshed');

    await expect(
      getCachedBootstrapRequest('bootstrap:swr', fetcher, {
        now: () => now,
        staleWhileRevalidateMs: 10_000,
        ttlMs: 100,
      })
    ).resolves.toBe('initial');

    now = 1_500;

    await expect(
      getCachedBootstrapRequest('bootstrap:swr', fetcher, {
        now: () => now,
        staleWhileRevalidateMs: 10_000,
        ttlMs: 100,
      })
    ).resolves.toBe('initial');

    await Promise.resolve();

    expect(fetcher).toHaveBeenCalledTimes(2);
  });

  it('evicts the least recently used entry beyond BOOTSTRAP_CACHE_MAX_ENTRIES', async () => {
    const clock = { now: 0 };
    const options: BootstrapCacheOptions = { now: () => clock.now };
    await getCachedBootstrapRequest(
      'bootstrap:oldest',
      () => Promise.resolve('oldest'),
      options
    );

    await fillCache('bootstrap:newer', BOOTSTRAP_CACHE_MAX_ENTRIES, clock);

    const refetchOldest = jest.fn().mockResolvedValue('oldest-again');
    const refetchNewest = jest.fn().mockResolvedValue('newest-again');

    await expect(
      getCachedBootstrapRequest('bootstrap:oldest', refetchOldest, options)
    ).resolves.toBe('oldest-again');
    await expect(
      getCachedBootstrapRequest(
        `bootstrap:newer:${BOOTSTRAP_CACHE_MAX_ENTRIES - 1}`,
        refetchNewest,
        options
      )
    ).resolves.toBe(BOOTSTRAP_CACHE_MAX_ENTRIES - 1);
    expect(refetchNewest).not.toHaveBeenCalled();
  });

  it('evicts beyond BOOTSTRAP_CACHE_MAX_ENTRIES when saved entries are read back into memory', async () => {
    const clock = { now: 0 };
    const options: BootstrapCacheOptions = { now: () => clock.now };
    await fillCache('saved', BOOTSTRAP_CACHE_MAX_ENTRIES, clock);
    clearBootstrapMemoryCacheForTests();

    const settingsFetcher = jest.fn().mockResolvedValue('lineage');
    const settingsOptions: BootstrapCacheOptions = {
      ...options,
      persist: false,
    };
    clock.now += 1;
    await getCachedBootstrapRequest(
      'settings:lineage',
      settingsFetcher,
      settingsOptions
    );

    const savedFetcher = jest.fn();
    for (let index = 0; index < BOOTSTRAP_CACHE_MAX_ENTRIES; index++) {
      clock.now += 1;

      await expect(
        getCachedBootstrapRequest(`saved:${index}`, savedFetcher, options)
      ).resolves.toBe(index);
    }

    await getCachedBootstrapRequest(
      'settings:lineage',
      settingsFetcher,
      settingsOptions
    );

    expect(savedFetcher).not.toHaveBeenCalled();
    expect(settingsFetcher).toHaveBeenCalledTimes(2);
  });

  it('invalidates by prefix', async () => {
    const fetcher = jest.fn().mockResolvedValue('value');

    await getCachedBootstrapRequest('bootstrap:settings:lineage', fetcher);
    invalidateBootstrapRequest('bootstrap:settings');

    await getCachedBootstrapRequest('bootstrap:settings:lineage', fetcher);

    expect(fetcher).toHaveBeenCalledTimes(2);
  });

  it('keeps entries with persist: false out of session storage', async () => {
    const fetcher = jest.fn().mockResolvedValue({ version: 1 });

    await getCachedBootstrapRequest('settings:lineage', fetcher, {
      persist: false,
    });
    await getCachedBootstrapRequest('settings:lineage', fetcher, {
      persist: false,
    });

    expect(fetcher).toHaveBeenCalledTimes(1);
    expect(Object.keys(window.sessionStorage)).toEqual([]);
  });

  it('does not write session storage on a memory hit', async () => {
    const fetcher = jest.fn().mockResolvedValue({ version: 1 });
    await getCachedBootstrapRequest('version', fetcher);
    const setItem = jest.spyOn(Storage.prototype, 'setItem');

    await getCachedBootstrapRequest('version', fetcher);

    expect(setItem).not.toHaveBeenCalled();

    setItem.mockRestore();
  });
});

interface Deferred<T> {
  promise: Promise<T>;
  resolve: (value: T) => void;
  reject: (error: Error) => void;
}

const deferred = <T>(): Deferred<T> => {
  let resolve: (value: T) => void = jest.fn();
  let reject: (error: Error) => void = jest.fn();
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });

  return { promise, reject, resolve };
};

// A fetcher whose responses the test delivers one by one, in any order.
const controlledFetcher = <T>() => {
  const calls: Deferred<T>[] = [];
  const fetcher = jest.fn(() => {
    const call = deferred<T>();
    calls.push(call);

    return call.promise;
  });

  return { calls, fetcher };
};

// Timers are faked globally, so settle pending promise callbacks with microtasks.
const flushPromises = async () => {
  for (let tick = 0; tick < 10; tick++) {
    await Promise.resolve();
  }
};

const STORAGE_PREFIX = 'openmetadata.bootstrapRequestCache:';

const storedKeys = () =>
  Object.keys(window.sessionStorage).filter((key) =>
    key.startsWith(STORAGE_PREFIX)
  );

describe('BootstrapRequestCache with requests in flight', () => {
  beforeEach(() => {
    invalidateBootstrapRequest();
    window.sessionStorage.clear();
  });

  it('starts a new request after invalidating a key whose first request is still in flight', async () => {
    const { calls, fetcher } = controlledFetcher<{ version: number }>();

    const beforeSave = getCachedBootstrapRequest('settings:lineage', fetcher);
    invalidateBootstrapRequest('settings:lineage');
    const afterSave = getCachedBootstrapRequest('settings:lineage', fetcher);

    expect(fetcher).toHaveBeenCalledTimes(2);

    calls[0].resolve({ version: 0 });
    calls[1].resolve({ version: 1 });

    await expect(beforeSave).resolves.toEqual({ version: 0 });
    await expect(afterSave).resolves.toEqual({ version: 1 });
    await expect(
      getCachedBootstrapRequest('settings:lineage', fetcher)
    ).resolves.toEqual({ version: 1 });
  });

  it('does not cache a response that was requested before an invalidation', async () => {
    let now = 0;
    const options = { now: () => now };
    const { calls, fetcher } = controlledFetcher<{ version: number }>();

    const initial = getCachedBootstrapRequest(
      'settings:search',
      fetcher,
      options
    );
    calls[0].resolve({ version: 0 });
    await initial;

    now = 5 * 60 * 1000 + 1;
    // Stale: served from cache while a background refresh starts.
    await getCachedBootstrapRequest('settings:search', fetcher, options);
    invalidateBootstrapRequest('settings:search');
    calls[1].resolve({ version: 0 });
    await flushPromises();

    const afterSave = getCachedBootstrapRequest(
      'settings:search',
      fetcher,
      options
    );

    expect(fetcher).toHaveBeenCalledTimes(3);

    calls[2].resolve({ version: 1 });

    await expect(afterSave).resolves.toEqual({ version: 1 });
    expect(
      JSON.parse(
        window.sessionStorage.getItem(`${STORAGE_PREFIX}settings:search`) ??
          '{}'
      ).value
    ).toEqual({ version: 1 });
  });

  it('keeps the newer request registered when an older one settles', async () => {
    const { calls, fetcher } = controlledFetcher<{ version: number }>();

    const older = getCachedBootstrapRequest('version', fetcher).catch(
      () => 'failed'
    );
    invalidateBootstrapRequest();
    const newer = getCachedBootstrapRequest('version', fetcher);
    calls[0].reject(new Error('503'));
    await flushPromises();
    const joined = getCachedBootstrapRequest('version', fetcher);

    expect(fetcher).toHaveBeenCalledTimes(2);

    calls[1].resolve({ version: 1 });

    await expect(older).resolves.toBe('failed');
    await expect(newer).resolves.toEqual({ version: 1 });
    await expect(joined).resolves.toEqual({ version: 1 });
  });

  it('never replaces a newer cached value with an older response', async () => {
    const { calls, fetcher } = controlledFetcher<{ version: number }>();

    const older = getCachedBootstrapRequest('settings:lineage', fetcher);
    invalidateBootstrapRequest();
    const newer = getCachedBootstrapRequest('settings:lineage', fetcher);
    calls[1].resolve({ version: 1 });
    await newer;
    calls[0].resolve({ version: 0 });
    await older;

    await expect(
      getCachedBootstrapRequest('settings:lineage', fetcher)
    ).resolves.toEqual({ version: 1 });
  });

  it('keeps a background refresh registered when its key is evicted', async () => {
    const clock = { now: 0 };
    const options: BootstrapCacheOptions = { now: () => clock.now };
    const a = controlledFetcher<string>();

    const initial = getCachedBootstrapRequest('a', a.fetcher, options);
    a.calls[0].resolve('a0');
    await initial;
    clock.now = 5 * 60 * 1000 + 1;
    // Stale: served from cache while a background refresh of `a` starts.
    await getCachedBootstrapRequest('a', a.fetcher, options);

    // Newer keys push `a` out while its refresh is still in flight.
    await fillCache('b', BOOTSTRAP_CACHE_MAX_ENTRIES, clock);

    const readA = getCachedBootstrapRequest('a', a.fetcher, options);

    expect(a.fetcher).toHaveBeenCalledTimes(2);

    a.calls[1].resolve('a1');

    await expect(readA).resolves.toBe('a1');
  });

  it('keeps sessionStorage within BOOTSTRAP_CACHE_MAX_ENTRIES and drops expired items across reloads', async () => {
    const clock = { now: 0 };
    let cache = await import('./BootstrapRequestCache');

    // Each page load starts with an empty memory cache but the same sessionStorage.
    for (let load = 0; load < 3; load++) {
      jest.isolateModules(() => {
        cache = jest.requireActual('./BootstrapRequestCache');
      });
      await fillCache(
        `load:${load}`,
        BOOTSTRAP_CACHE_MAX_ENTRIES,
        clock,
        cache
      );

      expect(storedKeys()).toHaveLength(BOOTSTRAP_CACHE_MAX_ENTRIES);
    }

    clock.now += 2 * 60 * 60 * 1000;
    jest.isolateModules(() => {
      cache = jest.requireActual('./BootstrapRequestCache');
    });
    await cache.getCachedBootstrapRequest(
      'version',
      () => Promise.resolve('1.0.0'),
      { now: () => clock.now }
    );

    expect(storedKeys()).toEqual([`${STORAGE_PREFIX}version`]);
  });

  it('fails waiting callers and releases the key when a request never settles', async () => {
    const hung = jest.fn((signal: AbortSignal) => {
      const call = deferred<string>();
      signal.addEventListener('abort', () => call.reject(new Error('aborted')));

      return call.promise;
    });
    const options = { requestTimeoutMs: 1000 };

    const first = getCachedBootstrapRequest('config:auth', hung, options);
    const second = getCachedBootstrapRequest('config:auth', hung, options);
    jest.advanceTimersByTime(1000);

    await expect(first).rejects.toThrow('timed out');
    await expect(second).rejects.toThrow('timed out');
    expect(hung.mock.calls[0][0].aborted).toBe(true);

    const retry = getCachedBootstrapRequest(
      'config:auth',
      () => Promise.resolve('ok'),
      options
    );

    await expect(retry).resolves.toBe('ok');
  });

  it('tracks at most BOOTSTRAP_CACHE_MAX_ENTRIES requests and lets extra reads through', async () => {
    const slow = Array.from({ length: BOOTSTRAP_CACHE_MAX_ENTRIES }, () =>
      deferred<string>()
    );
    const tracked = slow.map((call, index) =>
      getCachedBootstrapRequest(`slow:${index}`, () => call.promise)
    );
    const extra = jest.fn().mockResolvedValue('extra');

    await expect(getCachedBootstrapRequest('extra', extra)).resolves.toBe(
      'extra'
    );
    await expect(getCachedBootstrapRequest('extra', extra)).resolves.toBe(
      'extra'
    );

    expect(extra).toHaveBeenCalledTimes(2);

    // Requests that hold a slot are still shared.
    const duplicate = jest.fn();
    const shared = getCachedBootstrapRequest('slow:0', duplicate);
    slow.forEach((call) => call.resolve('slow'));

    await expect(shared).resolves.toBe('slow');

    await Promise.all(tracked);

    expect(duplicate).not.toHaveBeenCalled();

    // The slots are free again, so the key is cached as usual.
    await getCachedBootstrapRequest('extra', extra);
    await getCachedBootstrapRequest('extra', extra);

    expect(extra).toHaveBeenCalledTimes(3);
  });

  it('serves a stale value without refreshing while every request slot is taken', async () => {
    const clock = { now: 1_000 };
    const options = { now: () => clock.now, ttlMs: 100 };
    const fetcher = jest.fn().mockResolvedValue('stale');
    await getCachedBootstrapRequest('config:rdf', fetcher, options);

    const slow = Array.from({ length: BOOTSTRAP_CACHE_MAX_ENTRIES }, () =>
      deferred<string>()
    );
    const tracked = slow.map((call, index) =>
      getCachedBootstrapRequest(`slow:${index}`, () => call.promise)
    );
    clock.now += 200;

    await expect(
      getCachedBootstrapRequest('config:rdf', fetcher, options)
    ).resolves.toBe('stale');
    expect(fetcher).toHaveBeenCalledTimes(1);

    slow.forEach((call) => call.resolve('slow'));
    await Promise.all(tracked);
  });
});
