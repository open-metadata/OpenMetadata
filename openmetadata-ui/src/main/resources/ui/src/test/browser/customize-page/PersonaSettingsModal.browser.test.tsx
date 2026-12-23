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
 * Persona settings inside the AI-mode personal-space modal (`#personas/...`),
 * from playwright/e2e/Features/AIMode/PersonaSettings.spec.ts: deep links,
 * browser history, the modal ↔ full-page customize transitions, and the
 * unsaved-changes guards on every way out. None of these saves anything, so
 * each also checks that the persona's document was never written. Saving a
 * layout stays in Playwright.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, onTestFinished, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DefaultAppMode } from '../../../generated/api/configuration/appConfiguration';
import { mountApp, serveShellChrome } from '../app-mode/appMode';
import { ADMIN_USER } from '../fixtures/user';
import {
  serveLandingPage,
  serveWidgetCatalog,
} from '../landing-page/landingPage';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { resetSettingsModalAfterEach } from '../settings/settingsModal';
import { scaled, suiteTimeout } from '../timeouts';
import { DocStore, PERSONA, serveDocStore } from './customizePage';

const DETAIL_HASH = `#personas/${PERSONA.name}`;

const byTestId = (id: string) => page.getByTestId(id);
const profilePage = () => byTestId('ai-profile-page');
const fullscreenView = () => byTestId('persona-fullscreen-view');
const unsavedModal = () => byTestId('unsaved-changes-modal');
const unsavedPopover = () => byTestId('unsaved-changes-popover');
const popoverConfirm = () => byTestId('unsaved-changes-popover-confirm');
const personasCrumb = () =>
  byTestId('profile-content-header').getByRole('link', {
    name: 'Personas',
    exact: true,
  });
const settingsModalClose = () =>
  page
    .getByRole('dialog')
    .filter({ has: profilePage() })
    .getByRole('button', { name: 'Close', exact: true });

let docStore: DocStore;

const expectNothingSaved = async () => {
  await networkIdle();

  expect(docStore.creates).toEqual([]);
  expect(docStore.patches).toEqual([]);
};

/** Opens the AI shell at `/my-data` with the persona settings hash. */
const openPersonaSettings = async (subPath = '', landmark?: string) => {
  await mountApp(`/my-data${DETAIL_HASH}${subPath}`, DefaultAppMode.AI);

  await expect
    .element(byTestId(landmark ?? 'persona-detail-container'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
};

const expectFullscreenView = async (contentTestId: string) => {
  await expect
    .element(fullscreenView(), { timeout: scaled(30_000) })
    .toBeVisible();
  await expect
    .element(byTestId(contentTestId), { timeout: scaled(30_000) })
    .toBeVisible();
  // The modal and the app shell step aside instead of being stacked over.
  await expect.element(profilePage()).not.toBeInTheDocument();
  await expect.element(byTestId('app-shell')).not.toBeVisible();
};

/**
 * A fresh persona has no saved layout, so the customize page seeds the
 * default one and treats it as unsaved: leaving asks first.
 */
const discardUnsavedDefaultLayout = async () => {
  await expect.element(unsavedModal()).toBeVisible();

  await userEvent.click(byTestId('unsaved-changes-modal-discard'));
};

const hash = () => globalThis.location.hash;

beforeEach(() => {
  serveShellChrome();
  serveLandingPage();
  docStore = serveDocStore(PERSONA);
  worker.use(
    http.get('/api/v1/users/loggedInUser', () => HttpResponse.json(ADMIN_USER)),
    http.get('/api/v1/personas', () =>
      HttpResponse.json({ data: [PERSONA], paging: { total: 1 } })
    )
  );
});

resetSettingsModalAfterEach();

describe(
  'Persona settings in the personal-space modal',
  suiteTimeout(300_000),
  () => {
    test('copy link puts a deep link to the persona on the clipboard', async () => {
      const copy = vi
        .spyOn(navigator.clipboard, 'writeText')
        .mockResolvedValue(undefined);
      onTestFinished(() => copy.mockRestore());
      await openPersonaSettings();

      await userEvent.click(byTestId('copy-persona-link'));

      expect(copy).toHaveBeenCalledWith(
        `${globalThis.location.origin}/my-data${DETAIL_HASH}`
      );
    });

    test('browser Back returns to the previous persona view', async () => {
      await openPersonaSettings();

      // From the personas list back to the persona.
      await userEvent.click(personasCrumb());

      await expect.element(byTestId('personas-landing')).toBeVisible();

      history.back();

      await expect.element(byTestId('persona-detail-container')).toBeVisible();
      await expect.poll(hash).toBe(DETAIL_HASH);

      // From an entity full page back into the modal.
      await userEvent.click(byTestId('customize-card-data-assets'));

      await expect.element(byTestId('persona-sub-category-grid')).toBeVisible();

      await userEvent.click(byTestId('sub-category-card-Table'));
      await expectFullscreenView('entity-customize-overlay');

      // The unsaved-changes guard arms once the default layout loads.
      await expect.element(byTestId('save-button')).toBeEnabled();

      history.back();
      await discardUnsavedDefaultLayout();

      await expect.element(byTestId('persona-sub-category-grid')).toBeVisible();
      await expect.element(profilePage()).toBeVisible();
      await expect.element(fullscreenView()).not.toBeInTheDocument();

      history.back();

      await expect.element(byTestId('persona-customize-grid')).toBeVisible();
      await expect.poll(hash).toBe(DETAIL_HASH);

      await expectNothingSaved();
    });

    test('closing settings opened from the user menu leaves no settings entry for Back', async () => {
      await mountApp('/my-data', DefaultAppMode.AI);
      await userEvent.click(byTestId('ask-nav-item-explore'), {
        timeout: scaled(60_000),
      });

      await expect.poll(() => globalThis.location.pathname).toBe('/explore');

      await userEvent.click(byTestId('ask-ai-user-menu-trigger'));
      await userEvent.click(byTestId('ask-user-menu-settings'));
      await userEvent.click(byTestId('profile-nav-personas'));

      await userEvent.click(byTestId('persona-tab-custom'));

      await expect.element(byTestId('personas-landing')).toBeVisible();

      await userEvent.click(byTestId('add-persona-button'));

      await expect.element(byTestId('add-persona-container')).toBeVisible();

      await userEvent.click(settingsModalClose());

      await expect.element(byTestId('app-shell')).toBeVisible();
      await expect.element(profilePage()).not.toBeInTheDocument();
      await expect.poll(() => globalThis.location.pathname).toBe('/explore');
      expect(hash()).toBe('');

      history.back();

      await expect.poll(() => globalThis.location.pathname).toBe('/my-data');
      expect(hash()).toBe('');
      await expect.element(byTestId('app-shell')).toBeVisible();
      await expect.element(profilePage()).not.toBeInTheDocument();
    });

    test('Governance keeps the persona detail tabs and opens an entity full page', async () => {
      await openPersonaSettings('/customize/governance');

      await expect
        .element(page.getByRole('tab', { name: 'Customize UI' }))
        .toBeVisible();
      await expect
        .element(page.getByRole('tab', { name: /Users/ }))
        .toBeVisible();
      await expect.element(byTestId('persona-sub-category-grid')).toBeVisible();

      await userEvent.click(byTestId('sub-category-card-Domain'));
      await expectFullscreenView('entity-customize-overlay');

      await expect
        .element(byTestId('customize-page-breadcrumbs'))
        .toHaveTextContent(PERSONA.displayName ?? '');

      await userEvent.click(byTestId('customize-minimize-button'));
      await discardUnsavedDefaultLayout();

      await expect.element(byTestId('persona-sub-category-grid')).toBeVisible();
      await expect.element(fullscreenView()).not.toBeInTheDocument();

      await expectNothingSaved();
    });

    test('Data Assets entity page opens dialogs on top and discards back into the modal', async () => {
      await openPersonaSettings('/customize/data-assets');
      await userEvent.click(byTestId('sub-category-card-Table'));
      await expectFullscreenView('entity-customize-overlay');

      await expect.element(byTestId('customize-tab-card')).toBeVisible();

      // The Add Tab dialog is on top and usable.
      await userEvent.click(
        byTestId('customize-tab-card').getByRole('button', { name: 'Add Tab' })
      );
      const addTabDialog = page.getByRole('dialog', { name: 'Add Tab' });

      await expect.element(addTabDialog).toBeVisible();

      await userEvent.fill(addTabDialog.getByTestId('add-tab-input'), 'pw-tab');
      await userEvent.click(
        addTabDialog.getByRole('button', { name: 'Add', exact: true })
      );

      await expect.element(addTabDialog).not.toBeInTheDocument();
      await expect.element(byTestId('save-button')).toBeEnabled();

      // Discarding returns to the modal, not the legacy settings page.
      await userEvent.click(byTestId('cancel-button'));
      await discardUnsavedDefaultLayout();

      await expect.element(byTestId('persona-sub-category-grid')).toBeVisible();
      await expect.element(profilePage()).toBeVisible();
      await expect.poll(hash).toBe(`${DETAIL_HASH}/customize/data-assets`);
      expect(globalThis.location.pathname).toBe('/my-data');

      // Regression: the shared customize store still held Table, so the next
      // entity mounted with an empty layout until a page refresh.
      await userEvent.click(byTestId('sub-category-card-APIEndpoint'));
      await expectFullscreenView('entity-customize-overlay');

      await expect
        .element(
          byTestId('entity-customize-overlay')
            .getByTestId('remove-widget-button')
            .first()
        )
        .toBeVisible();

      await expectNothingSaved();
    });

    test('Home page opens full page and Add Widget stays a modal', async () => {
      serveWidgetCatalog();
      await page.viewport(1440, 4000);
      await openPersonaSettings();
      await userEvent.click(byTestId('customize-card-LandingPage'));
      await expectFullscreenView('landing-page-editor-overlay');

      await userEvent.click(
        byTestId('customize-landing-page-header').getByTestId(
          'add-widget-button'
        )
      );
      const customizeHome = page.getByRole('dialog', {
        name: 'Customize Home',
      });

      await expect.element(customizeHome).toBeVisible();

      await userEvent.click(customizeHome.getByTestId('cancel-btn'));

      await expect.element(customizeHome).not.toBeInTheDocument();
      await expect
        .element(byTestId('landing-page-editor-overlay'))
        .toBeVisible();

      // Closing returns to the persona detail in the modal.
      await userEvent.click(byTestId('cancel-button'));
      await discardUnsavedDefaultLayout();

      await expect.element(byTestId('persona-detail-container')).toBeVisible();
      await expect.element(fullscreenView()).not.toBeInTheDocument();

      await expectNothingSaved();
    });

    test('Data Marketplace is customized inside the modal', async () => {
      await openPersonaSettings();
      await userEvent.click(byTestId('customize-card-DataMarketplace'));
      const header = profilePage().getByTestId('marketplace-overview-header');

      await expect
        .element(profilePage().getByTestId('marketplace-editor'))
        .toBeVisible();
      await expect.element(header).toBeVisible();
      // The preview header is read-only: search is disabled.
      await expect.element(header.getByRole('textbox')).toBeDisabled();
      await expect
        .element(profilePage().getByTestId('customize-save'))
        .toBeDisabled();
      await expect.element(fullscreenView()).not.toBeInTheDocument();
    });
  }
);

const exploreSwitch = () =>
  byTestId('ai-sidebar-switch-explore').getByRole('switch');

/**
 * Opens the persona's in-modal Navigation editor and hides Explore, so the
 * editor holds an unsaved edit and every way out has to ask first.
 */
const openDirtyNavigationEditor = async () => {
  await openPersonaSettings('/customize/navigation', 'ai-sidebar-editor');

  await expect.element(exploreSwitch()).toBeChecked();

  // react-aria keeps the input under its label; the label takes the press.
  await userEvent.click(byTestId('ai-sidebar-switch-explore'));

  await expect.element(exploreSwitch()).not.toBeChecked();
  await expect.element(byTestId('customize-save')).toBeEnabled();
};

const expectEditorKeepsEdits = async () => {
  await expect.element(byTestId('persona-customize-view')).toBeVisible();
  await expect.element(exploreSwitch()).not.toBeChecked();
  await expect.element(byTestId('customize-save')).toBeEnabled();
  await expect.element(unsavedPopover()).not.toBeInTheDocument();
};

describe(
  'Persona settings — leaving an in-modal editor with unsaved changes',
  suiteTimeout(300_000),
  () => {
    test('footer Cancel asks in a popover and Discard returns to the persona detail', async () => {
      await openDirtyNavigationEditor();

      await userEvent.click(byTestId('customize-cancel'));

      await expect.element(unsavedPopover()).toBeVisible();
      await expect.element(popoverConfirm()).toHaveTextContent('Discard & go');
      await expect.element(unsavedModal()).not.toBeInTheDocument();

      await userEvent.click(popoverConfirm());

      await expect.element(byTestId('persona-detail-container')).toBeVisible();
      await expect.element(profilePage()).toBeVisible();
      await expect.element(unsavedPopover()).not.toBeInTheDocument();
      expect(hash()).not.toContain('/customize/navigation');

      await expectNothingSaved();
    });

    test('breadcrumb and side nav ask first and Escape keeps the edits', async () => {
      await openDirtyNavigationEditor();

      await userEvent.click(personasCrumb());

      await expect.element(unsavedPopover()).toBeVisible();

      await userEvent.keyboard('{Escape}');

      await expectEditorKeepsEdits();

      await userEvent.click(byTestId('profile-nav-profile'));

      await expect.element(unsavedPopover()).toBeVisible();

      await userEvent.keyboard('{Escape}');

      await expectEditorKeepsEdits();
      await expectNothingSaved();
    });

    test('modal close asks first and Discard closes the settings modal', async () => {
      await openDirtyNavigationEditor();

      await userEvent.click(settingsModalClose());

      await expect.element(unsavedPopover()).toBeVisible();
      await expect.element(unsavedModal()).not.toBeInTheDocument();

      await userEvent.click(popoverConfirm());

      await expect.element(byTestId('app-shell')).toBeVisible();
      await expect.element(profilePage()).not.toBeInTheDocument();
      await expect.element(unsavedPopover()).not.toBeInTheDocument();

      await expectNothingSaved();
    });

    test('Home page minimize returns to the persona detail in the modal', async () => {
      serveWidgetCatalog();
      await page.viewport(1440, 4000);
      await openPersonaSettings();
      await userEvent.click(byTestId('customize-card-LandingPage'));
      await expectFullscreenView('landing-page-editor-overlay');

      await userEvent.click(byTestId('customize-minimize-button'));
      await discardUnsavedDefaultLayout();

      await expect.element(byTestId('persona-detail-container')).toBeVisible();
      await expect.element(profilePage()).toBeVisible();
      await expect.element(fullscreenView()).not.toBeInTheDocument();

      await expectNothingSaved();
    });
  }
);
