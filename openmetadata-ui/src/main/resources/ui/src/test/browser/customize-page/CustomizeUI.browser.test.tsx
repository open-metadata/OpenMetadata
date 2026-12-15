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
 * for the persona hiding sidebar items for a user on it. Also
 * playwright/e2e/Features/CustomizeNavigationNewItems.spec.ts: items shipped
 * after a persona's navigation was saved stay hidden, and Cancel in the
 * navigation editor asks once. Real pages; only the
 * network is mocked, and the persona's document is kept in memory the way
 * DocStoreResource keeps it.
 */
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import AppSidebar from '../../../components/AppSidebar/AppSidebar.component';
import NavBar from '../../../components/NavBar/NavBar';
import { Persona } from '../../../generated/entity/teams/persona';
import { NavigationItem } from '../../../generated/system/ui/uiCustomization';
import { clearPersonaSession } from '../../../utils/PersonaSessionUtils';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { closeToasts, renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';
import {
  DocStore,
  NAVIGATION_PERSONA,
  openCustomizeUI,
  PERSONA,
  PERSONA_USER,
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

const openNavigationEditor = async (p: Persona = PERSONA) => {
  await renderWithToasts(`/customize-page/${p.name}/navigation`);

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

const sidebarItem = (id: string) => page.getByTestId(`app-bar-item-${id}`);

/**
 * Signs in as the user, who lands on its default persona (no navigation saved,
 * so every item shows), and switches to `NAVIGATION_PERSONA` from the profile
 * menu, as the spec's second browser does. Waits until that persona's
 * document has been read and the sidebar has settled on it.
 */
const switchPersonaFromProfileMenu = async (store: DocStore) => {
  await switchToPersonaUser();
  worker.use(
    // What the navbar reads on start: no natural-language search, the
    // server version, the signed-in user with its personas, and no domains.
    http.get('/api/v1/system/search/nlq', () => HttpResponse.json(false)),
    http.get('/api/v1/system/version', () =>
      HttpResponse.json({ version: '1.12.0' })
    ),
    http.get('/api/v1/users/name/:name', () => HttpResponse.json(PERSONA_USER)),
    http.get('/api/v1/domains/hierarchy', () => HttpResponse.json(EMPTY_LIST))
  );
  await renderApp('/my-data', PERSONA_USER, {
    router: (
      <>
        <NavBar />
        <AppSidebar />
      </>
    ),
  });

  await expect
    .element(sidebarItem('my-data'), { timeout: scaled(60_000) })
    .toBeVisible();

  await networkIdle();
  const reads = store.reads;

  for (const id of ['explore', 'metrics', 'glossary', 'incident-manager']) {
    await expect.element(sidebarItem(id)).toBeInTheDocument();
  }

  await userEvent.click(page.getByTestId('dropdown-profile'));
  await userEvent.click(
    page.getByRole('menuitem', { name: NAVIGATION_PERSONA.displayName })
  );

  await expect
    .element(page.getByTestId('default-persona'))
    .toHaveTextContent(NAVIGATION_PERSONA.displayName ?? '');
  await expect.poll(() => store.reads).toBeGreaterThan(reads);

  await networkIdle();
};

describe('The persona Customize UI tab', suiteTimeout(150_000), () => {
  afterEach(() => {
    closeToasts();
    // The profile menu keeps the picked persona for the browser session.
    clearPersonaSession();
  });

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

  test('a user who switches to a persona from the profile menu gets its navigation', async () => {
    serveDocStore();
    const store = serveDocStore(NAVIGATION_PERSONA);
    await openNavigationEditor(NAVIGATION_PERSONA);
    await toggleNavItem('Explore', false);
    await toggleNavItem('Metrics', false);
    await saveLayout('created');

    expect(store.creates).toHaveLength(1);
    expect(hiddenIds(store)).toEqual(['/explore', '/metrics']);

    await switchPersonaFromProfileMenu(store);

    await expect.element(sidebarItem('explore')).not.toBeInTheDocument();
    await expect.element(sidebarItem('metrics')).not.toBeInTheDocument();
    await expect.element(sidebarItem('lineage')).toBeVisible();
    await expect.element(sidebarItem('glossary')).toBeInTheDocument();
    await expect.element(sidebarItem('incident-manager')).toBeInTheDocument();

    // Back in the editor, show both again and hide two others: an update.
    await switchToPersonaUser();
    await openNavigationEditor(NAVIGATION_PERSONA);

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

    await switchPersonaFromProfileMenu(store);

    await expect.element(sidebarItem('glossary')).not.toBeInTheDocument();
    await expect
      .element(sidebarItem('incident-manager'))
      .not.toBeInTheDocument();
    await expect.element(sidebarItem('explore')).toBeVisible();
    await expect.element(sidebarItem('metrics')).toBeInTheDocument();
  });

  // A navigation saved before Metrics and Data Insights existed, titled with
  // the keys the editor saves: Explore and
  // Classification hidden, Metrics absent from Govern, Data Insights absent.
  const SAVED_BEFORE_NEW_ITEMS: NavigationItem[] = [
    {
      id: '/explore',
      title: 'label.explore',
      isHidden: true,
      pageId: '/explore',
    },
    {
      id: 'governance',
      title: 'label.govern',
      isHidden: false,
      pageId: 'governance',
      children: [
        {
          id: '/glossary',
          title: 'label.glossary',
          isHidden: false,
          pageId: '/glossary',
        },
        {
          id: '/tags',
          title: 'label.classification',
          isHidden: true,
          pageId: '/tags',
        },
      ],
    },
  ];

  test('items missing from a saved navigation are off in the editor and hidden in the sidebar', async () => {
    serveDocStore();
    const store = serveDocStore(NAVIGATION_PERSONA, {
      pages: [],
      navigation: SAVED_BEFORE_NEW_ITEMS,
    });
    await openNavigationEditor(NAVIGATION_PERSONA);

    await expect
      .element(navRow('Metrics').getByRole('switch'))
      .not.toBeChecked();
    await expect.element(navRow('Glossary').getByRole('switch')).toBeChecked();

    await switchPersonaFromProfileMenu(store);

    await expect.element(sidebarItem('data-insight')).not.toBeInTheDocument();
    await expect.element(sidebarItem('explore')).not.toBeInTheDocument();
    await expect.element(sidebarItem('glossary')).toBeInTheDocument();
    await expect.element(sidebarItem('tags')).not.toBeInTheDocument();
    await expect.element(sidebarItem('metrics')).not.toBeInTheDocument();
  });

  // Regression: Cancel used to open both the header's own modal and
  // NavigationBlocker's, so Discard had to be clicked twice.
  test('Cancel in the navigation editor asks once and Discard leaves it', async () => {
    const store = serveDocStore();
    await openNavigationEditor();
    await toggleNavItem('Glossary', false);

    await expect.element(page.getByTestId('save-button')).toBeEnabled();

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
    expect(store.creates).toHaveLength(0);
  });
});
