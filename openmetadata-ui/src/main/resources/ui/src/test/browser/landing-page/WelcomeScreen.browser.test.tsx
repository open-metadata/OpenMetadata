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
 * playwright/e2e/Features/WelcomeScreen.spec.ts, classic mode: the first
 * visit to the home page shows the welcome screen once and records it on the
 * user (`PATCH /users/{id}`, `isFirstTimeUser: false`); its connect button
 * opens the database service wizard. The server keeping the flag across
 * sessions is `UserResourceIT#test_isFirstTimeUserPersistsAcrossSessionsAndPut`.
 */
import { Operation } from 'fast-json-patch';
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import { User } from '../../../generated/entity/teams/user';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { serveLandingPage } from './landingPage';

const FIRST_LOGIN: User = { ...ADMIN_USER, isFirstTimeUser: true };

/** `PATCH /users/{id}` as the server applies it, recording each body. */
const serveUserPatch = () => {
  const patches: Operation[][] = [];
  worker.use(
    http.patch('/api/v1/users/:id', async ({ request }) => {
      const ops = (await request.json()) as Operation[];
      patches.push(ops);

      return HttpResponse.json({ ...FIRST_LOGIN, isFirstTimeUser: false });
    })
  );

  return patches;
};

const welcome = () => page.getByTestId('welcome-screen');

const openHome = async (user: User) => {
  await renderApp('/my-data', user);

  await expect
    .element(
      page
        .getByTestId('welcome-screen')
        .or(page.getByTestId('home-page-surface')),
      { timeout: scaled(60_000) }
    )
    .toBeVisible();
};

describe('First-login welcome screen', suiteTimeout(120_000), () => {
  test('shows once on the classic home and closes to the landing page', async () => {
    serveLandingPage(FIRST_LOGIN);
    const patches = serveUserPatch();
    await openHome(FIRST_LOGIN);

    await expect.element(welcome()).toBeVisible();
    await expect.element(page.getByTestId('welcome-screen-img')).toBeVisible();
    await expect
      .poll(() => patches)
      .toEqual([[{ op: 'add', path: '/isFirstTimeUser', value: false }]]);

    await userEvent.click(page.getByTestId('welcome-screen-close-btn'));

    await expect.element(page.getByTestId('home-page-surface')).toBeVisible();
    await expect.element(welcome()).not.toBeInTheDocument();

    // The next visit, in this browser or another, signs in as the user the
    // server now holds.
    await cleanup();
    await openHome({ ...FIRST_LOGIN, isFirstTimeUser: false });

    await expect.element(page.getByTestId('home-page-surface')).toBeVisible();
    await expect.element(welcome()).not.toBeInTheDocument();
    expect(patches).toHaveLength(1);
  });

  test('classic: connect a data source opens the database service wizard', async () => {
    serveLandingPage(FIRST_LOGIN);
    serveUserPatch();
    await openHome(FIRST_LOGIN);

    await userEvent.click(page.getByTestId('welcome-screen-connect-btn'));

    const connectors = page.getByTestId('select-service');

    await expect
      .element(connectors.getByTestId('Mysql'), { timeout: scaled(60_000) })
      .toBeVisible();
    await expect
      .element(connectors.getByTestId('Looker'))
      .not.toBeInTheDocument();
    expect(currentUrl()).toContain('/databaseServices/add-service');
  });
});
