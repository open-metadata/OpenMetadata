/*
 *  Copyright 2025 Collate.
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
  clearOidcToken,
  getOidcToken,
  getRefreshToken,
  isApiOnlyToken,
  isOidcTokenStoreEmpty,
  isServiceWorkerAvailable,
  resetSwTokenStorageState,
  setApiOnlyTokenListener,
  setOidcToken,
  setOidcTokenStrict,
  setRefreshToken,
} from './SwTokenStorageUtils';

// Mock SwTokenStorage
const mockSetItem = jest.fn();
const mockGetItem = jest.fn();
const mockRemoveItem = jest.fn();

jest.mock('./SwTokenStorage', () => ({
  swTokenStorage: {
    setItem: (key: string, value: string) => mockSetItem(key, value),
    getItem: (key: string) => mockGetItem(key),
    removeItem: (key: string) => mockRemoveItem(key),
  },
}));

// Mock navigator and localStorage for browser environment simulation
interface MockNavigator {
  serviceWorker?: Record<string, unknown>;
}

interface MockWindow {
  indexedDB?: Record<string, unknown>;
}

const mockNavigator: MockNavigator = {
  serviceWorker: {},
};

const mockLocalStorage = {
  getItem: jest.fn(),
  setItem: jest.fn(),
  removeItem: jest.fn(),
};

Object.defineProperty(global, 'navigator', {
  value: mockNavigator,
  writable: true,
});

Object.defineProperty(global, 'localStorage', {
  value: mockLocalStorage,
  writable: true,
});

Object.defineProperty(global, 'window', {
  value: {
    indexedDB: {},
  } as MockWindow,
  writable: true,
});

const tokenWith = (claims: Record<string, unknown>) =>
  `e30.${btoa(JSON.stringify(claims))}.sig`;

describe('SwTokenStorageUtils', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    resetSwTokenStorageState();
  });

  describe('isServiceWorkerAvailable', () => {
    it('should return true when both serviceWorker and indexedDB are available', () => {
      mockNavigator.serviceWorker = {};
      (global.window as unknown as MockWindow).indexedDB = {};

      const result = isServiceWorkerAvailable();

      expect(result).toBe(true);
    });

    it('should return false when serviceWorker is not available', () => {
      delete mockNavigator.serviceWorker;
      (global.window as unknown as MockWindow).indexedDB = {};

      const result = isServiceWorkerAvailable();

      expect(result).toBe(false);
    });

    it('should return false when indexedDB is not available', () => {
      mockNavigator.serviceWorker = {};
      delete (global.window as unknown as MockWindow).indexedDB;

      const result = isServiceWorkerAvailable();

      expect(result).toBe(false);
    });

    it('should return false when neither serviceWorker nor indexedDB are available', () => {
      delete mockNavigator.serviceWorker;
      delete (global.window as unknown as MockWindow).indexedDB;

      const result = isServiceWorkerAvailable();

      expect(result).toBe(false);
    });
  });

  describe('getOidcToken', () => {
    beforeEach(() => {
      // Reset environment for each test
      mockNavigator.serviceWorker = {};
      (global.window as unknown as MockWindow).indexedDB = {};
    });

    it('should return token from service worker when available', async () => {
      const mockToken = 'test-oidc-token';
      const mockAppState = JSON.stringify({ primary: mockToken });
      mockGetItem.mockResolvedValue(mockAppState);

      const result = await getOidcToken();

      expect(mockGetItem).toHaveBeenCalledWith('app_state');
      expect(result).toBe(mockToken);
    });

    it('should return empty string when no token exists in service worker', async () => {
      const mockAppState = JSON.stringify({});
      mockGetItem.mockResolvedValue(mockAppState);

      const result = await getOidcToken();

      expect(result).toBe('');
    });

    it('should return empty string when app state is null', async () => {
      mockGetItem.mockResolvedValue(null);

      const result = await getOidcToken();

      expect(result).toBe('');
    });

    it('should fallback to localStorage when service worker is not available', async () => {
      delete mockNavigator.serviceWorker;
      const mockToken = 'test-oidc-token';
      const mockAppState = JSON.stringify({ primary: mockToken });
      mockLocalStorage.getItem.mockReturnValue(mockAppState);

      const result = await getOidcToken();

      expect(mockLocalStorage.getItem).toHaveBeenCalledWith('app_state');
      expect(result).toBe(mockToken);
    });

    it('should return empty string when service worker throws error', async () => {
      mockGetItem.mockRejectedValue(new Error('Service worker error'));

      const result = await getOidcToken();

      expect(result).toBe('');
    });

    it('should handle malformed JSON gracefully', async () => {
      mockGetItem.mockResolvedValue('invalid-json');

      const result = await getOidcToken();

      expect(result).toBe('');
    });

    it('drops an API-only token, clearing it and signing out once', async () => {
      const onRejected = jest.fn();
      setApiOnlyTokenListener(onRejected);
      const botToken = tokenWith({ isBot: true, tokenType: 'BOT' });
      mockGetItem.mockResolvedValue(JSON.stringify({ primary: botToken }));
      mockRemoveItem.mockResolvedValue(undefined);

      const results = await Promise.all([getOidcToken(), getOidcToken()]);
      setApiOnlyTokenListener();

      expect(results).toEqual(['', '']);
      expect(mockRemoveItem).toHaveBeenCalledWith('app_state');
      expect(onRejected).toHaveBeenCalledTimes(1);
    });
  });

  describe('isOidcTokenStoreEmpty', () => {
    beforeEach(() => {
      mockNavigator.serviceWorker = {};
      (global.window as unknown as MockWindow).indexedDB = {};
    });

    it.each([
      ['no app state', null],
      ['app state without a token', JSON.stringify({})],
    ])('is true when the service worker holds %s', async (_, stored) => {
      mockGetItem.mockResolvedValue(stored);

      await expect(isOidcTokenStoreEmpty()).resolves.toBe(true);
    });

    it('is false when the service worker holds a token', async () => {
      mockGetItem.mockResolvedValue(JSON.stringify({ primary: 'token' }));

      await expect(isOidcTokenStoreEmpty()).resolves.toBe(false);
    });

    it.each([
      ['the read fails', () => mockGetItem.mockRejectedValue(new Error('sw'))],
      ['the state is unparsable', () => mockGetItem.mockResolvedValue('{bad')],
    ])('is false (unknown) when %s', async (_, arrange) => {
      arrange();

      await expect(isOidcTokenStoreEmpty()).resolves.toBe(false);
    });

    it('is false once the service worker is broken, even with an empty in-memory fallback', async () => {
      mockGetItem.mockRejectedValueOnce(new Error('sw'));
      await getOidcToken();
      mockGetItem.mockResolvedValue(null);

      await expect(isOidcTokenStoreEmpty()).resolves.toBe(false);
      expect(mockGetItem).toHaveBeenCalledTimes(1);
    });

    it('reads localStorage when no service worker is available', async () => {
      delete mockNavigator.serviceWorker;
      mockLocalStorage.getItem.mockReturnValue(null);

      await expect(isOidcTokenStoreEmpty()).resolves.toBe(true);
      expect(mockLocalStorage.getItem).toHaveBeenCalledWith('app_state');
    });
  });

  describe('isApiOnlyToken', () => {
    it.each([
      [{ isBot: true, tokenType: 'BOT' }],
      [{ isBot: false, tokenType: 'BOT' }],
      [{ isBot: false, tokenType: 'PERSONAL_ACCESS' }],
    ])('rejects %j', (claims) => {
      expect(isApiOnlyToken(tokenWith(claims))).toBe(true);
    });

    it.each([[{ isBot: false, tokenType: 'OM_USER' }], [{ sub: 'sso-user' }]])(
      'allows %j',
      (claims) => {
        expect(isApiOnlyToken(tokenWith(claims))).toBe(false);
      }
    );

    it('allows an opaque, non-JWT token', () => {
      expect(isApiOnlyToken('opaque')).toBe(false);
    });
  });

  describe('setOidcToken', () => {
    beforeEach(() => {
      mockNavigator.serviceWorker = {};
      (global.window as unknown as MockWindow).indexedDB = {};
    });

    it('should set token in service worker when available', async () => {
      const mockToken = 'new-oidc-token';
      const existingState = JSON.stringify({ secondary: 'refresh-token' });
      const expectedState = JSON.stringify({
        secondary: 'refresh-token',
        primary: mockToken,
      });

      mockGetItem.mockResolvedValue(existingState);
      mockSetItem.mockResolvedValue(undefined);

      await setOidcToken(mockToken);

      expect(mockGetItem).toHaveBeenCalledWith('app_state');
      expect(mockSetItem).toHaveBeenCalledWith('app_state', expectedState);
    });

    it('should create new state when no existing state exists', async () => {
      const mockToken = 'new-oidc-token';
      const expectedState = JSON.stringify({ primary: mockToken });

      mockGetItem.mockResolvedValue(null);
      mockSetItem.mockResolvedValue(undefined);

      await setOidcToken(mockToken);

      expect(mockSetItem).toHaveBeenCalledWith('app_state', expectedState);
    });

    it('should fallback to localStorage when service worker is not available', async () => {
      delete mockNavigator.serviceWorker;
      const mockToken = 'new-oidc-token';
      const expectedState = JSON.stringify({ primary: mockToken });

      mockLocalStorage.getItem.mockReturnValue(null);

      await setOidcToken(mockToken);

      expect(mockLocalStorage.setItem).toHaveBeenCalledWith(
        'app_state',
        expectedState
      );
    });

    it('should handle errors gracefully without throwing', async () => {
      mockGetItem.mockRejectedValue(new Error('Service worker error'));

      await expect(setOidcToken('test-token')).resolves.toBeUndefined();
    });
  });

  describe('setOidcTokenStrict', () => {
    // Greptile P1 r4037800527: `setAppState` swallows every write error and
    // falls back to a module-level in-memory store, so the earlier
    // "strict" variant that delegated through it silently resolved on
    // broken IndexedDB / quota / SW crash — letting the CrossTabLock
    // leader broadcast `done` with a payload no reload could recover.
    // The strict path bypasses `setAppState` entirely; these tests pin
    // the propagation contract each failure mode has to honour.
    beforeEach(() => {
      mockNavigator.serviceWorker = {};
      (global.window as unknown as MockWindow).indexedDB = {};
    });

    it('writes through the service worker on the happy path', async () => {
      const existing = JSON.stringify({ secondary: 'refresh-token' });
      mockGetItem.mockResolvedValue(existing);
      mockSetItem.mockResolvedValue(undefined);

      await setOidcTokenStrict('leader-persisted');

      expect(mockSetItem).toHaveBeenCalledWith(
        'app_state',
        JSON.stringify({
          secondary: 'refresh-token',
          primary: 'leader-persisted',
        })
      );
      expect(mockLocalStorage.setItem).not.toHaveBeenCalled();
    });

    it('propagates a service-worker setItem rejection but keeps the fresh token in memory for this tab', async () => {
      // Greptile P1 (r4039793087): the earlier version threw without
      // retaining the token, so the coordinator's `refresh-failed` path
      // signed the user out even though the renewer produced a valid
      // token. This tab now keeps the token in memory (getOidcToken
      // returns it) while still throwing so the CrossTabLock's own
      // catch broadcasts `failed` to followers.
      const consoleSpy = jest
        .spyOn(console, 'error')
        .mockImplementation(jest.fn());
      mockGetItem.mockResolvedValue(null);
      const swFailure = new Error('IndexedDB write failed');
      mockSetItem.mockRejectedValue(swFailure);

      await expect(setOidcTokenStrict('leader-persisted')).rejects.toBe(
        swFailure
      );
      // Nothing may reach localStorage (SECURITY invariant preserved) and
      // subsequent callers must see the SW as broken so they stop paying
      // the controller-wait timeout — same side effect as the fail-silent
      // path.
      expect(mockLocalStorage.setItem).not.toHaveBeenCalled();
      expect(consoleSpy).toHaveBeenCalledTimes(1);
      // The fresh token must survive in memory for this tab's remaining
      // session — the broken-storage verdict short-circuits getAppState
      // to the in-memory fallback so this read never hits `swTokenStorage`.
      expect(await getOidcToken()).toBe('leader-persisted');

      consoleSpy.mockRestore();
    });

    it('throws when the service worker has already been marked broken but still stages the fresh token in memory', async () => {
      const consoleSpy = jest
        .spyOn(console, 'error')
        .mockImplementation(jest.fn());
      // Trip the broken verdict via a fail-silent write so subsequent
      // strict calls hit the swStorageBroken branch.
      mockGetItem.mockResolvedValue(null);
      mockSetItem.mockRejectedValueOnce(new Error('SW timeout'));
      await setOidcToken('best-effort');
      mockSetItem.mockClear();

      await expect(setOidcTokenStrict('leader-persisted')).rejects.toThrow(
        /service worker is unreachable/i
      );
      // Must not silently attempt the SW again — that's the whole point of
      // the `swStorageBroken` short-circuit.
      expect(mockSetItem).not.toHaveBeenCalled();
      // Even though the write is not durable, the current tab must keep
      // the fresh token so the coordinator's callers can drain the
      // queue with it (Greptile P1 r4039793087).
      expect(await getOidcToken()).toBe('leader-persisted');

      consoleSpy.mockRestore();
    });

    it('propagates a localStorage throw on the no-service-worker path', async () => {
      delete mockNavigator.serviceWorker;
      mockLocalStorage.getItem.mockReturnValue(null);
      const quotaError = new Error('QuotaExceededError');
      mockLocalStorage.setItem.mockImplementationOnce(() => {
        throw quotaError;
      });

      await expect(setOidcTokenStrict('leader-persisted')).rejects.toBe(
        quotaError
      );
    });
  });

  describe('getRefreshToken', () => {
    beforeEach(() => {
      mockNavigator.serviceWorker = {};
      (global.window as unknown as MockWindow).indexedDB = {};
    });

    it('should return refresh token from service worker when available', async () => {
      const mockToken = 'test-refresh-token';
      const mockAppState = JSON.stringify({ secondary: mockToken });
      mockGetItem.mockResolvedValue(mockAppState);

      const result = await getRefreshToken();

      expect(mockGetItem).toHaveBeenCalledWith('app_state');
      expect(result).toBe(mockToken);
    });

    it('should return empty string when no refresh token exists', async () => {
      const mockAppState = JSON.stringify({ primary: 'oidc-token' });
      mockGetItem.mockResolvedValue(mockAppState);

      const result = await getRefreshToken();

      expect(result).toBe('');
    });

    it('should fallback to localStorage when service worker is not available', async () => {
      delete mockNavigator.serviceWorker;
      const mockToken = 'test-refresh-token';
      const mockAppState = JSON.stringify({ secondary: mockToken });
      mockLocalStorage.getItem.mockReturnValue(mockAppState);

      const result = await getRefreshToken();

      expect(mockLocalStorage.getItem).toHaveBeenCalledWith('app_state');
      expect(result).toBe(mockToken);
    });

    it('should return empty string on error', async () => {
      mockGetItem.mockRejectedValue(new Error('Service worker error'));

      const result = await getRefreshToken();

      expect(result).toBe('');
    });
  });

  describe('setRefreshToken', () => {
    beforeEach(() => {
      mockNavigator.serviceWorker = {};
      (global.window as unknown as MockWindow).indexedDB = {};
    });

    it('should set refresh token in service worker when available', async () => {
      const mockToken = 'new-refresh-token';
      const existingState = JSON.stringify({ primary: 'oidc-token' });
      const expectedState = JSON.stringify({
        primary: 'oidc-token',
        secondary: mockToken,
      });

      mockGetItem.mockResolvedValue(existingState);
      mockSetItem.mockResolvedValue(undefined);

      await setRefreshToken(mockToken);

      expect(mockGetItem).toHaveBeenCalledWith('app_state');
      expect(mockSetItem).toHaveBeenCalledWith('app_state', expectedState);
    });

    it('should create new state when no existing state exists', async () => {
      const mockToken = 'new-refresh-token';
      const expectedState = JSON.stringify({ secondary: mockToken });

      mockGetItem.mockResolvedValue(null);
      mockSetItem.mockResolvedValue(undefined);

      await setRefreshToken(mockToken);

      expect(mockSetItem).toHaveBeenCalledWith('app_state', expectedState);
    });

    it('should fallback to localStorage when service worker is not available', async () => {
      delete mockNavigator.serviceWorker;
      const mockToken = 'new-refresh-token';
      const expectedState = JSON.stringify({ secondary: mockToken });

      mockLocalStorage.getItem.mockReturnValue(null);

      await setRefreshToken(mockToken);

      expect(mockLocalStorage.setItem).toHaveBeenCalledWith(
        'app_state',
        expectedState
      );
    });

    it('should handle errors gracefully without throwing', async () => {
      mockGetItem.mockRejectedValue(new Error('Service worker error'));

      await expect(setRefreshToken('test-token')).resolves.toBeUndefined();
    });
  });

  describe('integration scenarios', () => {
    beforeEach(() => {
      mockNavigator.serviceWorker = {};
      (global.window as unknown as MockWindow).indexedDB = {};
    });

    it('should maintain both tokens when updating one', async () => {
      const oidcToken = 'oidc-token';
      const refreshToken = 'refresh-token';

      // Start with empty state
      mockGetItem.mockResolvedValue(null);
      mockSetItem.mockResolvedValue(undefined);

      // Set OIDC token first
      await setOidcToken(oidcToken);

      // Mock the state after setting OIDC token
      mockGetItem.mockResolvedValue(JSON.stringify({ primary: oidcToken }));

      // Set refresh token
      await setRefreshToken(refreshToken);

      // Verify both tokens are maintained
      const expectedFinalState = JSON.stringify({
        primary: oidcToken,
        secondary: refreshToken,
      });

      expect(mockSetItem).toHaveBeenLastCalledWith(
        'app_state',
        expectedFinalState
      );
    });

    it('should handle mixed environment gracefully (some features available)', async () => {
      // Simulate environment where serviceWorker exists but indexedDB doesn't
      mockNavigator.serviceWorker = {};
      delete (global.window as unknown as MockWindow).indexedDB;

      const result = await getOidcToken();

      // Should fallback to localStorage
      expect(mockLocalStorage.getItem).toHaveBeenCalledWith('app_state');
      expect(result).toBe('');
    });
  });

  describe('service worker registration failure fallback', () => {
    // #32063: the SW API being present does not mean a worker can actually be
    // registered (proxy 404s /app-worker.js, CSP, insecure origin, disabled
    // service workers). In that case swTokenStorage calls reject and tokens
    // must survive in memory instead of being silently dropped.
    const swFailure = new Error(
      'Timed out waiting for service worker to take control'
    );

    beforeEach(() => {
      mockNavigator.serviceWorker = {};
      (global.window as unknown as MockWindow).indexedDB = {};
      mockGetItem.mockRejectedValue(swFailure);
      mockSetItem.mockRejectedValue(swFailure);
    });

    it('should keep the oidc token readable when the service worker cannot be reached', async () => {
      await setOidcToken('in-memory-oidc-token');

      const result = await getOidcToken();

      expect(result).toBe('in-memory-oidc-token');
      // SECURITY: broken-SW fallback must not spill tokens into localStorage
      expect(mockLocalStorage.setItem).not.toHaveBeenCalled();
    });

    it('should keep the refresh token readable when the service worker cannot be reached', async () => {
      await setRefreshToken('in-memory-refresh-token');

      const result = await getRefreshToken();

      expect(result).toBe('in-memory-refresh-token');
      expect(mockLocalStorage.setItem).not.toHaveBeenCalled();
    });

    it('should stop calling the service worker after the first failure', async () => {
      await setOidcToken('in-memory-oidc-token');
      mockGetItem.mockClear();
      mockSetItem.mockClear();

      await getOidcToken();
      await setRefreshToken('in-memory-refresh-token');

      expect(mockGetItem).not.toHaveBeenCalled();
      expect(mockSetItem).not.toHaveBeenCalled();
    });

    it('should clear the in-memory tokens on clearOidcToken', async () => {
      await setOidcToken('in-memory-oidc-token');

      await clearOidcToken();

      expect(await getOidcToken()).toBe('');
    });

    it('should surface a single console.error when falling back', async () => {
      const consoleSpy = jest
        .spyOn(console, 'error')
        .mockImplementation(jest.fn());

      await setOidcToken('in-memory-oidc-token');
      await setRefreshToken('in-memory-refresh-token');

      expect(consoleSpy).toHaveBeenCalledTimes(1);

      consoleSpy.mockRestore();
    });

    it('should keep the token in memory when only the write fails', async () => {
      mockGetItem.mockResolvedValue(null);

      await setOidcToken('in-memory-oidc-token');

      expect(await getOidcToken()).toBe('in-memory-oidc-token');
    });
  });

  describe('clearOidcToken', () => {
    beforeEach(() => {
      mockNavigator.serviceWorker = {};
      (global.window as unknown as MockWindow).indexedDB = {};
    });

    it('should remove state via service worker when available', async () => {
      mockRemoveItem.mockResolvedValue(null);

      await clearOidcToken();

      expect(mockRemoveItem).toHaveBeenCalledWith('app_state');
      expect(mockLocalStorage.removeItem).not.toHaveBeenCalled();
    });

    it('should remove state from localStorage when service worker is not available', async () => {
      delete mockNavigator.serviceWorker;

      await clearOidcToken();

      expect(mockLocalStorage.removeItem).toHaveBeenCalledWith('app_state');
      expect(mockRemoveItem).not.toHaveBeenCalled();
    });

    it('should skip the doomed service worker call and clear IndexedDB directly once marked broken', async () => {
      // #32063 review findings: tokens persisted before a transient SW failure
      // must not survive logout (a reload resets the broken verdict and a
      // recovered SW would restore the logged-out session) — but retrying the
      // SW when it is already known broken would block logout on the 15s
      // controller wait, so the deletion must go straight to IndexedDB.
      mockGetItem.mockRejectedValue(new Error('SW timeout'));
      mockSetItem.mockRejectedValue(new Error('SW timeout'));
      await setOidcToken('in-memory-oidc-token'); // marks the SW broken
      const mockIdbDelete = jest.fn();
      const store = { delete: mockIdbDelete };
      const tx: { objectStore: () => typeof store; oncomplete?: () => void } = {
        objectStore: () => store,
      };
      const db = {
        objectStoreNames: { contains: () => true },
        transaction: () => {
          Promise.resolve().then(() => tx.oncomplete?.());

          return tx;
        },
        close: jest.fn(),
      };
      const openRequest: { result?: typeof db; onsuccess?: () => void } = {};
      (global.window as unknown as MockWindow).indexedDB = {
        open: jest.fn(() => {
          Promise.resolve().then(() => {
            openRequest.result = db;
            openRequest.onsuccess?.();
          });

          return openRequest;
        }),
      };
      mockRemoveItem.mockClear();

      await clearOidcToken();

      expect(mockRemoveItem).not.toHaveBeenCalled();
      expect(mockIdbDelete).toHaveBeenCalledWith('app_state');
      expect(await getOidcToken()).toBe('');
    });

    it('should not create a phantom database when the worker never persisted one', async () => {
      const mockOpen = jest.fn();
      (global.window as unknown as MockWindow).indexedDB = {
        databases: jest.fn().mockResolvedValue([]),
        open: mockOpen,
      };
      mockRemoveItem.mockRejectedValue(new Error('SW timeout'));

      await expect(clearOidcToken()).resolves.toBeUndefined();

      expect(mockOpen).not.toHaveBeenCalled();
    });

    it('should delete persisted state directly from IndexedDB when the service worker removal fails', async () => {
      // #32063 review finding: when the SW cannot be reached at logout, the
      // page must fall back to deleting app_state from IndexedDB itself, so
      // stale tokens cannot be restored once the SW recovers after a reload.
      const mockIdbDelete = jest.fn();
      const store = { delete: mockIdbDelete };
      const tx: { objectStore: () => typeof store; oncomplete?: () => void } = {
        objectStore: () => store,
      };
      const db = {
        objectStoreNames: { contains: () => true },
        transaction: () => {
          // native promise microtask: the suite runs with fake timers, which
          // intercept setTimeout and queueMicrotask but not promise jobs
          Promise.resolve().then(() => tx.oncomplete?.());

          return tx;
        },
        close: jest.fn(),
      };
      const openRequest: { result?: typeof db; onsuccess?: () => void } = {};
      (global.window as unknown as MockWindow).indexedDB = {
        open: jest.fn(() => {
          Promise.resolve().then(() => {
            openRequest.result = db;
            openRequest.onsuccess?.();
          });

          return openRequest;
        }),
      };
      mockRemoveItem.mockRejectedValue(new Error('SW timeout'));

      await clearOidcToken();

      expect(mockRemoveItem).toHaveBeenCalledWith('app_state');
      expect(mockIdbDelete).toHaveBeenCalledWith('app_state');
    });

    it('should resolve quietly when the IndexedDB store does not exist yet', async () => {
      const db = {
        objectStoreNames: { contains: () => false },
        transaction: jest.fn(),
        close: jest.fn(),
      };
      const openRequest: { result?: typeof db; onsuccess?: () => void } = {};
      (global.window as unknown as MockWindow).indexedDB = {
        open: jest.fn(() => {
          Promise.resolve().then(() => {
            openRequest.result = db;
            openRequest.onsuccess?.();
          });

          return openRequest;
        }),
      };
      mockRemoveItem.mockRejectedValue(new Error('SW timeout'));

      await expect(clearOidcToken()).resolves.toBeUndefined();

      expect(db.transaction).not.toHaveBeenCalled();
      expect(db.close).toHaveBeenCalled();
    });

    it('should not throw when opening IndexedDB fails during the logout fallback', async () => {
      const openRequest: { error?: Error; onerror?: () => void } = {};
      (global.window as unknown as MockWindow).indexedDB = {
        open: jest.fn(() => {
          Promise.resolve().then(() => {
            openRequest.error = new Error('IDB blocked');
            openRequest.onerror?.();
          });

          return openRequest;
        }),
      };
      mockRemoveItem.mockRejectedValue(new Error('SW timeout'));

      await expect(clearOidcToken()).resolves.toBeUndefined();
    });
  });
});
