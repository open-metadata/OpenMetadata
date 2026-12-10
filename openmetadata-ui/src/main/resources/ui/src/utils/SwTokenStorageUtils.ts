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

import jwtDecode from 'jwt-decode';
import { ServiceTokenEnum } from '../generated/auth/serviceTokenEnum';
import { swTokenStorage } from './SwTokenStorage';

// Internal keys for the AppState JSON - obscured for security
const APP_STATE_KEY = 'app_state';
const OIDC_TOKEN_KEY = 'primary';
const REFRESH_TOKEN_KEY = 'secondary';

interface AppState {
  [OIDC_TOKEN_KEY]?: string;
  [REFRESH_TOKEN_KEY]?: string;
}

export const isServiceWorkerAvailable = (): boolean => {
  return 'serviceWorker' in navigator && 'indexedDB' in window;
};

// The service worker API being present does not guarantee a worker can be
// registered or reached: a reverse proxy may rewrite/404 /app-worker.js, a CSP
// may block workers, or the origin may be insecure. In that state every
// swTokenStorage call rejects; without a fallback the tokens returned by a
// successful login are silently dropped and the user can never sign in (#32063).
//
// Once a call fails, the app state is kept in this in-memory store for the
// lifetime of the tab and the service worker is not retried, so requests stop
// paying the controller-wait timeout.
// SECURITY: The fallback is deliberately in-memory rather than localStorage,
// so tokens cannot be restored from persistent storage after logout.
let swStorageBroken = false;
let inMemoryState: AppState = {};

export const resetSwTokenStorageState = (): void => {
  swStorageBroken = false;
  inMemoryState = {};
};

// Mirrors DB_NAME / STORE_NAME in public/app-worker.js — the service worker's
// persistence layer. Used only as a logout fallback when the worker itself
// cannot be reached, so stale tokens cannot outlive the session in IndexedDB.
const SW_DB_NAME = 'AppDataStore';
const SW_STORE_NAME = 'keyValueStore';

const deleteFromIndexedDb = async (key: string): Promise<void> => {
  // indexedDB.open without a version implicitly creates an empty database
  // when the worker never persisted one; skip when we can prove it does not
  // exist. indexedDB.databases() is not supported everywhere, hence the
  // feature-detect — where unsupported, the empty phantom DB is harmless.
  if (typeof window.indexedDB.databases === 'function') {
    const databases = await window.indexedDB.databases();
    if (!databases.some((database) => database.name === SW_DB_NAME)) {
      return;
    }
  }

  return new Promise((resolve, reject) => {
    const request = window.indexedDB.open(SW_DB_NAME);
    request.onerror = () => reject(request.error);
    request.onsuccess = () => {
      const db = request.result;
      if (!db.objectStoreNames.contains(SW_STORE_NAME)) {
        db.close();
        resolve();

        return;
      }
      const transaction = db.transaction([SW_STORE_NAME], 'readwrite');
      transaction.objectStore(SW_STORE_NAME).delete(key);
      transaction.oncomplete = () => {
        db.close();
        resolve();
      };
      transaction.onerror = () => {
        db.close();
        reject(transaction.error);
      };
    };
  });
};

const markSwStorageBroken = (error: unknown): void => {
  if (!swStorageBroken) {
    swStorageBroken = true;
    // eslint-disable-next-line no-console
    console.error(
      'Token storage service worker is unreachable; keeping auth tokens in memory for this tab. ' +
        'Check that /app-worker.js is served correctly and service workers are allowed.',
      error
    );
  }
};

const getAppState = async (): Promise<AppState> => {
  try {
    if (isServiceWorkerAvailable() && !swStorageBroken) {
      let stateStr: string | null;
      try {
        stateStr = await swTokenStorage.getItem(APP_STATE_KEY);
      } catch (error) {
        // Service worker present but unusable - fall back to the in-memory
        // state instead of localStorage.
        // SECURITY: This prevents restoration of tokens from localStorage after logout,
        // ensuring that tokens deleted during logout cannot be inadvertently restored.
        markSwStorageBroken(error);

        return { ...inMemoryState };
      }

      return stateStr ? JSON.parse(stateStr) : {};
    } else if (swStorageBroken) {
      return { ...inMemoryState };
    } else {
      // Browser doesn't support SW/IndexedDB, use localStorage fallback
      const stateStr = localStorage.getItem(APP_STATE_KEY);

      return stateStr ? JSON.parse(stateStr) : {};
    }
  } catch {
    return {};
  }
};

const setAppState = async (state: AppState): Promise<void> => {
  try {
    const stateStr = JSON.stringify(state);
    if (isServiceWorkerAvailable() && !swStorageBroken) {
      try {
        await swTokenStorage.setItem(APP_STATE_KEY, stateStr);
      } catch (error) {
        markSwStorageBroken(error);
        inMemoryState = { ...state };
      }
    } else if (swStorageBroken) {
      inMemoryState = { ...state };
    } else {
      // Fallback for browsers that don't support SW/IndexedDB
      localStorage.setItem(APP_STATE_KEY, stateStr);
    }
  } catch {
    // Storage failures are intentionally ignored to prevent auth flows from breaking.
    // Token persistence is treated as "best effort" - if storage fails, the user
    // may need to re-authenticate, but core functionality continues working.
  }
};

const clearAppState = async (): Promise<void> => {
  inMemoryState = {};
  try {
    if (isServiceWorkerAvailable()) {
      // Persisted state must always be cleared on logout, even when the
      // service worker was marked broken: tokens written before a transient
      // failure must not survive logout, or a reload (which resets the
      // verdict) could restore the logged-out session from IndexedDB. When
      // the verdict is already broken, skip the doomed SW call (it would
      // block logout on the controller-wait timeout) and delete directly.
      if (swStorageBroken) {
        await deleteFromIndexedDb(APP_STATE_KEY);
      } else {
        try {
          await swTokenStorage.removeItem(APP_STATE_KEY);
        } catch (error) {
          markSwStorageBroken(error);
          await deleteFromIndexedDb(APP_STATE_KEY);
        }
      }
    } else {
      // Fallback for browsers that don't support SW/IndexedDB
      localStorage.removeItem(APP_STATE_KEY);
    }
  } catch {
    // Storage failures are intentionally ignored to prevent auth flows from breaking.
    // Token persistence is treated as "best effort" - if storage fails, the user
    // may need to re-authenticate, but core functionality continues working.
  }
};

/**
 * Bot tokens (including bot impersonation tokens) and personal access tokens
 * are meant for API clients; only tokens from a user login flow may drive the UI.
 * ADR:2026-10-27-ui-runs-only-on-user-login-tokens
 */
export const isApiOnlyToken = (token: string) => {
  try {
    const { isBot, tokenType } = jwtDecode<{
      isBot?: boolean;
      tokenType?: ServiceTokenEnum;
    }>(token);

    return (
      isBot === true ||
      tokenType === ServiceTokenEnum.Bot ||
      tokenType === ServiceTokenEnum.PersonalAccess
    );
  } catch {
    return false;
  }
};

// AuthProvider registers here to sign the user out when a token is rejected;
// kept as a callback so this boot-path module stays free of UI imports.
let apiOnlyTokenListener: (() => void) | undefined;

export const setApiOnlyTokenListener = (listener?: () => void) => {
  apiOnlyTokenListener = listener;
};

// Concurrent reads of the same rejected token share one clear and one sign-out.
let apiOnlyTokenRejection: Promise<void> | null = null;

const rejectApiOnlyToken = () => {
  if (!apiOnlyTokenRejection) {
    apiOnlyTokenRejection = clearAppState().finally(() => {
      apiOnlyTokenRejection = null;
    });
    apiOnlyTokenListener?.();
  }

  return apiOnlyTokenRejection;
};

// Every consumer (axios interceptor, AuthCoordinator, streams) reads the token
// here, so the check covers both a cold load and an active session.
export const getOidcToken = async (): Promise<string> => {
  try {
    const state = await getAppState();
    const token = state[OIDC_TOKEN_KEY] || '';

    if (token && isApiOnlyToken(token)) {
      await rejectApiOnlyToken();

      return '';
    }

    return token;
  } catch {
    return '';
  }
};

const hasStoredOidcToken = (stateStr: string | null): boolean =>
  Boolean(stateStr && JSON.parse(stateStr)[OIDC_TOKEN_KEY]);

// True only when the durable store was read and holds no token. Unlike
// `getOidcToken`, a failed read, unparsable state or a broken service worker
// (whose in-memory fallback may never have seen this session's token) is
// unknown, not empty, so a caller never mistakes a storage fault for a sign-out.
export const isOidcTokenStoreEmpty = async (): Promise<boolean> => {
  try {
    if (!isServiceWorkerAvailable()) {
      return !hasStoredOidcToken(localStorage.getItem(APP_STATE_KEY));
    }

    return (
      !swStorageBroken &&
      !hasStoredOidcToken(await swTokenStorage.getItem(APP_STATE_KEY))
    );
  } catch {
    return false;
  }
};

export const setOidcToken = async (token: string): Promise<void> => {
  try {
    const state = await getAppState();
    state[OIDC_TOKEN_KEY] = token;
    await setAppState(state);
  } catch {
    // Storage failures are intentionally ignored to prevent auth flows from breaking.
    // Token persistence is treated as "best effort" - if storage fails, the user
    // may need to re-authenticate, but core functionality continues working.
  }
};

// Strict variant that surfaces storage failures instead of swallowing them.
// Used by AuthCoordinator's leader-path `publish` hook, where a silently
// failed write would otherwise let the leader broadcast `done` with a
// payload no sibling tab can trust across a reload — followers accept it
// in-memory, but the next cold-load reads stale storage and re-triggers
// refresh (or bounces to sign-in if the refresh path also happens to be
// unhealthy at that point). Propagating the error lets the CrossTabLock's
// `try/catch` in `runExclusive` broadcast `failed` instead, so followers
// retry through the lock rather than trusting an unpersisted token.
// Other callers (OidcAuthenticator.renewIdToken, Auth0Authenticator.
// renewIdToken) still use the fail-silent `setOidcToken` — they own their
// own recovery paths and don't participate in the leader/follower broadcast.
//
// Deliberately bypasses `setAppState` — that helper has an outer catch-all
// and an in-memory fallback (`inMemoryState`) that would let this function
// resolve on any storage failure, defeating the whole point. "Strict" means:
// if a sibling tab reloading right now would read stale storage, throw.
export const setOidcTokenStrict = async (token: string): Promise<void> => {
  const state = await getAppState();
  state[OIDC_TOKEN_KEY] = token;
  const stateStr = JSON.stringify(state);

  if (isServiceWorkerAvailable() && !swStorageBroken) {
    try {
      await swTokenStorage.setItem(APP_STATE_KEY, stateStr);
    } catch (error) {
      // Mark broken so other callers stop paying the controller-wait
      // timeout. Also seed `inMemoryState` with the fresh token so this
      // tab's own `getOidcToken` still returns it — the throw only signals
      // to callers (and the CrossTabLock broadcast) that the write is
      // NOT durable across reload; there is no reason for the current tab
      // to lose an in-hand valid token because a sibling tab won't be
      // able to see it after F5. Greptile P1 (r4039793087).
      markSwStorageBroken(error);
      inMemoryState = { ...state };

      throw error;
    }

    return;
  }

  if (swStorageBroken) {
    // Same rationale as above: keep the token in memory so the current tab
    // stays authenticated for its lifetime, and let the caller distinguish
    // "not durably persisted" from "lost".
    inMemoryState = { ...state };

    throw new Error(
      'Token storage service worker is unreachable — token cannot be persisted for cross-tab reload'
    );
  }

  // Browsers without SW/IndexedDB fall back to localStorage; a quota /
  // security-mode throw here is a real persistence failure — propagate it.
  // Also stage the fresh token in memory and flip `swStorageBroken` so
  // subsequent `getOidcToken()` reads see the token via the in-memory
  // fallback rather than the same throwing localStorage. Without both
  // steps the coordinator's "renewer succeeded, publish threw →
  // applyRefreshed locally" branch returns the token but downstream
  // reads still miss it, leaving auth state inconsistent. Greptile
  // (r4053121387). The `swStorageBroken` flag is per-tab-lifetime by
  // design; a persistent-storage failure on this path is functionally
  // the same as the SW-unreachable case that flag already gates.
  try {
    localStorage.setItem(APP_STATE_KEY, stateStr);
  } catch (error) {
    markSwStorageBroken(error);
    inMemoryState = { ...state };

    throw error;
  }
};

export const getRefreshToken = async (): Promise<string> => {
  try {
    const state = await getAppState();

    return state[REFRESH_TOKEN_KEY] || '';
  } catch {
    return '';
  }
};

export const setRefreshToken = async (token: string): Promise<void> => {
  try {
    const state = await getAppState();
    state[REFRESH_TOKEN_KEY] = token;
    await setAppState(state);
  } catch {
    // Storage failures are intentionally ignored to prevent auth flows from breaking.
    // Token persistence is treated as "best effort" - if storage fails, the user
    // may need to re-authenticate, but core functionality continues working.
  }
};

export const clearOidcToken = async (): Promise<void> => {
  try {
    await clearAppState();
  } catch {
    // Storage failures are intentionally ignored to prevent auth flows from breaking.
    // Token persistence is treated as "best effort" - if storage fails, the user
    // may need to re-authenticate, but core functionality continues working.
  }
};
