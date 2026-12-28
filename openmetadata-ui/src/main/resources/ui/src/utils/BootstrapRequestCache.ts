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

export interface BootstrapCacheOptions {
  now?: () => number;
  // false keeps the entry in memory only, so a page reload always refetches it.
  persist?: boolean;
  requestTimeoutMs?: number;
  staleWhileRevalidateMs?: number;
  ttlMs?: number;
}

export type BootstrapFetcher<T> = (signal: AbortSignal) => Promise<T>;

interface BootstrapCacheEntry<T> {
  expiresAt: number;
  lastAccessedAt: number;
  staleUntil: number;
  value?: T;
}

interface PendingRequest<T> {
  // Identifies the request that owns the key.
  response: Promise<T>;
  // What callers share: settles after the response has been cached.
  result: Promise<T>;
}

const BOOTSTRAP_CACHE_PREFIX = 'openmetadata.bootstrapRequestCache:';
const DEFAULT_TTL_MS = 5 * 60 * 1000;
const DEFAULT_STALE_WHILE_REVALIDATE_MS = 60 * 60 * 1000;

export const BOOTSTRAP_CACHE_MAX_ENTRIES = 150;
const DEFAULT_REQUEST_TIMEOUT_MS = 30 * 1000;
const memoryCache = new Map<string, BootstrapCacheEntry<unknown>>();
const pendingRequests = new Map<string, PendingRequest<unknown>>();

// A read that finds no free slot still runs, but is neither shared nor cached: without a slot,
// invalidation could not detach it.
const hasPendingCapacity = () =>
  pendingRequests.size < BOOTSTRAP_CACHE_MAX_ENTRIES;

const getNow = (options?: BootstrapCacheOptions) =>
  options?.now?.() ?? Date.now();

const getSessionStorage = (): Storage | undefined => {
  try {
    return globalThis.window?.sessionStorage;
  } catch {
    return undefined;
  }
};

const hasCachedValue = <T>(
  entry: BootstrapCacheEntry<T>
): entry is BootstrapCacheEntry<T> & { value: T } =>
  Object.prototype.hasOwnProperty.call(entry, 'value');

const storageKey = (key: string) => `${BOOTSTRAP_CACHE_PREFIX}${key}`;

const readStoredEntry = <T>(
  key: string,
  options?: BootstrapCacheOptions
): BootstrapCacheEntry<T> | undefined => {
  const storage = getSessionStorage();
  if (!storage) {
    return undefined;
  }

  try {
    const raw = storage.getItem(storageKey(key));
    if (!raw) {
      return undefined;
    }

    const parsed = JSON.parse(raw) as Partial<BootstrapCacheEntry<T>>;
    if (
      typeof parsed.expiresAt !== 'number' ||
      typeof parsed.staleUntil !== 'number' ||
      parsed.staleUntil <= getNow(options) ||
      !Object.prototype.hasOwnProperty.call(parsed, 'value')
    ) {
      storage.removeItem(storageKey(key));

      return undefined;
    }

    return {
      expiresAt: parsed.expiresAt,
      lastAccessedAt:
        typeof parsed.lastAccessedAt === 'number'
          ? parsed.lastAccessedAt
          : getNow(options),
      staleUntil: parsed.staleUntil,
      value: parsed.value as T,
    };
  } catch {
    return undefined;
  }
};

const writeStoredEntry = <T>(key: string, entry: BootstrapCacheEntry<T>) => {
  if (!hasCachedValue(entry)) {
    return;
  }

  const storage = getSessionStorage();
  if (!storage) {
    return;
  }

  try {
    storage.setItem(
      storageKey(key),
      JSON.stringify({
        expiresAt: entry.expiresAt,
        lastAccessedAt: entry.lastAccessedAt,
        staleUntil: entry.staleUntil,
        value: entry.value,
      })
    );
  } catch {
    // Storage can be disabled or full; in-memory cache and request dedupe still work.
  }
};

const listStoredEntries = (storage: Storage) =>
  Object.keys(storage)
    .filter((key) => key.startsWith(BOOTSTRAP_CACHE_PREFIX))
    .map((key) => {
      try {
        const parsed = JSON.parse(storage.getItem(key) ?? '') as Partial<
          BootstrapCacheEntry<unknown>
        >;

        return {
          key,
          lastAccessedAt: Number(parsed.lastAccessedAt) || 0,
          staleUntil: Number(parsed.staleUntil) || 0,
        };
      } catch {
        return { key, lastAccessedAt: 0, staleUntil: 0 };
      }
    });

/**
 * sessionStorage outlives the in-memory map across page loads, so it is bounded on its own:
 * expired items go first, then the least recently used beyond BOOTSTRAP_CACHE_MAX_ENTRIES.
 */
const pruneStoredEntries = (options?: BootstrapCacheOptions) => {
  const storage = getSessionStorage();
  if (storage) {
    try {
      const now = getNow(options);
      const entries = listStoredEntries(storage);
      const expired = entries.filter((entry) => entry.staleUntil <= now);
      const live = entries
        .filter((entry) => entry.staleUntil > now)
        .sort((first, second) => first.lastAccessedAt - second.lastAccessedAt);
      const overflow = live.slice(
        0,
        Math.max(0, live.length - BOOTSTRAP_CACHE_MAX_ENTRIES)
      );
      [...expired, ...overflow].forEach(({ key }) => storage.removeItem(key));
    } catch {
      // Storage can be disabled; the in-memory cache stays bounded on its own.
    }
  }
};

const removeStoredEntry = (key: string) => {
  const storage = getSessionStorage();
  if (!storage) {
    return;
  }

  try {
    storage.removeItem(storageKey(key));
  } catch {
    // ignore
  }
};

const isPersisted = (options?: BootstrapCacheOptions) =>
  options?.persist !== false;

const evictOverflowEntries = () => {
  const oldestFirst = Array.from(memoryCache.entries())
    .sort(
      ([, first], [, second]) => first.lastAccessedAt - second.lastAccessedAt
    )
    .map(([key]) => key);

  for (const key of oldestFirst) {
    if (memoryCache.size > BOOTSTRAP_CACHE_MAX_ENTRIES) {
      memoryCache.delete(key);
      removeStoredEntry(key);
    }
  }
};

/**
 * A memory hit only refreshes lastAccessedAt in memory: rewriting sessionStorage on every hit
 * costs a serialisation per read and could re-add an item that pruning just removed. The stored
 * copy is rewritten when it is read back into memory and on every publish.
 */
const getCachedEntry = <T>(key: string, options?: BootstrapCacheOptions) => {
  const entry = memoryCache.get(key) as BootstrapCacheEntry<T> | undefined;
  if (entry) {
    entry.lastAccessedAt = getNow(options);

    return entry;
  }

  const storedEntry = isPersisted(options)
    ? readStoredEntry<T>(key, options)
    : undefined;
  if (storedEntry) {
    storedEntry.lastAccessedAt = getNow(options);
    memoryCache.set(key, storedEntry);
    writeStoredEntry(key, storedEntry);
    evictOverflowEntries();
  }

  return storedEntry;
};

const clearStoredEntries = (keyOrPrefix?: string) => {
  const storage = getSessionStorage();
  if (!storage) {
    return;
  }

  const keyPrefix = keyOrPrefix
    ? storageKey(keyOrPrefix)
    : BOOTSTRAP_CACHE_PREFIX;

  try {
    Object.keys(storage).forEach((key) => {
      if (key === keyPrefix || key.startsWith(keyPrefix)) {
        storage.removeItem(key);
      }
    });
  } catch {
    // ignore
  }
};

const withTimeout = <T>(
  key: string,
  fetcher: BootstrapFetcher<T>,
  timeoutMs: number
): Promise<T> => {
  const controller = new AbortController();
  let timer: ReturnType<typeof setTimeout>;
  const timeout = new Promise<never>((_, reject) => {
    timer = setTimeout(() => {
      reject(
        new Error(`Bootstrap request ${key} timed out after ${timeoutMs} ms`)
      );
      controller.abort();
    }, timeoutMs);
  });

  const response = new Promise<T>((resolve) =>
    resolve(fetcher(controller.signal))
  );

  return Promise.race([response, timeout]).finally(() => clearTimeout(timer));
};

const refreshBootstrapRequest = async <T>(
  key: string,
  fetcher: BootstrapFetcher<T>,
  options: Required<
    Pick<BootstrapCacheOptions, 'staleWhileRevalidateMs' | 'ttlMs'>
  > &
    BootstrapCacheOptions
) => {
  const pending = pendingRequests.get(key) as PendingRequest<T> | undefined;
  if (pending) {
    return pending.result;
  }

  const response = withTimeout(
    key,
    fetcher,
    options.requestTimeoutMs ?? DEFAULT_REQUEST_TIMEOUT_MS
  );
  const ownsKey = () => pendingRequests.get(key)?.response === response;
  const result = response.then(
    (value) => {
      if (ownsKey()) {
        pendingRequests.delete(key);
        const completedAt = getNow(options);
        const entry = {
          expiresAt: completedAt + options.ttlMs,
          lastAccessedAt: completedAt,
          staleUntil:
            completedAt + options.ttlMs + options.staleWhileRevalidateMs,
          value,
        };

        memoryCache.set(key, entry);
        if (isPersisted(options)) {
          writeStoredEntry(key, entry);
        }
        evictOverflowEntries();
        pruneStoredEntries(options);
      }

      return value;
    },
    (error) => {
      if (ownsKey()) {
        pendingRequests.delete(key);
      }

      throw error;
    }
  );

  if (hasPendingCapacity()) {
    pendingRequests.set(key, { response, result });
  }

  return result;
};

/**
 * Returns the cached value for `key`, or the result of `fetcher`.
 *
 * Concurrent callers share one request. A request only publishes its value while it still
 * owns the key: invalidation detaches in-flight requests, so a response read before a write
 * can never be cached after the write's invalidation. The fetcher is aborted, and its callers
 * rejected, after `requestTimeoutMs`, so a stalled request cannot pin the key. At most
 * BOOTSTRAP_CACHE_MAX_ENTRIES requests are tracked; reads beyond that go straight to the fetcher.
 */
export const getCachedBootstrapRequest = async <T>(
  key: string,
  fetcher: BootstrapFetcher<T>,
  options?: BootstrapCacheOptions
): Promise<T> => {
  const now = getNow(options);
  const ttlMs = options?.ttlMs ?? DEFAULT_TTL_MS;
  const staleWhileRevalidateMs =
    options?.staleWhileRevalidateMs ?? DEFAULT_STALE_WHILE_REVALIDATE_MS;
  const entry = getCachedEntry<T>(key, options);

  if (entry && hasCachedValue(entry)) {
    if (entry.expiresAt > now) {
      return entry.value;
    }

    if (entry.staleUntil > now) {
      if (!pendingRequests.has(key) && hasPendingCapacity()) {
        void refreshBootstrapRequest(key, fetcher, {
          ...options,
          staleWhileRevalidateMs,
          ttlMs,
        }).catch(() => undefined);
      }

      return entry.value;
    }
  }

  return refreshBootstrapRequest(key, fetcher, {
    ...options,
    staleWhileRevalidateMs,
    ttlMs,
  });
};

export const invalidateBootstrapRequest = (keyOrPrefix?: string) => {
  if (!keyOrPrefix) {
    memoryCache.clear();
    pendingRequests.clear();
    clearStoredEntries();

    return;
  }

  const keys = new Set([...memoryCache.keys(), ...pendingRequests.keys()]);
  keys.forEach((key) => {
    if (key.startsWith(keyOrPrefix)) {
      memoryCache.delete(key);
      pendingRequests.delete(key);
    }
  });
  clearStoredEntries(keyOrPrefix);
};

export const clearBootstrapMemoryCacheForTests = () => {
  memoryCache.clear();
  pendingRequests.clear();
};
