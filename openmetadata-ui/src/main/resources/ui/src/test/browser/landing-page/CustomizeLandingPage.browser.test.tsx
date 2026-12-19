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
 * playwright/e2e/Flow/CustomizeLandingPage.spec.ts: the persona's home page
 * editor. Widgets removed, added and reset there land in the persona's
 * document, and a user on the persona gets that layout on the home page. The
 * document is kept in memory the way DocStoreResource keeps it. In AI mode
 * (playwright/e2e/Features/AIMode/HomePageCustomizeExit.spec.ts), closing the
 * editor with unsaved changes asks first and Discard returns home, never to
 * the settings modal.
 */
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DefaultAppMode } from '../../../generated/api/configuration/appConfiguration';
import { PageType } from '../../../generated/system/ui/page';
import { WidgetConfig } from '../../../interface/customization.interface';
import { getMyDataWidgetBaseKey } from '../../../utils/CustomizeMyDataPageWidgetUtils';
import { mountApp, serveShellChrome } from '../app-mode/appMode';
import {
  DocStore,
  PERSONA,
  PERSONA_USER,
  savedPage,
  saveLayout,
  serveDocStore,
  switchToPersonaUser,
} from '../customize-page/customizePage';
import { networkIdle } from '../network';
import { currentUrl } from '../renderWithApp';
import { closeToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';
import {
  addWidget,
  DEFAULT_LAYOUT_WIDGETS,
  openLandingPage,
  openLandingPageEditor,
  openWidgetPicker,
  removeWidget,
  serveLandingPage,
  serveWidgetCatalog,
  widgetCell,
} from './landingPage';

const ACTIVITY = 'KnowledgePanel.ActivityFeed';
const FOLLOWING = 'KnowledgePanel.YoursAndFollowed';
const KPI = 'KnowledgePanel.KPI';

/** Widget keys of the persona's saved home page, without picker suffixes. */
const savedKeys = (store: DocStore) =>
  ((savedPage(store, PageType.LandingPage)?.layout ?? []) as WidgetConfig[])
    .map((widget) => getMyDataWidgetBaseKey(widget.i))
    .sort();

const serve = () => {
  serveLandingPage(PERSONA_USER);
  serveWidgetCatalog();

  return serveDocStore();
};

/** Leaves the editor and opens the home page as a user on the persona. */
const openAsPersonaUser = async () => {
  await switchToPersonaUser();
  await openLandingPage(PERSONA_USER);
};

const expectWidgets = async (present: string[], absent: string[] = []) => {
  for (const key of present) {
    await expect.element(widgetCell(key)).toBeVisible();
  }
  for (const key of absent) {
    await expect.element(widgetCell(key)).not.toBeInTheDocument();
  }
};

const isPicked = (picker: ReturnType<typeof page.getByRole>, key: string) =>
  picker
    .getByTestId(`sidebar-option-${key}`)
    .getByCSS('.selected-widget-icon')
    .query() !== null;

describe('Customize landing page', suiteTimeout(150_000), () => {
  afterEach(closeToasts);

  test('a persona with no saved layout gets every default widget', async () => {
    serve();
    await openAsPersonaUser();

    await expectWidgets(DEFAULT_LAYOUT_WIDGETS);
  });

  test('removed, added and reset widgets reach a user on the persona', async () => {
    const store = serve();
    await openLandingPageEditor();

    // Remove three widgets: the save creates the persona's document.
    await removeWidget(ACTIVITY);
    await removeWidget(FOLLOWING);
    await removeWidget(KPI);
    await saveLayout('created');

    expect(store.creates).toHaveLength(1);
    expect(savedKeys(store)).toEqual(
      DEFAULT_LAYOUT_WIDGETS.filter(
        (key) => ![ACTIVITY, FOLLOWING, KPI].includes(key)
      ).sort()
    );

    await openAsPersonaUser();
    await expectWidgets(
      ['KnowledgePanel.DataEstate'],
      [ACTIVITY, FOLLOWING, KPI]
    );

    // Back in the editor: the picker marks what the layout holds.
    await switchToPersonaUser();
    await openLandingPageEditor();
    await expectWidgets(
      ['KnowledgePanel.DataEstate', 'KnowledgePanel.PlatformHealth'],
      [ACTIVITY, FOLLOWING, KPI]
    );

    let picker = await openWidgetPicker();

    expect(isPicked(picker, 'KnowledgePanel.DataEstate')).toBe(true);
    expect(isPicked(picker, 'KnowledgePanel.PlatformHealth')).toBe(true);
    expect(isPicked(picker, ACTIVITY)).toBe(false);
    expect(isPicked(picker, FOLLOWING)).toBe(false);
    expect(isPicked(picker, KPI)).toBe(false);

    await userEvent.click(picker.getByTestId('cancel-btn'));
    await addWidget(FOLLOWING);

    picker = await openWidgetPicker();

    expect(isPicked(picker, FOLLOWING)).toBe(true);

    await userEvent.click(picker.getByTestId('cancel-btn'));

    await saveLayout('updated');

    expect(store.patches).toHaveLength(1);
    expect(savedKeys(store)).toContain(FOLLOWING);

    await openAsPersonaUser();
    await expectWidgets([FOLLOWING], [ACTIVITY, KPI]);

    // Reset puts the default layout back, in the editor and for the user.
    await switchToPersonaUser();
    await openLandingPageEditor();
    await expectWidgets([FOLLOWING], [ACTIVITY]);
    // The update's toast is still up; the reset's own must be the one seen.
    closeToasts();
    await userEvent.click(page.getByTestId('reset-button'));
    await userEvent.click(page.getByTestId('unsaved-changes-modal-save'));

    // Reset writes the persona's header settings and its home page layout in
    // two patches, each with its own toast.
    await expect
      .element(page.getByText('Page layout updated successfully.').first())
      .toBeVisible();
    await expect
      .poll(() => savedPage(store, PageType.LandingPage))
      .toBeUndefined();

    await expectWidgets(DEFAULT_LAYOUT_WIDGETS);

    await openAsPersonaUser();
    await expectWidgets(DEFAULT_LAYOUT_WIDGETS);
  });

  // The Playwright test hovers a widget without dragging it, then saves; what
  // it checks is that a saved, unchanged layout keeps both widgets.
  test('a saved layout keeps Data Estate and Following on the home page', async () => {
    const store = serve();
    await openLandingPageEditor();
    await expectWidgets(['KnowledgePanel.DataEstate', FOLLOWING]);

    await saveLayout('created');

    expect(savedKeys(store)).toEqual([...DEFAULT_LAYOUT_WIDGETS].sort());

    await openAsPersonaUser();
    await expectWidgets(['KnowledgePanel.DataEstate', FOLLOWING]);
  });

  // Regression: Cancel used to open both the header's own modal and
  // NavigationBlocker's, so Discard had to be clicked twice.
  test('Cancel shows a single confirmation and Discard leaves the editor', async () => {
    const store = serve();
    await openLandingPageEditor();
    await removeWidget('KnowledgePanel.DataEstate');

    await userEvent.click(page.getByTestId('cancel-button'));

    await expect
      .element(page.getByTestId('unsaved-changes-modal-title'))
      .toBeVisible();
    expect(page.getByTestId('unsaved-changes-modal-title').all()).toHaveLength(
      1
    );

    await userEvent.click(page.getByTestId('unsaved-changes-modal-discard'));

    await expect
      .element(page.getByTestId('unsaved-changes-modal-title'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('customize-landing-page-header'))
      .not.toBeInTheDocument();
    expect(currentUrl()).not.toContain('/customize-page/');
    expect(store.creates).toHaveLength(0);
  });

  test('in AI mode, close with unsaved changes asks, and Discard goes home without the settings modal', async () => {
    const store = serve();
    serveShellChrome();
    await page.viewport(1440, 4000);
    mountApp(
      `/customize-page/${PERSONA.fullyQualifiedName}/LandingPage`,
      DefaultAppMode.AI
    );

    await expect
      .element(page.getByTestId('customize-landing-page-header'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();
    await expect.element(widgetCell('KnowledgePanel.DataEstate')).toBeVisible();

    await networkIdle();
    await removeWidget('KnowledgePanel.DataEstate');

    await userEvent.click(page.getByTestId('cancel-button'));

    await expect
      .element(page.getByTestId('unsaved-changes-modal-title'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('unsaved-changes-modal-discard'));

    await expect
      .element(page.getByTestId('home-landing-page'), {
        timeout: scaled(60_000),
      })
      .toBeVisible();
    await expect.poll(currentUrl).toBe('/');
    // A settings link would only have set a `#<tab>` hash over the editor.
    expect(globalThis.location.hash).toBe('');
    await expect
      .element(page.getByRole('dialog', { name: 'Profile' }))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByTestId('unsaved-changes-modal-title'))
      .not.toBeInTheDocument();

    await networkIdle();

    expect(store.creates).toHaveLength(0);
    expect(store.patches).toHaveLength(0);
  });
});
