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

import { act } from '@testing-library/react';

// Mock the lazy route-chunk targets so the dynamic imports resolve to
// lightweight stubs instead of pulling the real page/component graphs.
// The factories record their own invocation so we can assert the imports
// were actually triggered (and not silently swallowed).  Variables prefixed
// with `mock` are exempt from Jest's hoisting rule, so they are safe to
// reference inside the factory closures.
const mockExplorePageLoaded = jest.fn();
const mockEntityRouterLoaded = jest.fn();

jest.mock('../pages/ExplorePage/ExplorePageV1.component', () => {
  mockExplorePageLoaded();

  return { __esModule: true, default: () => null };
});

jest.mock('../components/AppRouter/EntityRouter', () => {
  mockEntityRouterLoaded();

  return { __esModule: true, default: () => null };
});

// Simplified idle-callback signature used by the tests — the real DOM lib
// types `requestIdleCallback` with an `IdleRequestCallback` that receives an
// `IdleDeadline`, but the util casts to a zero-arg `() => void` form, so
// the spy uses the same shape.
type IdleFn = (cb: () => void, options?: { timeout: number }) => number;

// Install or remove `requestIdleCallback` on the jsdom window (which does
// not implement it natively) so each test starts from a known baseline.
const setRequestIdleCallback = (fn: IdleFn | undefined): void => {
  (
    window as unknown as { requestIdleCallback: IdleFn | undefined }
  ).requestIdleCallback = fn;
};

// Re-require the util after jest.resetModules() so each test gets a fresh
// module instance whose dynamic imports trigger the mock factories again.
const loadUtil = (): typeof import('./idlePrefetchRoutes') =>
  require('./idlePrefetchRoutes');

describe('idlePrefetchRoutes', () => {
  let setTimeoutSpy: jest.SpyInstance;

  beforeEach(() => {
    localStorage.clear();
    jest.clearAllMocks();
    jest.resetModules();
    setTimeoutSpy = jest.spyOn(window, 'setTimeout');
    setRequestIdleCallback(undefined);
  });

  afterEach(() => {
    setTimeoutSpy.mockRestore();
    setRequestIdleCallback(undefined);
  });

  it('skips all scheduling when the opt-out flag is set', () => {
    localStorage.setItem('OM_DISABLE_ROUTE_PREFETCH', 'true');

    loadUtil().idlePrefetchRoutes();

    expect(setTimeoutSpy).not.toHaveBeenCalled();
  });

  it('does not import route chunks when the opt-out flag is set', () => {
    localStorage.setItem('OM_DISABLE_ROUTE_PREFETCH', 'true');

    loadUtil().idlePrefetchRoutes();
    jest.advanceTimersByTime(3000);

    expect(mockExplorePageLoaded).not.toHaveBeenCalled();
    expect(mockEntityRouterLoaded).not.toHaveBeenCalled();
  });

  it('falls back to a 2s setTimeout when requestIdleCallback is unavailable', () => {
    // jsdom provides no requestIdleCallback, so the util must use setTimeout.
    loadUtil().idlePrefetchRoutes();

    expect(setTimeoutSpy).toHaveBeenCalledTimes(1);
    expect(setTimeoutSpy.mock.calls[0][1]).toBe(2000);
  });

  it('prefers requestIdleCallback over setTimeout when available', () => {
    const idleSpy = jest.fn((cb: () => void) => {
      cb();

      return 0;
    });
    setRequestIdleCallback(idleSpy);

    loadUtil().idlePrefetchRoutes();

    expect(idleSpy).toHaveBeenCalledTimes(1);
    expect(setTimeoutSpy).not.toHaveBeenCalled();
  });

  it('triggers the Explore and EntityRouter chunk imports once the idle callback fires', async () => {
    const idleSpy = jest.fn((cb: () => void) => {
      cb();

      return 0;
    });
    setRequestIdleCallback(idleSpy);

    loadUtil().idlePrefetchRoutes();

    // Dynamic import() resolves on the microtask queue — flush it so the
    // mocked module factories actually run before we assert.
    await act(async () => {
      await Promise.resolve();
    });

    expect(mockExplorePageLoaded).toHaveBeenCalledTimes(1);
    expect(mockEntityRouterLoaded).toHaveBeenCalledTimes(1);
  });

  it('triggers chunk imports via the setTimeout fallback path', async () => {
    loadUtil().idlePrefetchRoutes();

    jest.advanceTimersByTime(2000);
    await act(async () => {
      await Promise.resolve();
    });

    expect(mockExplorePageLoaded).toHaveBeenCalledTimes(1);
    expect(mockEntityRouterLoaded).toHaveBeenCalledTimes(1);
  });

  it('swallows import failures without throwing', async () => {
    // Re-mock one target to reject so the .catch(() => undefined) path is hit.
    jest.resetModules();
    jest.doMock('../pages/ExplorePage/ExplorePageV1.component', () => {
      throw new Error('chunk fetch failed');
    });

    const { idlePrefetchRoutes: withFailingImport } = loadUtil();

    const idleSpy = jest.fn((cb: () => void) => {
      cb();

      return 0;
    });
    setRequestIdleCallback(idleSpy);

    expect(() => withFailingImport()).not.toThrow();

    // Flush the rejected import promise so it doesn't surface as an
    // unhandled rejection after the test ends.
    await act(async () => {
      await Promise.resolve();
    });
  });
});
