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
/**
 * playwright/e2e/Features/ProfilePreferences.spec.ts: the Preferences panel's
 * theme and compact sidebar. Everything there is per device (localStorage),
 * so a "reload" is the page mounted again over the same storage. The
 * language test stays in Playwright: choosing a language reloads the app.
 */
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test } from 'vitest';
import { cdp, page, userEvent } from 'vitest/browser';
import AppSidebar from '../../../components/AppSidebar/AppSidebar.component';
import PreferencesPanel from '../../../components/discovery/personal-space/Profile/tabs/preferences/PreferencesPanel';
import NavBar from '../../../components/NavBar/NavBar';
import Sidebar from '../../../components/platform/ai-shell/Sidebar/Sidebar';
import { AI_APP_MODE } from '../../../constants/appMode.constants';
import { useAppModeStore } from '../../../hooks/useAppMode';
import { ADMIN_USER } from '../fixtures/user';
import { EMPTY_LIST, worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const root = () => document.documentElement;
const isDark = () => root().classList.contains('dark-mode');

/** Chromium's DevTools session (typed by the Playwright provider). */
type DevTools = { send: (method: string, params: object) => Promise<unknown> };

/** The OS colour scheme, as `prefers-color-scheme` reports it. */
const emulateScheme = (scheme: 'light' | 'dark') =>
  (cdp() as unknown as DevTools).send('Emulation.setEmulatedMedia', {
    features: [{ name: 'prefers-color-scheme', value: scheme }],
  });

/**
 * What the navbar and sidebars read on start: no natural-language search, the
 * server version, the signed-in user, no domains and no open tasks.
 */
const serveShell = () =>
  worker.use(
    http.get('/api/v1/system/search/nlq', () => HttpResponse.json(false)),
    http.get('/api/v1/system/version', () =>
      HttpResponse.json({ version: '1.12.0' })
    ),
    http.get('/api/v1/users/name/:name', () => HttpResponse.json(ADMIN_USER)),
    http.get('/api/v1/domains/hierarchy', () => HttpResponse.json(EMPTY_LIST)),
    http.get('/api/v1/tasks/visible', () => HttpResponse.json(EMPTY_LIST))
  );

const aiMode = () => useAppModeStore.setState({ currentMode: AI_APP_MODE });

/** Mounts the Preferences panel, as the profile's Preferences tab does. */
const openPreferences = async () => {
  const screen = await renderApp('/my-data', undefined, {
    router: <PreferencesPanel />,
  });

  await expect
    .element(page.getByTestId('preferences-panel'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  return screen;
};

describe('Profile preferences', suiteTimeout(120_000), () => {
  afterEach(async () => {
    await emulateScheme('light');
    root().classList.remove('dark-mode');
  });

  test('theme: an explicit choice applies at once and survives a reload', async () => {
    await emulateScheme('light');
    aiMode();
    const screen = await openPreferences();

    expect(isDark()).toBe(false);

    await userEvent.click(page.getByTestId('theme-preference-dark'));

    await expect.poll(isDark).toBe(true);

    await screen.unmount();
    await openPreferences();

    await expect.poll(isDark).toBe(true);

    await userEvent.click(page.getByTestId('theme-preference-light'));

    await expect.poll(isDark).toBe(false);
  });

  test('theme: System follows the operating system, including live changes', async () => {
    await emulateScheme('dark');
    aiMode();
    const screen = await openPreferences();

    // Light stays the default until the user chooses System.
    expect(isDark()).toBe(false);

    await userEvent.click(page.getByTestId('theme-preference-system'));

    await expect.poll(isDark).toBe(true);

    await emulateScheme('light');

    await expect.poll(isDark).toBe(false);

    await emulateScheme('dark');
    await screen.unmount();
    await openPreferences();

    await expect.poll(isDark).toBe(true);
  });

  test('theme: classic mode is always light and keeps the stored dark choice for AI mode', async () => {
    localStorage.setItem('ui-theme', 'dark');
    serveShell();
    await renderApp('/my-data', undefined, {
      router: (
        <>
          <NavBar />
          <AppSidebar />
        </>
      ),
    });

    await expect
      .element(page.getByTestId('dropdown-profile'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();
    expect(isDark()).toBe(false);

    await userEvent.click(page.getByTestId('dropdown-profile'));

    await expect
      .element(page.getByRole('switch', { name: 'Dark mode' }))
      .not.toBeInTheDocument();

    await userEvent.keyboard('{Escape}');

    await userEvent.click(page.getByTestId('app-mode-switcher-trigger'));
    await userEvent.click(page.getByTestId('app-mode-option-ai'));

    await expect.poll(isDark).toBe(true);
    expect(localStorage.getItem('ui-theme')).toBe('dark');
  });

  test('compact sidebar: the toggle collapses the open sidebar to the icon rail', async () => {
    aiMode();
    serveShell();
    await renderApp('/', undefined, {
      router: (
        <>
          <Sidebar />
          <PreferencesPanel />
        </>
      ),
    });
    const sidebar = page.getByTestId('ask-sidebar');
    const isCollapsed = () =>
      sidebar.element().classList.contains('ask-sidebar--collapsed');

    await expect.element(sidebar, { timeout: scaled(60_000) }).toBeVisible();
    await expect.poll(isCollapsed).toBe(false);

    await userEvent.click(page.getByTestId('compact-sidebar-toggle'));

    await expect.poll(isCollapsed).toBe(true);

    await userEvent.click(page.getByTestId('compact-sidebar-toggle'));

    await expect.poll(isCollapsed).toBe(false);
  });
});
