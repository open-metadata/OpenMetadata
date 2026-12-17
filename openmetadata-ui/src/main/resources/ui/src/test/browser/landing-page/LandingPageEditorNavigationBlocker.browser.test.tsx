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
 * playwright/e2e/Features/NavigationBlocker.spec.ts: leaving the persona's
 * home page editor through the app sidebar with unsaved changes asks first.
 * Save changes writes the layout and then leaves, Discard leaves without a
 * write, the close button stays with the changes, and a saved layout leaves
 * without asking. The persona's document is kept the way DocStoreResource
 * keeps it.
 */
import { afterEach, describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import AuthenticatedAppRouter from '../../../components/AppRouter/AuthenticatedAppRouter';
import AppSidebar from '../../../components/AppSidebar/AppSidebar.component';
import { PageType } from '../../../generated/system/ui/page';
import { WidgetConfig } from '../../../interface/customization.interface';
import { getMyDataWidgetBaseKey } from '../../../utils/CustomizeMyDataPageWidgetUtils';
import {
  DocStore,
  PERSONA_USER,
  savedPage,
  saveLayout,
  serveDocStore,
} from '../customize-page/customizePage';
import { currentUrl } from '../renderWithApp';
import { closeToasts } from '../session';
import { suiteTimeout } from '../timeouts';
import {
  openLandingPageEditor,
  removeWidget,
  serveLandingPage,
  serveWidgetCatalog,
  widgetCell,
} from './landingPage';

const EDITOR_URL = '/customize-page/pw_persona/LandingPage';

const serve = () => {
  serveLandingPage(PERSONA_USER);
  serveWidgetCatalog();

  return serveDocStore();
};

/** The editor beside the app's left sidebar, as AppContainer mounts it. */
const openEditor = () =>
  openLandingPageEditor(undefined, {
    router: (
      <>
        <AppSidebar />
        <AuthenticatedAppRouter />
      </>
    ),
  });

const modal = () => page.getByTestId('unsaved-changes-modal');
const saveButton = () => page.getByTestId('save-button');

const goToSettings = () =>
  userEvent.click(
    page.getByTestId('left-sidebar').getByTestId('app-bar-item-settings')
  );

/** Widget keys of the persona's saved home page, without picker suffixes. */
const savedKeys = (store: DocStore) =>
  ((savedPage(store, PageType.LandingPage)?.layout ?? []) as WidgetConfig[])
    .map((widget) => getMyDataWidgetBaseKey(widget.i))
    .sort();

const expectNoWrites = (store: DocStore) => {
  expect(store.creates).toHaveLength(0);
  expect(store.patches).toHaveLength(0);
};

describe(
  'Landing page editor navigation blocker',
  suiteTimeout(150_000),
  () => {
    afterEach(closeToasts);

    test('leaving with unsaved changes asks to save or discard', async () => {
      const store = serve();
      await openEditor();
      await removeWidget('KnowledgePanel.ActivityFeed');

      await expect.element(saveButton()).toBeEnabled();

      await goToSettings();

      await expect.element(modal()).toBeVisible();
      await expect
        .element(page.getByTestId('unsaved-changes-modal-title'))
        .toHaveTextContent('Unsaved changes');
      await expect
        .element(modal().getByText('Do you want to save or discard changes?'))
        .toBeVisible();
      await expect
        .element(modal().getByRole('button', { name: 'Save changes' }))
        .toBeVisible();
      await expect
        .element(page.getByTestId('unsaved-changes-modal-discard'))
        .toBeVisible();
      expect(currentUrl()).toBe(EDITOR_URL);

      expectNoWrites(store);
    });

    test('Save changes saves the layout, then leaves', async () => {
      const store = serve();
      await openEditor();
      await removeWidget('KnowledgePanel.YoursAndFollowed');
      await goToSettings();

      await expect.element(modal()).toBeVisible();

      await userEvent.click(
        modal().getByRole('button', { name: 'Save changes' })
      );

      await expect.poll(() => store.creates).toHaveLength(1);
      expect(savedKeys(store)).not.toContain('KnowledgePanel.YoursAndFollowed');
      await expect.element(modal()).not.toBeInTheDocument();
      await expect.poll(currentUrl).toBe('/settings');

      // Back in the editor, the saved layout is the starting point.
      await cleanup();
      closeToasts();
      await openEditor();

      await expect
        .element(widgetCell('KnowledgePanel.YoursAndFollowed'))
        .not.toBeInTheDocument();
      await expect.element(saveButton()).toBeDisabled();
    });

    test('Discard leaves without saving', async () => {
      const store = serve();
      await openEditor();
      await removeWidget('KnowledgePanel.KPI');
      await goToSettings();

      await expect.element(modal()).toBeVisible();

      await userEvent.click(page.getByTestId('unsaved-changes-modal-discard'));

      await expect.element(modal()).not.toBeInTheDocument();
      await expect.poll(currentUrl).toBe('/settings');

      expectNoWrites(store);
    });

    test('after a save, leaving does not ask', async () => {
      const store = serve();
      await openEditor();
      await removeWidget('KnowledgePanel.PlatformHealth');

      await expect.element(saveButton()).toBeEnabled();

      await saveLayout('created');

      expect(store.creates).toHaveLength(1);

      await goToSettings();

      await expect.poll(currentUrl).toBe('/settings');
      expect(modal().query()).toBeNull();
    });

    test('the close button stays on the editor and keeps the changes', async () => {
      const store = serve();
      await openEditor();
      await removeWidget('KnowledgePanel.DataEstate');
      await goToSettings();

      await expect.element(modal()).toBeVisible();

      await userEvent.click(modal().getByRole('button', { name: 'Close' }));

      await expect.element(modal()).not.toBeInTheDocument();
      expect(currentUrl()).toBe(EDITOR_URL);
      await expect
        .element(widgetCell('KnowledgePanel.DataEstate'))
        .not.toBeInTheDocument();
      await expect.element(saveButton()).toBeEnabled();

      expectNoWrites(store);
    });
  }
);
