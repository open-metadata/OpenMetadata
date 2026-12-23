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
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useSyncExternalStore,
} from 'react';
import {
  NavigationType,
  useLocation,
  useNavigate,
  useNavigationType,
} from 'react-router-dom';
import { LIST_PAGE_SIZE_OPTIONS } from '../constants/constants';
import { ProfileNavId, PROFILE_NAV_IDS } from '../constants/Profile.constants';
import { useSavedPageSize } from './paging/useSavedPageSize';

/**
 * Parsed hash state for the settings modal.
 *
 * Hash format: `#<tab>[/<subPath>][?param=val&...]`
 *
 * Examples:
 *   #bots                              → { tab: 'bots', subPath: '', params: {} }
 *   #bots/autoclassification-bot       → { tab: 'bots', subPath: 'autoclassification-bot', params: {} }
 *   #bots?page=2&cursorType=after      → { tab: 'bots', subPath: '', params: { page: '2', cursorType: 'after' } }
 */
export interface SettingsHashState {
  tab: ProfileNavId | null;
  subPath: string;
  params: Record<string, string>;
}

export interface SetHashOptions {
  push?: boolean;
}

/** History state of a `setHash` push: the hash the modal showed before it. */
interface SettingsPushState {
  fromHash: string;
}

const EMPTY_PARAMS: Record<string, string> = {};
const EMPTY_STATE: SettingsHashState = {
  tab: null,
  subPath: '',
  params: EMPTY_PARAMS,
};

function parseHash(hash: string): SettingsHashState {
  const raw = hash.startsWith('#') ? hash.slice(1) : hash;

  if (!raw) {
    return EMPTY_STATE;
  }

  const [pathPart, queryPart] = raw.split('?', 2);
  const segments = pathPart.split('/');
  const candidate = segments[0] || '';
  const tab = PROFILE_NAV_IDS.has(candidate)
    ? (candidate as ProfileNavId)
    : null;

  if (!tab) {
    return EMPTY_STATE;
  }

  const subPath = segments.slice(1).join('/');

  let params = EMPTY_PARAMS;

  if (queryPart) {
    params = {};

    for (const pair of queryPart.split('&')) {
      const [key, val] = pair.split('=', 2);

      if (key) {
        params[decodeURIComponent(key)] = decodeURIComponent(val ?? '');
      }
    }
  }

  return { tab, subPath, params };
}

function buildHash(
  tab: string,
  subPath?: string,
  params?: Record<string, string | undefined>
): string {
  let hash = `#${tab}`;

  if (subPath) {
    hash += `/${subPath}`;
  }

  if (params) {
    const entries = Object.entries(params).filter(
      ([, v]) => v !== undefined && v !== ''
    );

    if (entries.length > 0) {
      hash +=
        '?' +
        entries
          .map(
            ([k, v]) =>
              `${encodeURIComponent(k)}=${encodeURIComponent(v as string)}`
          )
          .join('&');
    }
  }

  return hash;
}

// The modal's BrowserRouter runs with `useTransitions`, so react-router wraps every
// location update in `React.startTransition` — a low-priority commit. The Teams panel
// pushes a stream of header-state updates (urgent re-renders) that starve that
// transition, so a `useLocation()`-derived view never commits and the modal appears
// frozen on the old sub-view until a refresh. This urgent store is updated
// synchronously by `setHash`/`clearHash` so the view switches immediately; react-router
// still owns the URL and history. Browser-driven changes (deep link, refresh,
// Back/Forward) are mirrored back in via the `location.hash` effect below.
let storeHash = typeof window !== 'undefined' ? window.location.hash : '';
const storeListeners = new Set<() => void>();

const setStoreHash = (next: string): void => {
  if (storeHash !== next) {
    storeHash = next;
    storeListeners.forEach((listener) => listener());
  }
};

const subscribeStoreHash = (onStoreChange: () => void): (() => void) => {
  storeListeners.add(onStoreChange);

  return () => {
    storeListeners.delete(onStoreChange);
  };
};

const getStoreHash = (): string => storeHash;

/**
 * Test-only: forget the settings hash. Browser tests share one page
 * (`isolate: false`), and the mount sync keeps a non-empty hash on purpose, so
 * a hash one test left would reopen the profile modal in the next.
 */
export const resetSettingsHashForTests = (): void => setStoreHash('');

/**
 * Hook that syncs settings modal navigation with `location.hash`.
 *
 * The modal overlays the current page — the pathname stays untouched.
 * Hash presence means the modal should be open; clearing the hash closes it.
 */
export const useSettingsHash = () => {
  const navigate = useNavigate();
  const location = useLocation();
  const navigationType = useNavigationType();

  // History entries pushed for the open modal: 1 when a settings link or a
  // `setHash` push opened it over the page, +1 per push inside it. Closing pops them
  // so the page's own entry is current again instead of a duplicate of it; 0
  // (deep link, refresh, Back/Forward) closes by replacing as before. Each hook
  // instance counts the pushes it sees, so the count belongs to whoever closes:
  // `useSettingsHashSync` in AppShell, mounted for the whole AI shell (not the
  // lazy PersonalSpaceModal, which can mount after the first push). An instance
  // mounted while the modal is open undercounts and closes by replacing, which
  // leaves a duplicate entry but never pops past the page.
  const pushedEntriesRef = useRef(0);

  // Keep navigate reachable from the stable callbacks below without listing it
  // (or location) as a dependency — an unstable `setHash` identity propagates
  // into panels' `onNavigate` callbacks and the header-injection effects that
  // depend on them, re-firing those effects every render (infinite loop).
  const navigateRef = useRef(navigate);
  navigateRef.current = navigate;
  // Read pathname/search from react-router's location (via a ref so the callbacks
  // stay referentially stable) rather than globalThis.location — the two agree
  // under BrowserRouter but diverge under MemoryRouter, and setHash must preserve
  // the real pathname so an in-modal hash change never looks like a route change.
  const locationRef = useRef(location);
  locationRef.current = location;

  const hash = useSyncExternalStore(
    subscribeStoreHash,
    getStoreHash,
    getStoreHash
  );

  const state = useMemo(() => parseHash(hash), [hash]);
  // This render's store value, read by the push effect below: it predates any
  // instance adopting the push, so every instance decides alike whatever order
  // their effects run in.
  const renderedHashRef = useRef(hash);
  renderedHashRef.current = hash;

  // The urgent `storeHash` is the single source of truth; `setHash`/`clearHash`
  // keep it correct for in-app navigation. Only GENUINE browser-driven changes
  // (Back/Forward, deep link, refresh) need mirroring in. We listen to
  // `popstate` rather than react-router's `location.hash` because our own
  // `navigate(..., { replace: true })` wraps the update in a transition — reading
  // the lagged `location.hash` would echo a stale value back into the store and
  // flip it to the previous tab/sub-path (infinite oscillation). `replace`
  // navigations do not emit `popstate`, so they never echo back.
  useEffect(() => {
    const onPopState = () => {
      pushedEntriesRef.current = 0;
      setStoreHash(globalThis.location.hash);
    };
    globalThis.addEventListener('popstate', onPopState);

    // Initial sync (not a real popstate event). A deep link opened in a new tab
    // is captured in the module-level `storeHash` at load time; the app's
    // initial auth/landing redirect can strip the hash from the URL before this
    // effect runs. Only adopt the live hash when it is non-empty, so that
    // redirect can't wipe the deep link — the modal still opens on the deep
    // view. Genuine browser navigation (Back/Forward to an empty hash) still
    // clears via the `popstate` listener above.
    const liveHash = globalThis.location.hash;
    if (liveHash || !storeHash) {
      setStoreHash(liveHash);
    }

    return () => globalThis.removeEventListener('popstate', onPopState);
  }, []);

  // A react-router <Link>/navigate() to a different route uses pushState (no
  // popstate), so the urgent store would keep the modal's old hash and
  // PersonalSpaceModal would stay open after navigating away. On a genuine
  // pathname CHANGE (not the initial mount, which the deep-link sync above owns),
  // resync the store to the live hash (usually empty → closes the modal). setHash
  // keeps the pathname fixed, so this never fires for in-modal navigation.
  const didMountPathRef = useRef(false);
  useEffect(() => {
    if (!didMountPathRef.current) {
      didMountPathRef.current = true;

      return;
    }
    setStoreHash(globalThis.location.hash);
  }, [location.pathname]);

  // A `<Link>`/`navigate()` to a settings hash from outside the modal (a
  // mode-aware settings link, `getSettingsLink`) pushes a new entry on the same
  // pathname, which neither effect above sees. Adopt the live hash on every
  // push; a `setHash` push adopts the hash it already wrote, so it never echoes.
  // Skip the mount run: the push that brought the page here is not a settings
  // link, and its (often empty) hash would wipe the deep link the mount sync kept.
  const didMountPushRef = useRef(false);
  useEffect(() => {
    if (!didMountPushRef.current) {
      didMountPushRef.current = true;

      return;
    }
    if (navigationType === NavigationType.Push) {
      const liveHash = globalThis.location.hash;
      const pushed = pushedEntriesRef.current;
      // `setHash` already put its hash in the store, so it says where it came from.
      const fromHash =
        (locationRef.current.state as SettingsPushState | null)?.fromHash ??
        renderedHashRef.current;
      pushedEntriesRef.current =
        liveHash && (!fromHash || pushed) ? pushed + 1 : 0;
      setStoreHash(liveHash);
    }
  }, [location.key, navigationType]);

  // pathname/search are read from `globalThis.location` at call time (mirroring
  // useTableFilters) so these callbacks stay referentially stable.
  // Replaces by default, so redirects and param updates never leave an entry
  // that Back would land on; `push` is for a view the user opened, so Back
  // returns to the one before it (ADR:2026-11-12-settings-modal-views-push-history-only-when-the-user-opens-them).
  const setHash = useCallback(
    (
      tab: string,
      subPath?: string,
      params?: Record<string, string | undefined>,
      options?: SetHashOptions
    ) => {
      const next = buildHash(tab, subPath, params);

      if (storeHash !== next) {
        const pushState: SettingsPushState = { fromHash: storeHash };
        setStoreHash(next);
        void navigateRef.current(
          {
            pathname: locationRef.current.pathname,
            search: locationRef.current.search,
            hash: next.slice(1),
          },
          options?.push ? { state: pushState } : { replace: true }
        );
      }
    },
    []
  );

  const clearHash = useCallback(() => {
    // A close that follows a navigation away (e.g. a modal link to Explore,
    // then `closePersonalSpace()`) runs while react-router's transition still
    // holds the old location. The URL already moved on, so popping or replacing
    // would undo that navigation: only drop the store. Compare through `URL` so
    // a hash the browser percent-encoded still matches the one we wrote.
    const urlStillOnModal =
      storeHash !== '' &&
      new URL(storeHash, globalThis.location.href).hash ===
        globalThis.location.hash;

    const entries = pushedEntriesRef.current;
    pushedEntriesRef.current = 0;
    if (!urlStillOnModal) {
      setStoreHash('');
    } else if (entries) {
      setStoreHash('');
      void navigateRef.current(-entries);
    } else {
      setStoreHash('');
      void navigateRef.current(
        {
          pathname: locationRef.current.pathname,
          search: locationRef.current.search,
          hash: '',
        },
        { replace: true }
      );
    }
  }, []);

  // Merges into the live hash, not this render's `state`: a debounced or async
  // caller (a search resetting its page) can fire after the user navigated to
  // another view, and writing the stale tab/subPath would navigate them back.
  const updateParams = useCallback(
    (params: Record<string, string | undefined>) => {
      const live = parseHash(storeHash);
      if (
        !live.tab ||
        live.tab !== state.tab ||
        live.subPath !== state.subPath
      ) {
        return;
      }
      setHash(live.tab, live.subPath || undefined, {
        ...live.params,
        ...params,
      });
    },
    [state.tab, state.subPath, setHash]
  );

  // In-app navigation to a hash target; shared so panels don't each re-declare
  // `(t) => setHash(t.tab, t.subPath)`.
  const goTo = useCallback(
    (target: { tab: string; subPath?: string }) =>
      setHash(target.tab, target.subPath),
    [setHash]
  );

  return { state, setHash, clearHash, updateParams, goTo };
};

interface HashPaging {
  page: number;
  cursorType?: string;
  cursor?: string;
  pageSize?: number;
  isPageSizeRejected: boolean;
}

function readHashPaging(
  params: Record<string, string | undefined>,
  pageSizeOptions: number[]
): HashPaging {
  const requestedPageSize = Number(params.pageSize) || undefined;
  const isPageSizeRejected = Boolean(
    requestedPageSize && !pageSizeOptions.includes(requestedPageSize)
  );

  if (isPageSizeRejected) {
    return { page: 1, isPageSizeRejected };
  }

  return {
    page: Number(params.page) || 1,
    cursorType: params.cursorType || undefined,
    cursor: params.cursor || undefined,
    pageSize: requestedPageSize,
    isPageSizeRejected,
  };
}

/**
 * Hook to read/write pagination params from the hash.
 * Drop-in replacement for usePaging when inside the settings modal.
 */
export const useHashPagingParams = (
  pageSizeOptions: number[] = LIST_PAGE_SIZE_OPTIONS
) => {
  const { state, updateParams } = useSettingsHash();
  const { page, cursorType, cursor, pageSize, isPageSizeRejected } =
    readHashPaging(state.params, pageSizeOptions);
  const { resolvePageSize, savePageSize } = useSavedPageSize(pageSizeOptions);

  useEffect(() => {
    if (isPageSizeRejected) {
      updateParams({
        page: undefined,
        cursorType: undefined,
        cursor: undefined,
        pageSize: undefined,
      });
    }
  }, [isPageSizeRejected, updateParams]);

  const setPage = useCallback(
    (
      nextPage: number,
      nextCursorType?: string,
      nextCursor?: string,
      nextPageSize?: number
    ) => {
      updateParams({
        page: String(nextPage),
        cursorType: nextCursorType,
        cursor: nextCursor,
        pageSize: nextPageSize ? String(nextPageSize) : undefined,
      });
    },
    [updateParams]
  );

  return {
    page,
    cursorType,
    cursor,
    pageSize,
    resolvedPageSize: resolvePageSize(pageSize),
    savePageSize,
    setPage,
  };
};

/**
 * Effect that opens the personal-space modal when a settings hash is present
 * on mount (deep link support). Call from AppShell, which mounts before any
 * settings push; the lazy modal may not.
 */
export const useSettingsHashSync = (
  openModal: (panel: 'profile') => void,
  isOpen: boolean,
  suppressHashClear?: boolean,
  clearSuppressHashClear?: () => void,
  closeModal?: () => void,
  isHashShownOutside = false
) => {
  const { state, clearHash } = useSettingsHash();
  const wasOpenRef = useRef(isOpen);
  const view = state.tab && `${state.tab}/${state.subPath}`;
  const prevViewRef = useRef<string | null>(null);

  // Only auto-open when the hash itself changes (deep link, refresh, or Back
  // out of the fullscreen persona customizer to a view the modal shows), not
  // when isOpen flips (which would fight the close path).
  // Back past the entry that opened the modal lands on the page without a
  // settings hash: close the modal over it.
  // A view shown outside the modal must not open it, even for a moment.
  useEffect(() => {
    if (view && view !== prevViewRef.current && !isOpen) {
      if (!isHashShownOutside) {
        openModal('profile');
      }
    } else if (!view && prevViewRef.current && isOpen) {
      closeModal?.();
    }
    prevViewRef.current = view;
  }, [view, isOpen, openModal, closeModal, isHashShownOutside]);

  // Clear hash only when modal transitions from open → closed (not on mount).
  // Skip when suppressHashClear is set (fullscreen customize overlay took over).
  useEffect(() => {
    if (wasOpenRef.current && !isOpen) {
      if (suppressHashClear) {
        clearSuppressHashClear?.();
      } else {
        clearHash();
      }
    }
    wasOpenRef.current = isOpen;
  }, [isOpen, clearHash, suppressHashClear, clearSuppressHashClear]);
};
