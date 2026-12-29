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
import { initCoreI18n, toastQueue } from '@openmetadata/ui-core-components';
import { afterAll, afterEach, beforeAll, expect } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { useGlobalSearchStore } from '../../components/platform/ai-shell/GlobalSearch/useGlobalSearchStore';
import { useActiveModuleStore } from '../../components/platform/ai-shell/state/useActiveModule';
import { usePersistentStorage } from '../../hooks/currentUserStore/useCurrentUserStore';
import { useApplicationStore } from '../../hooks/useApplicationStore';
import { useAppModeStore } from '../../hooks/useAppMode';
import { useContextCenterMenuStore } from '../../hooks/useContextCenterMenuStore';
import { useDomainStore } from '../../hooks/useDomainStore';
import { useExploreCache } from '../../hooks/useExploreCache';
import { useLineageStore } from '../../hooks/useLineageStore';
import { usePersonalSpaceStore } from '../../hooks/usePersonalSpaceStore';
import { useSearchStore } from '../../hooks/useSearchStore';
import { resetSettingsHashForTests } from '../../hooks/useSettingsHash';
import { queryClient } from '../../queryClient';
import '../../styles/globalStyles';
import { invalidateBootstrapRequest } from '../../utils/BootstrapRequestCache';
import i18next from '../../utils/i18next/LocalUtil';
import { swTokenStorage } from '../../utils/SwTokenStorage';
import { recordImpact } from './impact';
import { worker } from './msw';
import { networkIdle } from './network';

initCoreI18n(i18next);

// MSW's service worker takes /app-worker.js's place, so token storage messages
// are never answered: each page waited out the message timeout and logged
// "Token storage service worker is unreachable". Patched on the instance (not
// vi.spyOn) so a test's vi.restoreAllMocks() cannot undo it.
const tokenStore = new Map<string, string>();
Object.assign(swTokenStorage, {
  getItem: async (key: string) => tokenStore.get(key) ?? null,
  setItem: async (key: string, value: string) => {
    tokenStore.set(key, value);
  },
  removeItem: async (key: string) => {
    const value = tokenStore.get(key) ?? null;
    tokenStore.delete(key);

    return value;
  },
  getAllKeys: async () => [...tokenStore.keys()],
});

// Chromium raises "ResizeObserver loop completed with undelivered
// notifications" when an observer callback changes layout within the same
// frame; it is harmless (the rest are delivered next frame) and only adds
// noise to the run. The event carries no `error`, so Vitest's window listener
// does not fail the test but console.errors it; drop that one message here.
// setup.ts is re-imported per test file, so the flag wraps console.error once.
const resizeObserverFilter = '__omResizeObserverFilter';
if (!(resizeObserverFilter in globalThis)) {
  Object.assign(globalThis, { [resizeObserverFilter]: true });
  // eslint-disable-next-line no-console
  const consoleError = console.error;

  // Not String(value): it throws on objects without a usable toString, which
  // would turn every such console.error in the run into an exception.
  const messageOf = (value: unknown) => {
    if (typeof value === 'string') {
      return value;
    }

    return value instanceof Error ? value.message : '';
  };
  // eslint-disable-next-line no-console
  console.error = (...args: unknown[]) => {
    if (!messageOf(args[0]).startsWith('ResizeObserver loop')) {
      consoleError(...args);
    }
  };
}

declare const __BROWSER_IMPACT__: boolean;
if (__BROWSER_IMPACT__) {
  recordImpact();
}

const runnerUrl = globalThis.location.href;
const unhandledApiCalls: string[] = [];
// App-wide stores pages write (signed-in user, domain, search, app mode,
// lineage config, AI-mode search modal open state, AI sidebar's active module,
// Context Center menu trees, open personal-space panel).
// Files run in one page (`isolate: false`), so reset them between tests;
// otherwise a test inherits e.g. the previous test's currentUser.
const resetStores = () => {
  useApplicationStore.setState(useApplicationStore.getInitialState(), true);
  usePersistentStorage.setState(usePersistentStorage.getInitialState(), true);
  useDomainStore.setState(useDomainStore.getInitialState(), true);
  useSearchStore.setState(useSearchStore.getInitialState(), true);
  useAppModeStore.setState(useAppModeStore.getInitialState(), true);
  useLineageStore.setState(useLineageStore.getInitialState(), true);
  useGlobalSearchStore.setState(useGlobalSearchStore.getInitialState(), true);
  useActiveModuleStore.setState(useActiveModuleStore.getInitialState(), true);
  useContextCenterMenuStore.setState(
    useContextCenterMenuStore.getInitialState(),
    true
  );
  usePersonalSpaceStore.setState({
    activePanel: null,
    exitGuard: null,
    suppressHashClear: false,
  });
};

// msw 2 reads onUnhandledRequest and msw 3 onUnhandledFrame; Collate compiles
// this file against its own msw, so both names stay until both repos are on 3.
const startOptions = {
  quiet: true,
  onUnhandledRequest: 'bypass',
  onUnhandledFrame: 'bypass',
} as const;

const recordUnhandledApiCall = ({ request }: { request: Request }) => {
  const { pathname, searchParams } = new URL(request.url);
  // Only API traffic must be mocked; Vite module/asset requests pass through.
  if (pathname.startsWith('/api/')) {
    // index/q identify which picker a stray search came from.
    const hint = ['index', 'q']
      .filter((key) => searchParams.has(key))
      .map((key) => `${key}=${searchParams.get(key)}`)
      .join('&');
    unhandledApiCalls.push(
      `${request.method} ${pathname}${hint ? `?${hint}` : ''}`
    );
  }
};

beforeAll(async () => {
  worker.events.on('request:unhandled', recordUnhandledApiCall);
  await worker.start(startOptions);
});

afterEach(async () => {
  // vitest-browser-react only unmounts in the next test's beforeEach. Unmount
  // first so the page can't refetch against reset handlers or the reset URL.
  await cleanup();
  // A mutation's onSettled refetch can start a moment after the last
  // assertion: wait until requests stop, so it finishes against this test's
  // handlers rather than being reported as unhandled in the next one.
  try {
    await networkIdle();
  } finally {
    // Reset even when a request never settled, so one hung request fails only
    // its own test instead of leaking handlers, URL and storage into the next.
    // Every API call a page makes must be mocked on purpose, so a test can
    // never pass because a request silently failed.
    const unhandled = [...new Set(unhandledApiCalls.splice(0))];
    worker.resetHandlers();
    globalThis.history.replaceState(null, '', runnerUrl);
    // The settings modal's hash lives in module state, which the URL reset above does not reach.
    resetSettingsHashForTests();
    localStorage.clear();
    resetStores();
    // Explore keeps search results for 30 s across mounts (as across a user's
    // tab switches); a later test would render this test's results first.
    useExploreCache.getState().clearCache();
    // The app's singleton query client caches permissions under
    // permissionQueryKeys; a test signed in as another persona would read them.
    queryClient.clear();
    // Settings are cached for the page load, and every test runs in the same
    // page: the next test would read this test's settings instead of its own.
    invalidateBootstrapRequest();
    // Toasts queue as module state whether or not a ToastProvider is mounted;
    // left over, they show in the next test that mounts one, over its rows.
    toastQueue.clear();
    tokenStore.clear();

    expect(unhandled, 'API calls without an MSW handler').toEqual([]);
  }
});

afterAll(() => worker.stop());
