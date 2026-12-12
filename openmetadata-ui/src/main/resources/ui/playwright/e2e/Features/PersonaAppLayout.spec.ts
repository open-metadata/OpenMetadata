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
 * Persona App Layout: an admin sets a persona's app mode, default landing page
 * and per-page default views; users of that persona land on the landing page
 * whenever the app opens at `/` (after sign-in or in a new tab, in either app
 * mode) and list pages open in the chosen view.
 */

import { Browser, BrowserContext, Page } from '@playwright/test';
import { Document } from '../../../src/generated/entity/docStore/document';
import {
  AppMode,
  PageViewMode,
} from '../../../src/generated/type/personaPreferences';
import { expect } from '../../support/fixtures/base';
import { installServerLoadReducers } from '../../support/fixtures/serverLoad';
import { PersonaClass } from '../../support/persona/PersonaClass';
import { UserClass } from '../../support/user/UserClass';
import { performAdminLogin } from '../../utils/admin';
import { deleteFixtureEntity, settleAll } from '../../utils/apiResponse';
import { waitForAllLoadersToDisappear } from '../../utils/entity';
import {
  createPersonaAppLayoutDoc,
  setDefaultPersona,
} from '../../utils/persona';
import { captureRecoverableStorageState } from '../../utils/storageStateRecovery';
import { performUserLogin } from '../../utils/user';
import { test as base } from '../fixtures/pages';

// Glossary opens its first glossary (`/glossary/<name>`) when one exists.
const GLOSSARY_URL = /\/glossary(\/|\?|#|$)/;

const classicUser = new UserClass();
const aiUser = new UserClass();
const classicPersona = new PersonaClass();
const aiPersona = new PersonaClass();

type SessionState = Awaited<ReturnType<BrowserContext['storageState']>>;

// Filled by beforeAll once each persona user has signed in.
let classicUserSession: SessionState;
let aiUserSession: SessionState;

const signInAndSaveSession = async (browser: Browser, user: UserClass) => {
  const { page, afterAction } = await performUserLogin(browser, user);
  // Signing in lands on the persona's default landing page. Checked here,
  // before the session is saved, because every test starts from that session.
  await expect(page).toHaveURL(GLOSSARY_URL);
  const session = await captureRecoverableStorageState(page.context());
  await afterAction();

  return session;
};

// Opens the app at `/` in a fresh context restored from a saved session, the
// way a signed-in user opens it in a new window.
const openAppAsUser = async (browser: Browser, session: SessionState) => {
  const context = await browser.newContext({ storageState: session });
  await installServerLoadReducers(context);
  const page = await context.newPage();
  // `/` redirects, so wait only for the first commit.
  await page.goto('/', { waitUntil: 'commit' });

  return page;
};

const test = base.extend<{ classicUserPage: Page; aiUserPage: Page }>({
  classicUserPage: async ({ browser }, use) => {
    const page = await openAppAsUser(browser, classicUserSession);
    await use(page);
    await page.context().close();
  },
  aiUserPage: async ({ browser }, use) => {
    const page = await openAppAsUser(browser, aiUserSession);
    await use(page);
    await page.context().close();
  },
});

test.describe('Persona App Layout for the persona users', () => {
  const layoutDocs: Document[] = [];

  test.beforeAll(
    'Create the personas, their users and App Layout documents',
    async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);

      await settleAll([
        classicUser.create(apiContext),
        aiUser.create(apiContext),
      ]);
      await settleAll([
        classicPersona.create(apiContext, [classicUser.responseData.id]),
        aiPersona.create(apiContext, [aiUser.responseData.id]),
      ]);
      layoutDocs.push(
        ...(await Promise.all([
          createPersonaAppLayoutDoc(apiContext, classicPersona, {
            appMode: AppMode.Classic,
            defaultLandingPage: '/glossary',
            defaultViewModes: {
              domains: PageViewMode.Tree,
              dataProducts: PageViewMode.Card,
            },
          }),
          createPersonaAppLayoutDoc(apiContext, aiPersona, {
            appMode: AppMode.AI,
            defaultLandingPage: '/glossary',
          }),
        ]))
      );
      await settleAll([
        setDefaultPersona(apiContext, classicUser, classicPersona),
        setDefaultPersona(apiContext, aiUser, aiPersona),
      ]);
      [classicUserSession, aiUserSession] = await Promise.all([
        signInAndSaveSession(browser, classicUser),
        signInAndSaveSession(browser, aiUser),
      ]);

      await afterAction();
    }
  );

  test.afterAll(
    'Delete the personas, their users and App Layout documents',
    async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);

      await settleAll([
        ...layoutDocs.map((doc) =>
          deleteFixtureEntity(
            apiContext,
            `/api/v1/docStore/${doc.id}?hardDelete=true`
          )
        ),
        classicUser.delete(apiContext),
        aiUser.delete(apiContext),
      ]);
      await settleAll([
        classicPersona.delete(apiContext),
        aiPersona.delete(apiContext),
      ]);

      await afterAction();
    }
  );

  // Stays in Playwright: a real sign-in and address-bar navigation to / (whole-app reload) as a persona user
  test('opening / lands on the default landing page, again after leaving it', async ({
    classicUserPage,
  }) => {
    await test.step('Opening the app at / lands on the default landing page', async () => {
      await expect(classicUserPage).toHaveURL(GLOSSARY_URL);
    });

    await test.step('Entering / in the address bar lands there again', async () => {
      await classicUserPage.goto('/explore', { waitUntil: 'domcontentloaded' });
      await waitForAllLoadersToDisappear(classicUserPage);
      // `/` redirects, so wait only for the first commit.
      await classicUserPage.goto('/', { waitUntil: 'commit' });

      await expect(classicUserPage).toHaveURL(GLOSSARY_URL);
    });
  });

  // Stays in Playwright: opens new browser tabs at / and at a deep link (whole-app reload)
  test('a new tab at / opens the landing page; a deep link stays put', async ({
    classicUserPage,
  }) => {
    await test.step('Open the app root in a new tab', async () => {
      const rootTab = await classicUserPage.context().newPage();
      // `/` redirects, so wait only for the first commit.
      await rootTab.goto('/', { waitUntil: 'commit' });

      await expect(rootTab).toHaveURL(GLOSSARY_URL);
    });

    await test.step('Open a deep link in a new tab', async () => {
      const deepLinkTab = await classicUserPage.context().newPage();
      await deepLinkTab.goto('/explore', { waitUntil: 'domcontentloaded' });
      await waitForAllLoadersToDisappear(deepLinkTab);

      await expect(deepLinkTab).toHaveURL(/\/explore/);
    });
  });

  // Stays in Playwright: a real sign-in as an AI-mode persona user; the boot-time landing redirect only exists on a full app load
  test('an AI persona lands on its default landing page too', async ({
    aiUserPage,
  }) => {
    // The AI sidebar proves the AI route tree mounted.
    await expect(aiUserPage.getByTestId('ask-sidebar')).toBeVisible();
    await expect(aiUserPage).toHaveURL(GLOSSARY_URL);
  });

  // Stays in Playwright: cross-page journey for a signed-in persona user: preferences resolved at boot, then applied on the Domains and Data Products pages
  test('list pages open in the view the persona picked', async ({
    classicUserPage,
  }) => {
    await test.step('Domains opens in Tree view', async () => {
      await classicUserPage.goto('/domain', { waitUntil: 'domcontentloaded' });
      await waitForAllLoadersToDisappear(classicUserPage);

      await expect(
        classicUserPage.getByTestId('tree-view-toggle')
      ).toHaveAttribute('aria-checked', 'true');
    });

    await test.step('Data Products opens in Grid view', async () => {
      await classicUserPage.goto('/dataProduct', {
        waitUntil: 'domcontentloaded',
      });
      await waitForAllLoadersToDisappear(classicUserPage);

      await expect(
        classicUserPage.getByTestId('card-view-toggle')
      ).toHaveAttribute('aria-checked', 'true');
    });
  });
});
