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
import { http, HttpResponse } from 'msw';
import { afterEach, beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  AI_APP_MODE,
  APP_MODE_HINT_STORAGE_KEY,
  APP_MODE_HINT_TTL_MS,
  APP_MODE_SESSION_KEY,
  DEFAULT_APP_MODE,
} from '../../../constants/appMode.constants';
import { DefaultAppMode } from '../../../generated/api/configuration/appConfiguration';
import { resetBackendSyncState } from '../../../hooks/currentUserStore/useCurrentUserStore';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';
import { scaled, suiteTimeout } from '../timeouts';
import { mountApp, serveShellChrome } from './appMode';

const PREFERENCE_URL = `/api/v1/users/${ADMIN_USER.id}/preferences/appMode`;

const readJson = (storage: Storage, key: string) => {
  const raw = storage.getItem(key);

  return raw === null ? null : JSON.parse(raw);
};

/**
 * Answers the preference endpoint as UserResource does: PUT stores the entry
 * and returns the user's UserPreferences, DELETE removes it.
 */
const servePreference = () => {
  const requests: { method: string; body: unknown }[] = [];
  worker.use(
    http.put(PREFERENCE_URL, async ({ request }) => {
      const body = await request.json();
      requests.push({ method: 'PUT', body });

      return HttpResponse.json({ userId: ADMIN_USER.id, preferences: [body] });
    }),
    http.delete(PREFERENCE_URL, () => {
      requests.push({ method: 'DELETE', body: null });

      return HttpResponse.json({ userId: ADMIN_USER.id, preferences: [] });
    })
  );

  return requests;
};

/** Opens My Data in the classic shell. */
const mountClassic = async () => {
  // The classic My Data page's service count: an empty estate.
  worker.use(
    http.get('/api/v1/services/overview', () =>
      HttpResponse.json({
        counts: {},
        data: [],
        paging: { total: 0 },
        serviceTypeCounts: {},
        total: 0,
      })
    )
  );
  await mountApp('/my-data', DefaultAppMode.Classic);

  await expect
    .element(page.getByTestId('left-sidebar'), { timeout: scaled(60_000) })
    .toBeVisible();
};

/** Switches Classic → AI from the classic sidebar. */
const switchToAi = async () => {
  const classicSidebar = page.getByTestId('left-sidebar');
  await userEvent.click(
    classicSidebar.getByTestId('app-mode-switcher-trigger')
  );
  await userEvent.click(page.getByTestId('app-mode-option-ai'));

  await expect
    .element(page.getByTestId('ask-sidebar'), { timeout: scaled(60_000) })
    .toBeVisible();
};

const openAiSwitcher = async () => {
  await userEvent.click(
    page.getByTestId('ask-sidebar').getByTestId('app-mode-switcher-trigger')
  );
  const card = page.getByTestId('app-mode-switcher-card');

  await expect.element(card).toBeVisible();

  return card.getByTestId('app-mode-remember-toggle');
};

describe('App mode switcher', suiteTimeout(120_000), () => {
  beforeEach(() => {
    serveShellChrome();
    // setup.ts clears localStorage between tests, not sessionStorage.
    sessionStorage.removeItem(APP_MODE_SESSION_KEY);
  });

  afterEach(() => {
    sessionStorage.removeItem(APP_MODE_SESSION_KEY);
    resetBackendSyncState();
  });

  test('switching Classic → AI renders the AI shell and writes the session tuple and cross-tab hint', async () => {
    await mountClassic();

    // Starts in Classic: no AI shell, and the tab holds no AI mode.
    await expect
      .element(page.getByTestId('ask-sidebar'))
      .not.toBeInTheDocument();
    expect(
      readJson(sessionStorage, APP_MODE_SESSION_KEY)?.mode ?? DEFAULT_APP_MODE
    ).toBe(DEFAULT_APP_MODE);

    await switchToAi();

    await expect
      .element(page.getByTestId('left-sidebar'))
      .not.toBeInTheDocument();
    // What the switch itself wrote: a manual AI tuple for this tab.
    expect(readJson(sessionStorage, APP_MODE_SESSION_KEY)).toMatchObject({
      mode: AI_APP_MODE,
      source: 'manual',
    });

    const hint = readJson(localStorage, APP_MODE_HINT_STORAGE_KEY);

    expect(hint?.mode).toBe(AI_APP_MODE);
    expect(Date.now() - hint?.ts).toBeLessThan(APP_MODE_HINT_TTL_MS);
  });

  test('ticking "remember" in AI mode PUTs the typed-union appMode preference', async () => {
    const requests = servePreference();
    await mountClassic();
    await switchToAi();
    const remember = await openAiSwitcher();

    await userEvent.click(remember);

    await expect.poll(() => requests).toHaveLength(1);
    await expect
      .element(remember.getByRole('checkbox'))
      .toHaveAttribute('aria-checked', 'true');

    expect(requests[0]).toEqual({
      method: 'PUT',
      body: { type: 'appMode', config: { value: 'ai' } },
    });
  });

  test('unticking "remember" DELETEs the appMode preference', async () => {
    const requests = servePreference();
    await mountClassic();
    await switchToAi();
    const remember = await openAiSwitcher();
    await userEvent.click(remember);

    await expect.poll(() => requests).toHaveLength(1);

    await userEvent.click(remember);

    await expect.poll(() => requests).toHaveLength(2);
    await expect
      .element(remember.getByRole('checkbox'))
      .toHaveAttribute('aria-checked', 'false');

    expect(requests[1]).toEqual({ method: 'DELETE', body: null });
  });
});
