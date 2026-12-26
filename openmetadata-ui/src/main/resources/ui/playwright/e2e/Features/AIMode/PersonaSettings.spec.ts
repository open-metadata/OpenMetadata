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
 * Persona settings inside the AI-mode personal-space modal (`#personas/...`).
 *
 * Home page and entity-level (Governance / Data Assets → entity) customization
 * leave the modal for a full-page view rendered in normal document flow, so
 * every dialog it opens must sit on top and be usable. Leaving that view —
 * including discarding unsaved changes — must land back in the modal, never on
 * the legacy `/settings/persona/...` page.
 */

import { expect, Page, Response } from '@playwright/test';
import { DOMAIN_TAGS } from '../../../constant/config';
import { migratedTo } from '../../../constant/migration';
import { PersonaClass } from '../../../support/persona/PersonaClass';
import { UserClass } from '../../../support/user/UserClass';
import { performAdminLogin } from '../../../utils/admin';
import { selectOption } from '../../../utils/advancedSearch';
import { deleteFixtureEntity, settleAll } from '../../../utils/apiResponse';
import {
  fillDescriptionBox,
  redirectToHomePage,
  uuid,
} from '../../../utils/common';
import {
  addCuratedAssetsWidget,
  selectAssetTypes,
  waitForLandingPageWidget,
} from '../../../utils/customizeLandingPage';
import { waitForAllLoadersToDisappear } from '../../../utils/entity';
import { waitForSearchIndexed } from '../../../utils/polling';
import { waitForResponseWithStatus } from '../../../utils/waitHelpers';
import { test } from '../../fixtures/pages';
import { enableAiAppMode } from '../../Utils/appMode';

/**
 * The Home page customize route renders the real landing page, so every widget
 * on it fetches its own data. `/metadata/types/customProperties` is by far the
 * slowest of those — ~17s against a local stack — and the page sits on its boot
 * spinner until it answers. Waiting for that response is deterministic, where
 * `waitForAllLoadersToDisappear` can only count down a timeout and reports a
 * still-booting page as "no loaders yet". Only a request issued after the wait
 * is armed counts, so a fetch the booted Home page still has in flight cannot
 * satisfy it early.
 */
const waitForCustomProperties = async (page: Page) => {
  const request = await page.waitForRequest(
    (req) =>
      req.url().includes('/api/v1/metadata/types/customProperties') &&
      req.method() === 'GET'
  );
  const response = await request.response();

  expect(response?.status()).toBe(200);
};

/**
 * Open the persona settings from its hash deep link — the same link the
 * copy-link button produces — and wait for the persona to load. The link is
 * opened in the booted app rather than as a cold load: the boot's auth and
 * landing redirects can replace the URL before the settings store reads its
 * hash, and the app then settles on Home without ever requesting the persona.
 */
const openPersonaSettings = async (
  page: Page,
  personaName: string,
  subPath = '',
  // Set for the Home page routes, whose widgets pull in custom properties.
  waitsForCustomProperties = false
) => {
  await redirectToHomePage(page);

  const personaResponse = waitForResponseWithStatus(
    page,
    (response) =>
      response.url().includes(`/api/v1/personas/name/${personaName}`) &&
      response.request().method() === 'GET',
    200
  );
  // Armed before the navigation that triggers it, so it cannot be missed.
  const customProperties = waitsForCustomProperties
    ? waitForCustomProperties(page)
    : undefined;
  await page.goto(`/my-data#personas/${personaName}${subPath}`);
  await personaResponse;
  await customProperties;
  // Home page and entity customize links open full page, without the modal
  // (mirrors isFullscreenPersonaCategory). Wait for that one surface: the
  // modal page stays visible for a moment after the fullscreen view mounts,
  // so an `or` of the two can match both.
  const category = subPath.replace(/^\/customize\//, '');
  const opensFullscreen =
    subPath.startsWith('/customize/') &&
    (['homepage', 'LandingPage'].includes(category) || category.includes('/'));
  await expect(
    page.getByTestId(
      opensFullscreen ? 'persona-fullscreen-view' : 'ai-profile-page'
    )
  ).toBeVisible();
  await waitForAllLoadersToDisappear(page);
};

const expectFullscreenView = async (page: Page, contentTestId: string) => {
  await expect(page.getByTestId('persona-fullscreen-view')).toBeVisible();
  await expect(page.getByTestId(contentTestId)).toBeVisible();
  // The modal and the app shell step aside instead of being stacked over.
  await expect(page.getByTestId('ai-profile-page')).not.toBeVisible();
  await expect(page.getByTestId('app-shell')).not.toBeVisible();
};

/**
 * A fresh persona has no saved layout, so the customize page seeds the default
 * one and (as on the legacy route) treats it as unsaved: leaving asks first.
 */
const discardUnsavedDefaultLayout = async (page: Page) => {
  await expect(page.getByTestId('unsaved-changes-modal')).toBeVisible();
  await page.getByTestId('unsaved-changes-modal-discard').click();
};

test.describe(
  'Persona settings in the personal-space modal',
  { tag: [DOMAIN_TAGS.PLATFORM] },
  () => {
    let persona: PersonaClass;

    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      const id = uuid();
      // A plain name: it travels in the URL hash, where `%` would be decoded.
      persona = new PersonaClass({
        name: `pw-persona-${id}`,
        displayName: `PW Persona ${id}`,
        description: 'playwright persona settings',
        users: [],
      });
      await persona.create(apiContext);
      await afterAction();
    });

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await persona.delete(apiContext);
      await afterAction();
    });

    test.beforeEach(async ({ page }) => {
      await enableAiAppMode(page);
    });

    test(
      'copy link puts a deep link to the persona on the clipboard',
      migratedTo.browser(
        'src/test/browser/customize-page/PersonaSettingsModal.browser.test.tsx'
      ),
      async ({ page }) => {
        const personaName = persona.data.name;
        await page
          .context()
          .grantPermissions(['clipboard-read', 'clipboard-write']);

        await openPersonaSettings(page, personaName);
        await expect(
          page.getByTestId('persona-detail-container')
        ).toBeVisible();

        await page.getByTestId('copy-persona-link').click();

        await expect
          .poll(() => page.evaluate(() => navigator.clipboard.readText()))
          .toContain(`#personas/${personaName}`);
      }
    );

    test(
      'browser Back returns to the previous persona view',
      migratedTo.browser(
        'src/test/browser/customize-page/PersonaSettingsModal.browser.test.tsx'
      ),
      async ({ page }) => {
        const personaName = persona.data.name;
        const detailUrl = new RegExp(`#personas/${personaName}$`);

        await openPersonaSettings(page, personaName);
        await expect(
          page.getByTestId('persona-detail-container')
        ).toBeVisible();

        await test.step('from the personas list back to the persona', async () => {
          await page
            .getByTestId('profile-content-header')
            .getByRole('link', { name: 'Personas', exact: true })
            .click();
          await expect(page.getByTestId('personas-landing')).toBeVisible();

          await page.goBack();

          await expect(
            page.getByTestId('persona-detail-container')
          ).toBeVisible();
          await expect(page).toHaveURL(detailUrl);
        });

        await test.step('from an entity full page back into the modal', async () => {
          await page.getByTestId('customize-card-data-assets').click();
          await expect(
            page.getByTestId('persona-sub-category-grid')
          ).toBeVisible();
          await page.getByTestId('sub-category-card-Table').click();
          await expectFullscreenView(page, 'entity-customize-overlay');
          // The unsaved-changes guard arms once the default layout loads.
          await expect(page.getByTestId('save-button')).toBeEnabled();

          await page.goBack();
          await discardUnsavedDefaultLayout(page);

          await expect(
            page.getByTestId('persona-sub-category-grid')
          ).toBeVisible();
          await expect(page.getByTestId('ai-profile-page')).toBeVisible();
          await expect(
            page.getByTestId('persona-fullscreen-view')
          ).not.toBeVisible();

          await page.goBack();

          await expect(
            page.getByTestId('persona-customize-grid')
          ).toBeVisible();
          await expect(page).toHaveURL(detailUrl);
        });
      }
    );

    test(
      'closing settings opened from the user menu leaves no settings entry for Back',
      migratedTo.browser(
        'src/test/browser/customize-page/PersonaSettingsModal.browser.test.tsx'
      ),
      async ({ page }) => {
        await redirectToHomePage(page);
        await page.goto('/explore');
        await page.getByTestId('ask-ai-user-menu-trigger').click();
        await page.getByTestId('ask-user-menu-settings').click();
        await page.getByTestId('profile-nav-personas').click();
        await page.getByTestId('persona-tab-custom').click();
        await expect(page.getByTestId('personas-landing')).toBeVisible();
        await page.getByTestId('add-persona-button').click();
        await expect(page.getByTestId('add-persona-container')).toBeVisible();

        await page
          .getByRole('dialog')
          .filter({ has: page.getByTestId('ai-profile-page') })
          .getByRole('button', { name: 'Close', exact: true })
          .click();

        await expect(page.getByTestId('app-shell')).toBeVisible();
        await expect(page.getByTestId('ai-profile-page')).not.toBeVisible();
        await expect(page).toHaveURL(
          (url) => url.pathname === '/explore' && url.hash === ''
        );

        await page.goBack();

        await expect(page).toHaveURL(
          (url) => url.pathname !== '/explore' && url.hash === ''
        );
        await expect(page.getByTestId('app-shell')).toBeVisible();
        await expect(page.getByTestId('ai-profile-page')).not.toBeVisible();
      }
    );

    test(
      'Governance keeps the persona detail tabs and opens an entity full page',
      migratedTo.browser(
        'src/test/browser/customize-page/PersonaSettingsModal.browser.test.tsx'
      ),
      async ({ page }) => {
        await openPersonaSettings(
          page,
          persona.data.name,
          '/customize/governance'
        );

        await test.step('sub-grid keeps Customize UI / Users tabs', async () => {
          await expect(
            page.getByTestId('persona-detail-container')
          ).toBeVisible();
          await expect(
            page.getByRole('tab', { name: 'Customize UI' })
          ).toBeVisible();
          await expect(page.getByRole('tab', { name: /Users/ })).toBeVisible();
          await expect(
            page.getByTestId('persona-sub-category-grid')
          ).toBeVisible();
        });

        await test.step('an entity tile replaces the modal with a full page', async () => {
          await page.getByTestId('sub-category-card-Domain').click();

          await expectFullscreenView(page, 'entity-customize-overlay');
          await expect(
            page.getByTestId('customize-page-breadcrumbs')
          ).toContainText(persona.data.displayName);
        });

        await test.step('minimize returns to the Governance sub-grid in the modal', async () => {
          await page.getByTestId('customize-minimize-button').click();
          await discardUnsavedDefaultLayout(page);

          await expect(
            page.getByTestId('persona-sub-category-grid')
          ).toBeVisible();
          await expect(
            page.getByTestId('persona-fullscreen-view')
          ).not.toBeVisible();
        });
      }
    );

    test(
      'Data Assets entity page opens dialogs on top and discards back into the modal',
      migratedTo.browser(
        'src/test/browser/customize-page/PersonaSettingsModal.browser.test.tsx'
      ),
      async ({ page }) => {
        test.slow();

        await openPersonaSettings(
          page,
          persona.data.name,
          '/customize/data-assets'
        );
        await page.getByTestId('sub-category-card-Table').click();
        await expectFullscreenView(page, 'entity-customize-overlay');
        await expect(page.getByTestId('customize-tab-card')).toBeVisible();

        await test.step('Add Tab dialog is on top and usable', async () => {
          await page
            .getByTestId('customize-tab-card')
            .getByRole('button', { name: 'Add Tab' })
            .click();

          const addTabDialog = page.getByRole('dialog', { name: 'Add Tab' });

          await expect(addTabDialog).toBeVisible();

          await addTabDialog
            .getByTestId('add-tab-input')
            .fill(`pw-tab-${uuid()}`);
          await addTabDialog
            .getByRole('button', { name: 'Add', exact: true })
            .click();

          await expect(addTabDialog).not.toBeVisible();
          await expect(page.getByTestId('save-button')).toBeEnabled();
        });

        await test.step('discarding unsaved changes returns to the modal, not the legacy page', async () => {
          await page.getByTestId('cancel-button').click();

          const unsavedDialog = page.getByTestId('unsaved-changes-modal');

          await expect(unsavedDialog).toBeVisible();

          await page.getByTestId('unsaved-changes-modal-discard').click();

          await expect(
            page.getByTestId('persona-sub-category-grid')
          ).toBeVisible();
          await expect(page.getByTestId('ai-profile-page')).toBeVisible();
          await expect(page).toHaveURL(
            new RegExp(`#personas/${persona.data.name}/customize/data-assets$`)
          );
          await expect(page).not.toHaveURL(/\/settings\/persona/);
        });

        await test.step('another entity opened in the same session shows its default widgets', async () => {
          // Regression: the shared customize store still held Table, so the
          // next entity mounted with an empty layout until a page refresh.
          await page.getByTestId('sub-category-card-APIEndpoint').click();
          await expectFullscreenView(page, 'entity-customize-overlay');

          await expect(
            page
              .getByTestId('entity-customize-overlay')
              .getByTestId('remove-widget-button')
          ).not.toHaveCount(0);
        });
      }
    );

    test(
      'Home page opens full page and Add Widget stays a modal',
      migratedTo.browser(
        'src/test/browser/customize-page/PersonaSettingsModal.browser.test.tsx'
      ),
      async ({ page }) => {
        // The Home page customize route renders every landing-page widget, so
        // it pulls ~42s of API work (17s of it `metadata/types/customProperties`,
        // fetched again after each reload) and does not fit the 60s default.
        test.slow();
        await openPersonaSettings(page, persona.data.name);
        await page.getByTestId('customize-card-LandingPage').click();

        await expectFullscreenView(page, 'landing-page-editor-overlay');

        await test.step('Add Widget opens the Customize Home dialog', async () => {
          await page
            .getByTestId('customize-landing-page-header')
            .getByTestId('add-widget-button')
            .click();

          const customizeHomeDialog = page.getByRole('dialog', {
            name: 'Customize Home',
          });

          await expect(customizeHomeDialog).toBeVisible();

          await customizeHomeDialog.getByTestId('cancel-btn').click();

          await expect(customizeHomeDialog).not.toBeVisible();
          await expect(
            page.getByTestId('landing-page-editor-overlay')
          ).toBeVisible();
        });

        await test.step('closing returns to the persona detail in the modal', async () => {
          await page.getByTestId('cancel-button').click();
          await discardUnsavedDefaultLayout(page);

          await expect(
            page.getByTestId('persona-detail-container')
          ).toBeVisible();
          await expect(
            page.getByTestId('persona-fullscreen-view')
          ).not.toBeVisible();
        });
      }
    );

    test(
      'Data Marketplace is customized inside the modal',
      migratedTo.browser(
        'src/test/browser/customize-page/PersonaSettingsModal.browser.test.tsx'
      ),
      async ({ page }) => {
        await openPersonaSettings(page, persona.data.name);
        await page.getByTestId('customize-card-DataMarketplace').click();

        const profilePage = page.getByTestId('ai-profile-page');

        await expect(
          profilePage.getByTestId('marketplace-editor')
        ).toBeVisible();
        await expect(
          profilePage.getByTestId('marketplace-overview-header')
        ).toBeVisible();
        // The preview header is read-only: search is disabled, Add New is hidden.
        await expect(
          profilePage
            .getByTestId('marketplace-overview-header')
            .getByRole('textbox')
        ).toBeDisabled();
        await expect(profilePage.getByTestId('customize-save')).toBeDisabled();
        await expect(
          page.getByTestId('persona-fullscreen-view')
        ).not.toBeVisible();
      }
    );
  }
);

const isPersonaPatch = (personaId: string) => (response: Response) =>
  response.url().includes(`/api/v1/personas/${personaId}`) &&
  response.request().method() === 'PATCH';

// The first save of a persona's layout creates its document, later ones patch it.
const isLayoutSave = (response: Response) =>
  response.url().includes('/api/v1/docStore') &&
  ['POST', 'PATCH'].includes(response.request().method());

const buildPersona = (prefix: string) => {
  const id = uuid();

  return new PersonaClass({
    name: `pw-${prefix}-${id}`,
    displayName: `PW ${prefix} ${id}`,
    description: 'playwright persona settings',
    users: [],
  });
};

/**
 * Save from the current customize view and prove the layout request went out
 * for this page, then reload and let the caller assert the persisted state.
 */
const saveLayoutAndReload = async (
  page: Page,
  saveButtonTestId: string,
  expectedPayloadFragment: string,
  // Set for the Home page routes, whose widgets pull in custom properties.
  waitsForCustomProperties = false
) => {
  const saveResponse = waitForResponseWithStatus(
    page,
    isLayoutSave,
    [200, 201]
  );
  await page.getByTestId(saveButtonTestId).click();
  const response = await saveResponse;

  expect(response.request().postData() ?? '').toContain(
    expectedPayloadFragment
  );

  // Callers assert the persisted state on page-specific elements; the entity
  // previews keep a placeholder loader, so a global loader wait never settles.
  //
  // The reload must not resolve before the customize store has refetched the
  // saved layout. `disableSave` is `compare(getPage(type), currentPage)`, and
  // until that GET lands `getPage` returns the empty fallback, so the patch is
  // non-empty and Save renders *enabled* — a caller asserting it is disabled
  // samples that pre-hydration frame and fails with "Received: enabled".
  //
  // Scoped to this persona's own document, taken from the save response, so a
  // docStore GET for anything else cannot satisfy the wait. No `.catch()`
  // either: if the refetch never happens that is the failure, and it should
  // surface here rather than as an "enabled" Save button several lines later.
  const { fullyQualifiedName: documentFqn } = (await response.json()) as {
    fullyQualifiedName?: string;
  };

  // Without an FQN the predicate would silently widen to any docStore GET,
  // which is the bug this scoping exists to prevent.
  expect(documentFqn, 'layout save response carried no FQN').toBeTruthy();

  const layoutPath = `/api/v1/docStore/name/${documentFqn}`;
  const layoutLoaded = waitForResponseWithStatus(
    page,
    (res) => res.url().includes(layoutPath) && res.request().method() === 'GET',
    200
  );
  // The reload re-renders the page, so the Home page's slow custom-properties
  // fetch happens again; without waiting for it the callers assert against a
  // page that is still on its boot spinner. Only the Home page routes request
  // it, so this is opt-in: awaiting it unconditionally would stall every other
  // caller until the wait timed out.
  const customProperties = waitsForCustomProperties
    ? waitForCustomProperties(page)
    : undefined;
  await page.reload();
  await layoutLoaded;
  await customProperties;
};

test.describe(
  'Persona settings — persona management actions',
  { tag: [DOMAIN_TAGS.PLATFORM] },
  () => {
    let persona: PersonaClass;
    let personaToDelete: PersonaClass;
    let user: UserClass;
    // Personas created through the UI by this worker, deleted in afterAll.
    const createdPersonaNames: string[] = [];

    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      persona = buildPersona('manage');
      personaToDelete = buildPersona('delete');
      user = new UserClass();
      await settleAll([
        persona.create(apiContext),
        personaToDelete.create(apiContext),
        user.create(apiContext),
      ]);
      // The users picker and the users table both read the search index.
      await waitForSearchIndexed(
        apiContext,
        user.responseData.fullyQualifiedName,
        'user_search_index'
      );
      await afterAction();
    });

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await settleAll([
        persona.delete(apiContext),
        personaToDelete.delete(apiContext),
        user.delete(apiContext),
        ...createdPersonaNames.map((name) =>
          deleteFixtureEntity(
            apiContext,
            `/api/v1/personas/name/${name}?hardDelete=true`
          )
        ),
      ]);
      await afterAction();
    });

    test.beforeEach(async ({ page }) => {
      await enableAiAppMode(page);
    });

    test('creates a persona from the add form', async ({ page }) => {
      const createdPersonaName = `pw-created-${uuid()}`;
      const displayName = `PW Created ${createdPersonaName}`;
      createdPersonaNames.push(createdPersonaName);

      await page.goto('/#personas');
      await page.getByTestId('persona-tab-custom').click();
      await expect(page.getByTestId('personas-landing')).toBeVisible();
      await page.getByTestId('add-persona-button').click();

      await expect(page.getByTestId('add-persona-container')).toBeVisible();

      await page
        .getByTestId('persona-name-input')
        .getByRole('textbox')
        .fill(createdPersonaName);
      await page
        .getByTestId('persona-display-name-input')
        .getByRole('textbox')
        .fill(displayName);

      const createResponse = waitForResponseWithStatus(
        page,
        (response) =>
          response.url().endsWith('/api/v1/personas') &&
          response.request().method() === 'POST',
        201
      );
      await page.getByTestId('submit-btn').click();
      const response = await createResponse;

      expect(response.request().postDataJSON()).toEqual(
        expect.objectContaining({ name: createdPersonaName, displayName })
      );
      await expect(page.getByTestId('personas-landing')).toBeVisible();
    });

    test('renames the persona and keeps it after a reload', async ({
      page,
    }) => {
      const newName = `PW Renamed ${uuid()}`;

      await openPersonaSettings(page, persona.data.name);
      await page.getByTestId('rename-persona-btn').click();
      await page
        .getByTestId('persona-rename-input')
        .getByRole('textbox')
        .fill(newName);

      const patchResponse = waitForResponseWithStatus(
        page,
        isPersonaPatch(persona.responseData.id ?? ''),
        200
      );
      await page
        .getByTestId('profile-content-header')
        .getByRole('button', { name: 'Save' })
        .click();
      const response = await patchResponse;

      expect(response.request().postData()).toContain(newName);
      await expect(page.getByTestId('profile-content-header')).toContainText(
        newName
      );

      await page.reload();

      await expect(page.getByTestId('profile-content-header')).toContainText(
        newName
      );
    });

    test('edits the persona description', async ({ page }) => {
      const description = `PW description ${uuid()}`;

      await openPersonaSettings(page, persona.data.name);
      await page.getByTestId('edit-persona-description-btn').click();
      await fillDescriptionBox(
        page.getByTestId('persona-detail-container'),
        description
      );

      const patchResponse = waitForResponseWithStatus(
        page,
        isPersonaPatch(persona.responseData.id ?? ''),
        200
      );
      await page
        .getByTestId('persona-detail-container')
        .getByRole('button', { name: 'Save' })
        .click();
      const response = await patchResponse;

      expect(response.request().postData()).toContain(description);
      await expect(page.getByTestId('persona-detail-container')).toContainText(
        description
      );
    });

    test('sets and removes the default persona', async ({ page }) => {
      await openPersonaSettings(page, persona.data.name);
      const defaultButton = page.getByTestId('set-default-persona-btn');

      await expect(defaultButton).toHaveText('Set as Default');

      try {
        const setResponse = waitForResponseWithStatus(
          page,
          isPersonaPatch(persona.responseData.id ?? ''),
          200
        );
        await defaultButton.click();

        expect((await setResponse).request().postData()).toContain('default');
        await expect(defaultButton).toHaveText('Remove Default');
      } finally {
        // The default persona is server-wide; always hand it back.
        const removeResponse = waitForResponseWithStatus(
          page,
          isPersonaPatch(persona.responseData.id ?? ''),
          200
        );
        await defaultButton.click();
        await removeResponse;
      }

      await expect(defaultButton).toHaveText('Set as Default');
    });

    test('adds a user to the persona and removes it again', async ({
      page,
    }) => {
      const userName =
        user.responseData.displayName ?? user.responseData.name ?? '';

      await openPersonaSettings(page, persona.data.name, '?tab=users');
      await expect(page.getByTestId('persona-users-tab')).toBeVisible();

      await test.step('add through the user picker popover', async () => {
        await page.getByTestId('add-persona-user').click();

        const userSearch = waitForResponseWithStatus(
          page,
          (response) => {
            const params = new URL(response.url()).searchParams;

            return (
              response.url().includes('/api/v1/search/query') &&
              params.get('index') === 'user' &&
              (params.get('q') ?? '').includes(userName)
            );
          },
          200
        );
        await page.getByTestId('owner-select-users-search-bar').fill(userName);
        await userSearch;

        await page
          .getByTestId('owner-option')
          .filter({ hasText: userName })
          .click();

        const addResponse = waitForResponseWithStatus(
          page,
          isPersonaPatch(persona.responseData.id ?? ''),
          200
        );
        await page
          .getByTestId('owner-select-users-panel')
          .getByTestId('selectable-list-update-btn')
          .click();
        const response = await addResponse;

        expect(response.request().postData()).toContain(
          user.responseData.id ?? ''
        );
        await expect(page.getByTestId('persona-users-table')).toContainText(
          userName
        );
      });

      await test.step('cancelling the remove confirmation keeps the user', async () => {
        await page.getByTestId(`remove-user-${userName}`).click();
        await expect(
          page.getByTestId('remove-persona-user-popover')
        ).toBeVisible();

        await page.getByTestId('remove-persona-user-popover-cancel').click();

        await expect(
          page.getByTestId('remove-persona-user-popover')
        ).not.toBeVisible();
        await expect(page.getByTestId('persona-users-table')).toContainText(
          userName
        );
      });

      await test.step('confirming the remove removes the user', async () => {
        await page.getByTestId(`remove-user-${userName}`).click();
        await expect(
          page.getByTestId('remove-persona-user-popover')
        ).toBeVisible();

        const removeResponse = waitForResponseWithStatus(
          page,
          isPersonaPatch(persona.responseData.id ?? ''),
          200
        );
        await page.getByTestId('remove-persona-user-popover-confirm').click();
        await removeResponse;

        await expect(page.getByTestId('persona-users-table')).not.toContainText(
          userName
        );
      });
    });

    test('deletes a persona and returns to the personas list', async ({
      page,
    }) => {
      await openPersonaSettings(page, personaToDelete.data.name);
      await page.getByTestId('delete-persona-btn').click();

      await expect(page.getByTestId('delete-persona-popover')).toBeVisible();

      const deleteResponse = waitForResponseWithStatus(
        page,
        (response) =>
          response
            .url()
            .includes(`/api/v1/personas/${personaToDelete.responseData.id}`) &&
          response.request().method() === 'DELETE',
        200
      );
      await page.getByTestId('delete-persona-popover-confirm').click();
      await deleteResponse;

      await expect(page.getByTestId('personas-landing')).toBeVisible();
    });
  }
);

test.describe(
  'Persona settings — customize saves',
  { tag: [DOMAIN_TAGS.PLATFORM] },
  () => {
    // One persona per editor: every save writes the same persona document, so
    // sharing one across parallel workers would race on its version.
    const personas: Record<string, PersonaClass> = {};
    const EDITORS = [
      'appLayout',
      'navigation',
      'marketplace',
      'home',
      'homeTheme',
      'curated',
      'table',
      'domain',
    ];

    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      EDITORS.forEach((key) => {
        personas[key] = buildPersona(`save-${key}`);
      });
      await settleAll(
        Object.values(personas).map((item) => item.create(apiContext))
      );
      await afterAction();
    });

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await settleAll(
        Object.values(personas).map((item) => item.delete(apiContext))
      );
      await afterAction();
    });

    test.beforeEach(async ({ page }) => {
      await enableAiAppMode(page);
    });

    test('App Layout: the default app mode is saved', async ({ page }) => {
      await openPersonaSettings(
        page,
        personas.appLayout.data.name,
        '/customize/app-layout'
      );
      await page.getByTestId('app-mode-option-classic').click();

      await expect(
        page.getByTestId('app-mode-option-classic').getByRole('radio')
      ).toBeChecked();

      await saveLayoutAndReload(page, 'customize-save', 'classic');

      await expect(
        page.getByTestId('app-mode-option-classic').getByRole('radio')
      ).toBeChecked();
    });

    test('Navigation in AI mode: hiding a module is saved', async ({
      page,
    }) => {
      await openPersonaSettings(
        page,
        personas.navigation.data.name,
        '/customize/navigation'
      );
      const exploreSwitch = page
        .getByTestId('ai-sidebar-switch-explore')
        .getByRole('switch');

      await expect(exploreSwitch).toBeChecked();

      await page.getByTestId('ai-sidebar-switch-explore').click();

      await expect(exploreSwitch).not.toBeChecked();

      await saveLayoutAndReload(page, 'customize-save', 'explore');

      await expect(
        page.getByTestId('ai-sidebar-switch-explore').getByRole('switch')
      ).not.toBeChecked();
    });

    test('Data Marketplace: the layout is saved', async ({ page }) => {
      await openPersonaSettings(
        page,
        personas.marketplace.data.name,
        '/customize/DataMarketplace'
      );
      const saveButton = page.getByTestId('customize-save');

      await expect(saveButton).toBeDisabled();

      await page.getByTestId('customize-reset').click();

      await expect(saveButton).toBeEnabled();

      await saveLayoutAndReload(page, 'customize-save', 'DataMarketplace');

      await expect(page.getByTestId('marketplace-editor')).toBeVisible();
      await expect(page.getByTestId('customize-save')).toBeDisabled();
    });

    test('Home page: the layout is saved', async ({ page }) => {
      // The Home page customize route renders every landing-page widget, so
      // it pulls ~42s of API work (17s of it `metadata/types/customProperties`,
      // fetched again after each reload) and does not fit the 60s default.
      test.slow();
      await openPersonaSettings(
        page,
        personas.home.data.name,
        '/customize/LandingPage',
        true
      );

      await expect(
        page.getByTestId('landing-page-editor-overlay')
      ).toBeVisible();
      // A fresh persona has no saved layout, so the seeded default is unsaved.
      await expect(page.getByTestId('save-button')).toBeEnabled();

      await saveLayoutAndReload(page, 'save-button', 'LandingPage', true);

      await expect(
        page.getByTestId('landing-page-editor-overlay')
      ).toBeVisible();
      await expect(page.getByTestId('save-button')).toBeDisabled();
    });

    test('Home page: a header theme colour is saved', async ({ page }) => {
      // Loads the full Home page (every widget's API calls) twice.
      test.slow();
      await openPersonaSettings(
        page,
        personas.homeTheme.data.name,
        '/customize/LandingPage',
        true
      );
      await page
        .getByTestId('customize-landing-page-header')
        .getByTestId('add-widget-button')
        .click();
      const customizeHome = page.getByRole('dialog', {
        name: 'Customize Home',
      });

      await expect(customizeHome).toBeVisible();

      await customizeHome.getByTestId('sidebar-option-header-theme').click();
      await customizeHome.getByRole('button', { name: 'Green' }).click();

      // The colour is persona-level and is saved as soon as it is applied.
      const colourSave = waitForResponseWithStatus(
        page,
        isLayoutSave,
        [200, 201]
      );
      await customizeHome.getByTestId('apply-btn').click();
      const response = await colourSave;

      expect(response.request().postData()).toContain('#099250');
      await expect(customizeHome).not.toBeVisible();

      await page.reload();
      await page
        .getByTestId('customize-landing-page-header')
        .getByTestId('add-widget-button')
        .click();
      await customizeHome.getByTestId('sidebar-option-header-theme').click();

      await expect(
        customizeHome.getByRole('button', { name: 'Green' })
      ).toHaveAttribute('aria-pressed', 'true');
    });

    test('Home page: a configured Curated Assets widget is saved', async ({
      page,
    }) => {
      // The Home page customize route renders every landing-page widget, so
      // it pulls ~42s of API work (17s of it `metadata/types/customProperties`,
      // fetched again after each reload) and does not fit the 60s default.
      test.slow();
      const widgetTitle = `PW Curated ${uuid()}`;

      await openPersonaSettings(
        page,
        personas.curated.data.name,
        '/customize/LandingPage',
        true
      );

      // The shared helper drops the default layout's unconfigured Curated
      // Assets card first: both copies would carry the same test id.
      const widget = await test.step('add the Curated Assets placeholder', () =>
        addCuratedAssetsWidget(page));

      await test.step('configure it in the Create Widget modal', async () => {
        await widget
          .getByRole('button', { name: 'Create', exact: true })
          .click();

        await expect(
          page.getByTestId('curated-assets-modal-container')
        ).toBeVisible();

        await page.getByTestId('title-input').fill(widgetTitle);
        // Picking an asset type fires a debounced count of the matching
        // assets, and its banner then renders inside the dialog. If that
        // lands while a rule dropdown is open, the shift moves the options
        // under the pointer and the click picks a neighbour. Let the count
        // settle before building the rule.
        const assetCount = page.waitForRequest(
          (req) =>
            req.url().includes('/api/v1/search/query') &&
            req.url().includes('index=all') &&
            decodeURIComponent(req.url()).includes(
              '"term":{"entityType":"table"}'
            )
        );
        await selectAssetTypes(page, ['Table']);
        await (await assetCount).response();
        await expect(
          page.getByTestId('view-assets-banner-count')
        ).toBeVisible();

        // Save needs a valid query: add one Display Name rule.
        const rule = page.getByTestId('query-builder-rule-0');
        await selectOption(
          page,
          rule.getByTestId('advanced-search-field-select'),
          'Display Name',
          true
        );
        const operatorSelect = rule.getByTestId(
          'advanced-search-operator-select'
        );
        await selectOption(page, operatorSelect, 'Contains');
        await expect(
          operatorSelect.locator('input[role="combobox"]')
        ).toHaveValue('Contains');

        const valueInput = rule
          .getByTestId('advanced-search-value')
          .locator('input');
        await valueInput.fill('pw');
        await expect(valueInput).toHaveValue('pw');
        await expect(page.getByTestId('saveButton')).toBeEnabled();
      });

      await test.step('saving the widget persists the layout', async () => {
        // The widget's Save writes the page layout straight away.
        await saveLayoutAndReload(page, 'saveButton', widgetTitle);

        await expect(
          await waitForLandingPageWidget(page, 'KnowledgePanel.CuratedAssets')
        ).toContainText(widgetTitle);
        await expect(page.getByTestId('save-button')).toBeDisabled();
      });
    });

    test('Data Assets → Table: a new tab is saved', async ({ page }) => {
      const tabName = `pw-tab-${uuid()}`;

      await openPersonaSettings(
        page,
        personas.table.data.name,
        '/customize/data-assets/Table'
      );
      await expect(page.getByTestId('customize-tab-card')).toBeVisible();

      await page
        .getByTestId('customize-tab-card')
        .getByRole('button', { name: 'Add Tab' })
        .click();
      const addTabDialog = page.getByRole('dialog', { name: 'Add Tab' });
      await addTabDialog.getByTestId('add-tab-input').fill(tabName);
      await addTabDialog
        .getByRole('button', { name: 'Add', exact: true })
        .click();

      await expect(addTabDialog).not.toBeVisible();

      await saveLayoutAndReload(page, 'save-button', tabName);

      await expect(page.getByTestId('customize-tab-card')).toContainText(
        tabName
      );
      await expect(page.getByTestId('save-button')).toBeDisabled();
    });

    test('Governance → Domain: the layout is saved', async ({ page }) => {
      await openPersonaSettings(
        page,
        personas.domain.data.name,
        '/customize/governance/Domain'
      );
      await expect(page.getByTestId('customize-tab-card')).toBeVisible();
      // A fresh persona has no saved layout, so the seeded default is unsaved.
      await expect(page.getByTestId('save-button')).toBeEnabled();

      await saveLayoutAndReload(page, 'save-button', 'Domain');

      await expect(page.getByTestId('customize-tab-card')).toBeVisible();
      await expect(page.getByTestId('save-button')).toBeDisabled();
    });
  }
);

const unsavedPopover = (page: Page) =>
  page.getByTestId('unsaved-changes-popover');

/**
 * Open a persona's in-modal Navigation editor and hide Explore, so the editor
 * holds an unsaved edit and every way out has to ask first.
 */
const openDirtyNavigationEditor = async (page: Page, personaName: string) => {
  await openPersonaSettings(page, personaName, '/customize/navigation');
  const exploreToggle = page.getByTestId('ai-sidebar-switch-explore');

  await expect(exploreToggle.getByRole('switch')).toBeChecked();

  // react-aria keeps the input under its label; the label takes the press.
  await exploreToggle.click();

  await expect(exploreToggle.getByRole('switch')).not.toBeChecked();
  await expect(page.getByTestId('customize-save')).toBeEnabled();
};

const expectEditorKeepsEdits = async (page: Page) => {
  await expect(page.getByTestId('persona-customize-view')).toBeVisible();
  await expect(
    page.getByTestId('ai-sidebar-switch-explore').getByRole('switch')
  ).not.toBeChecked();
  await expect(page.getByTestId('customize-save')).toBeEnabled();
  await expect(unsavedPopover(page)).not.toBeVisible();
};

test.describe(
  'Persona settings — leaving an in-modal editor with unsaved changes',
  { tag: [DOMAIN_TAGS.PLATFORM] },
  () => {
    let persona: PersonaClass;

    test.beforeAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      persona = buildPersona('exit');
      await persona.create(apiContext);
      await afterAction();
    });

    test.afterAll(async ({ browser }) => {
      const { apiContext, afterAction } = await performAdminLogin(browser);
      await persona.delete(apiContext);
      await afterAction();
    });

    test.beforeEach(async ({ page }) => {
      await enableAiAppMode(page);
    });

    test(
      'footer Cancel asks in a popover and Discard returns to the persona detail',
      migratedTo.browser(
        'src/test/browser/customize-page/PersonaSettingsModal.browser.test.tsx'
      ),
      async ({ page }) => {
        await openDirtyNavigationEditor(page, persona.data.name);

        await page.getByTestId('customize-cancel').click();

        await expect(unsavedPopover(page)).toBeVisible();
        await expect(
          page.getByTestId('unsaved-changes-popover-confirm')
        ).toHaveText('Discard & go');
        await expect(
          page.getByTestId('unsaved-changes-modal')
        ).not.toBeVisible();

        await page.getByTestId('unsaved-changes-popover-confirm').click();

        await expect(
          page.getByTestId('persona-detail-container')
        ).toBeVisible();
        await expect(page.getByTestId('ai-profile-page')).toBeVisible();
        await expect(unsavedPopover(page)).not.toBeVisible();
        await expect(page).not.toHaveURL(/\/customize\/navigation/);
      }
    );

    test(
      'breadcrumb and side nav ask first and Escape keeps the edits',
      migratedTo.browser(
        'src/test/browser/customize-page/PersonaSettingsModal.browser.test.tsx'
      ),
      async ({ page }) => {
        await openDirtyNavigationEditor(page, persona.data.name);

        await test.step('breadcrumb', async () => {
          await page
            .getByTestId('profile-content-header')
            .getByRole('link', { name: 'Personas', exact: true })
            .click();

          await expect(unsavedPopover(page)).toBeVisible();

          await page
            .getByTestId('unsaved-changes-popover-confirm')
            .press('Escape');

          await expectEditorKeepsEdits(page);
        });

        await test.step('settings side nav', async () => {
          await page.getByTestId('profile-nav-profile').click();

          await expect(unsavedPopover(page)).toBeVisible();

          await page
            .getByTestId('unsaved-changes-popover-confirm')
            .press('Escape');

          await expectEditorKeepsEdits(page);
        });
      }
    );

    test(
      'modal close asks first and Discard closes the settings modal',
      migratedTo.browser(
        'src/test/browser/customize-page/PersonaSettingsModal.browser.test.tsx'
      ),
      async ({ page }) => {
        await openDirtyNavigationEditor(page, persona.data.name);

        await page
          .getByRole('dialog')
          .filter({ has: page.getByTestId('ai-profile-page') })
          .getByRole('button', { name: 'Close', exact: true })
          .click();

        await expect(unsavedPopover(page)).toBeVisible();
        await expect(
          page.getByTestId('unsaved-changes-modal')
        ).not.toBeVisible();

        await page.getByTestId('unsaved-changes-popover-confirm').click();

        await expect(page.getByTestId('app-shell')).toBeVisible();
        await expect(page.getByTestId('ai-profile-page')).not.toBeVisible();
        await expect(unsavedPopover(page)).not.toBeVisible();
      }
    );

    test(
      'Home page minimize returns to the persona detail in the modal',
      migratedTo.browser(
        'src/test/browser/customize-page/PersonaSettingsModal.browser.test.tsx'
      ),
      async ({ page }) => {
        // The Home page customize route renders every landing-page widget.
        test.slow();
        await openPersonaSettings(page, persona.data.name);
        await page.getByTestId('customize-card-LandingPage').click();

        await expectFullscreenView(page, 'landing-page-editor-overlay');

        await page.getByTestId('customize-minimize-button').click();
        await discardUnsavedDefaultLayout(page);

        await expect(
          page.getByTestId('persona-detail-container')
        ).toBeVisible();
        await expect(page.getByTestId('ai-profile-page')).toBeVisible();
        await expect(
          page.getByTestId('persona-fullscreen-view')
        ).not.toBeVisible();
      }
    );
  }
);
