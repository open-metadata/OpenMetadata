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
 * The "Persona customize UI tab" checks of
 * playwright/e2e/Features/CustomizeDetailPage.spec.ts: the persona's Customize
 * UI options, the navigation editor's default state, and a navigation saved
 * for the persona hiding sidebar items for a user on it. Real pages; only the
 * network is mocked, and the persona's document is kept in memory the way
 * DocStoreResource keeps it.
 */
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import AppSidebar from '../../../components/AppSidebar/AppSidebar.component';
import { NavigationItem } from '../../../generated/system/ui/uiCustomization';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  closeToasts,
  DocStore,
  openCustomizeUI,
  PERSONA,
  PERSONA_USER,
  renderWithToasts,
  saveLayout,
  serveDocStore,
  switchToPersonaUser,
} from './customizePage';

const DATA_ASSETS = [
  'Table',
  'Topic',
  'Dashboard',
  'Ml Model',
  'Pipeline',
  'Dashboard Data Model',
  'API Collection',
  'Search Index',
  'Container',
  'Database',
  'Database Schema',
  'Stored Procedure',
  'API Endpoint',
];

const GOVERNANCE = ['Domain', 'Data Product', 'Glossary', 'Glossary Term'];

// Every top-level and nested item the navigation editor lists, shown by default.
const NAV_ITEMS = [
  'Explore',
  'Lineage',
  'Observability',
  'Data Quality',
  'Incident Manager',
  'Alerts',
  'Insights',
  'Data Marketplace',
  'Govern',
  'Glossary',
  'Classification',
  'Metrics',
];

const navRow = (name: string) =>
  page.getByTestId('page-layout-v1').getByRole('row', { name, exact: true });

const openNavigationEditor = async () => {
  await renderWithToasts(`/customize-page/${PERSONA.name}/navigation`);

  await expect
    .element(navRow('Explore'), { timeout: scaled(60_000) })
    .toBeVisible();
};

const toggleNavItem = async (name: string, shown: boolean) => {
  await userEvent.click(
    navRow(name).getByCSS('[data-testid^="navigation-switch-"]')
  );

  const toggle = expect.element(navRow(name).getByRole('switch'));
  await (shown ? toggle.toBeChecked() : toggle.not.toBeChecked());
};

/** Ids of the navigation items the saved document hides, nested included. */
const hiddenIds = (store: DocStore) => {
  const walk = (items: NavigationItem[] = []): string[] =>
    items.flatMap((item) => [
      ...(item.isHidden ? [item.id] : []),
      ...walk(item.children),
    ]);

  return walk(store.current()?.data.navigation);
};

/** The sidebar a user on the persona gets, once its document has loaded. */
const openSidebarAsPersonaUser = async () => {
  await switchToPersonaUser();
  await renderApp('/my-data', PERSONA_USER, { router: <AppSidebar /> });

  await expect
    .element(page.getByTestId('app-bar-item-my-data'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  // The persona's document lands after the first paint; hidden items leave
  // the DOM only then.
  await networkIdle();
};

const sidebarItem = (id: string) => page.getByTestId(`app-bar-item-${id}`);

describe('The persona Customize UI tab', suiteTimeout(150_000), () => {
  afterEach(closeToasts);

  test('offers navigation, the home page, governance and data assets', async () => {
    serveDocStore();
    const options = await openCustomizeUI();

    for (const category of [
      'Navigation',
      'Home Page',
      'Governance',
      'Data Assets',
    ]) {
      await expect
        .element(options.getByText(category, { exact: true }))
        .toBeVisible();
    }
  });

  test.each([
    ['Data Assets', DATA_ASSETS],
    ['Governance', GOVERNANCE],
  ])('%s lists each page it customizes', async (category, types) => {
    serveDocStore();
    const options = await openCustomizeUI(category);

    for (const type of types) {
      await expect
        .element(options.getByText(type, { exact: true }))
        .toBeVisible();
    }
  });

  test('the navigation editor shows every item by default', async () => {
    serveDocStore();
    await openNavigationEditor();

    for (const item of NAV_ITEMS) {
      await expect.element(navRow(item)).toBeVisible();
      await expect.element(navRow(item).getByRole('switch')).toBeChecked();
    }
  });

  test('items hidden in the persona’s navigation leave its users’ sidebar', async () => {
    const store = serveDocStore();
    await openNavigationEditor();
    await toggleNavItem('Explore', false);
    await toggleNavItem('Metrics', false);
    await saveLayout('created');

    expect(store.creates).toHaveLength(1);
    expect(hiddenIds(store)).toEqual(['/explore', '/metrics']);

    await openSidebarAsPersonaUser();

    await expect.element(sidebarItem('explore')).not.toBeInTheDocument();
    await expect.element(sidebarItem('metrics')).not.toBeInTheDocument();
    await expect.element(sidebarItem('lineage')).toBeVisible();
    await expect.element(sidebarItem('glossary')).toBeInTheDocument();
    await expect.element(sidebarItem('incident-manager')).toBeInTheDocument();

    // Back in the editor, show both again and hide two others: an update.
    await switchToPersonaUser();
    await openNavigationEditor();

    await expect
      .element(navRow('Explore').getByRole('switch'))
      .not.toBeChecked();

    await toggleNavItem('Explore', true);
    await toggleNavItem('Metrics', true);
    await toggleNavItem('Glossary', false);
    await toggleNavItem('Incident Manager', false);
    await saveLayout('updated');

    expect(store.patches).toHaveLength(1);
    expect(hiddenIds(store)).toEqual(['/incident-manager', '/glossary']);

    await openSidebarAsPersonaUser();

    await expect.element(sidebarItem('glossary')).not.toBeInTheDocument();
    await expect
      .element(sidebarItem('incident-manager'))
      .not.toBeInTheDocument();
    await expect.element(sidebarItem('explore')).toBeVisible();
    await expect.element(sidebarItem('metrics')).toBeInTheDocument();
  });
});
