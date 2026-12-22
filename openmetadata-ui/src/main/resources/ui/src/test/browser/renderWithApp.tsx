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
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { http, HttpResponse } from 'msw';
import { ReactNode, useState } from 'react';
import { RouterProvider } from 'react-aria-components';
import { DndProvider } from 'react-dnd';
import { HTML5Backend } from 'react-dnd-html5-backend';
import {
  BrowserRouter,
  Route,
  Routes,
  useLocation,
  useNavigate,
} from 'react-router-dom';
import { render } from 'vitest-browser-react';
import AuthenticatedAppRouter from '../../components/AppRouter/AuthenticatedAppRouter';
import AppModeRoutes from '../../components/platform/ai-shell/AppModeRoutes/AppModeRoutes';
import ApplicationsProvider from '../../components/Settings/Applications/ApplicationsProvider/ApplicationsProvider';
import { AI_APP_MODE } from '../../constants/appMode.constants';
import AirflowStatusProvider from '../../context/AirflowStatusProvider/AirflowStatusProvider';
import AsyncDeleteProvider from '../../context/AsyncDeleteProvider/AsyncDeleteProvider';
import PermissionProvider from '../../context/PermissionProvider/PermissionProvider';
import RuleEnforcementProvider from '../../context/RuleEnforcementProvider/RuleEnforcementProvider';
import { ThemeProvider as UntitledUIThemeProvider } from '../../context/UntitledUIThemeProvider/theme-provider';
import { User } from '../../generated/entity/teams/user';
import { usePersistentStorage } from '../../hooks/currentUserStore/useCurrentUserStore';
import { useApplicationStore } from '../../hooks/useApplicationStore';
import { useAppModeStore } from '../../hooks/useAppMode';
import { useRouterHref } from '../../hooks/useRouterHref';
import { ADMIN_USER } from './fixtures/user';
import { worker } from './msw';

/** Same bridge AuthenticatedApp uses so react-aria links/menus navigate via the router. */
const AriaRouterBridge = ({ children }: { children: ReactNode }) => {
  const navigate = useNavigate();

  return (
    <RouterProvider navigate={navigate} useHref={useRouterHref}>
      {children}
    </RouterProvider>
  );
};

/** Mirrors the router's current URL into the DOM so tests can assert on it. */
const LocationProbe = () => {
  const location = useLocation();

  return (
    <output hidden data-testid="__location">
      {location.pathname + location.search}
    </output>
  );
};

export interface RenderWithAppOptions {
  /** Initial URL, e.g. `/table/svc.db.schema.orders?pageSize=15`. */
  url: string;
  /** Route pattern the page is mounted under, e.g. `/table/:fqn/*`. */
  path: string;
}

/**
 * The subset of AuthenticatedApp's providers a page under test needs. Grows as
 * more pages are covered; each one is the real provider, never a stub.
 */
const AppProviders = ({ children }: { children: ReactNode }) => {
  const [queryClient] = useState(
    () => new QueryClient({ defaultOptions: { queries: { retry: false } } })
  );

  return (
    <QueryClientProvider client={queryClient}>
      <UntitledUIThemeProvider>
        {/* Production (AppRoot) routes with transitions; Playwright turns
              them off via isPlaywrightEnv(), which hides transition races. */}
        <BrowserRouter useTransitions>
          <AriaRouterBridge>
            <RuleEnforcementProvider>
              <DndProvider backend={HTML5Backend}>
                {children}
                <LocationProbe />
              </DndProvider>
            </RuleEnforcementProvider>
          </AriaRouterBridge>
        </BrowserRouter>
      </UntitledUIThemeProvider>
    </QueryClientProvider>
  );
};

/**
 * A real BrowserRouter on the real window URL, like production. (Several
 * hooks, e.g. useTableFilters, read globalThis.location directly, so a
 * MemoryRouter would diverge from what users get.) setup.ts restores it.
 */
const goTo = (url: string) => globalThis.history.replaceState(null, '', url);

/**
 * Renders one component under a route pattern. Real router, react-query, i18n
 * and styles; only the network is fake (MSW). No component mocks.
 */
export const renderWithApp = (
  ui: ReactNode,
  { url, path }: RenderWithAppOptions
) => {
  goTo(url);

  return render(
    <AppProviders>
      <Routes>
        <Route element={ui} path={path} />
        {/* A link the test follows off the page lands here instead of
            warning "No routes matched location"; currentUrl() asserts it. */}
        <Route element={null} path="*" />
      </Routes>
    </AppProviders>
  );
};

export interface RenderAppOptions {
  /** The router to mount; a distribution (Collate) passes its own. */
  router?: ReactNode;
  /** Extra providers a distribution's app adds around the router. */
  wrap?: (app: ReactNode) => ReactNode;
  /**
   * Mount as a user who has never opened AI mode, so the AI shell opens its
   * intro video. Off by default: that modal makes the rest of the page inert.
   */
  isFirstAiModeVisit?: boolean;
}

/**
 * Renders the whole signed-in app at a URL through the real
 * AuthenticatedAppRouter, so routing, lazy pages and route params are exactly
 * what production does. Use this for page-level tests.
 */
export const renderApp = (
  url: string,
  user: User = ADMIN_USER,
  {
    router = <AuthenticatedAppRouter />,
    wrap = (app) => app,
    isFirstAiModeVisit = false,
  }: RenderAppOptions = {}
) => {
  if (!isFirstAiModeVisit) {
    usePersistentStorage
      .getState()
      .setUserPreference(user.name, { hasSeenAiModeIntroVideo: true });
  }
  useApplicationStore.setState({
    currentUser: user,
    isAuthenticated: true,
    isAuthenticating: false,
  });
  goTo(url);

  return render(
    <AppProviders>
      {wrap(
        <PermissionProvider>
          <ApplicationsProvider>
            <AsyncDeleteProvider>
              <AirflowStatusProvider>{router}</AirflowStatusProvider>
            </AsyncDeleteProvider>
          </ApplicationsProvider>
        </PermissionProvider>
      )}
    </AppProviders>
  );
};

/**
 * Renders the signed-in app in AI mode: the app-mode shell (`AppModeRoutes`)
 * in place of the classic routes, as AppRouter does when the stored mode is AI.
 * Serves what the shell's sidebar reads (the signed-in user, the server
 * version); a test's own handlers, added later, take precedence. setup.ts
 * resets the mode after each test.
 *
 * `mountApp` (app-mode/appMode.tsx) is for tests of the shell itself: it
 * mounts the whole AppRouter as the admin and needs `serveShellChrome`. This
 * mounts only the AI shell, for any user, so a page test serves just its page.
 */
export const renderAiApp = (
  url: string,
  user: User = ADMIN_USER,
  options: Omit<RenderAppOptions, 'router'> = {}
) => {
  worker.use(
    http.get('/api/v1/users/name/:name', () => HttpResponse.json(user)),
    http.get('/api/v1/system/version', () =>
      HttpResponse.json({ version: '1.12.0' })
    )
  );
  useAppModeStore.setState({ currentMode: AI_APP_MODE });

  return renderApp(url, user, { ...options, router: <AppModeRoutes /> });
};

export const currentUrl = () =>
  document.querySelector('[data-testid="__location"]')?.textContent ?? '';
