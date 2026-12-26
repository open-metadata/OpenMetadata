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
 * The persona's AI sidebar customize page lists each module's sub-menu items
 * with their own switch, so an admin hides one item (Governance → Workflows)
 * without hiding the module
 * (ADR:2026-12-09-persona-sub-menu-hides-are-stored-as-module-children).
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { APP_MODE_SIDEBAR_CUSTOMIZATION_KEY } from '../../../components/platform/ai-shell/Sidebar/appModeSidebar.constants';
import { Persona } from '../../../generated/entity/teams/persona';
import { NavigationItem } from '../../../generated/system/ui/uiCustomization';
import { serveEntity } from '../fixtures/entityPage';
import { currentUrl } from '../renderWithApp';
import { closeToastsAfterEach, renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';
import { DocStore, PERSONA, serveDocStore } from './customizePage';

closeToastsAfterEach();

const SIDEBAR_URL = `/customize-page/${PERSONA.fullyQualifiedName}/askCollateSidebar`;

const subItemSwitch = (name: string) => page.getByRole('switch', { name });

const openSidebarEditor = async () => {
  await renderWithToasts(SIDEBAR_URL);

  await expect
    .element(page.getByTestId('ask-sidebar-switch-govern'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
};

const topLevelRows = () =>
  [
    ...page
      .getByRole('treegrid')
      .element()
      .querySelectorAll('[role="row"][data-key][aria-level="1"]'),
  ].map((element) => ({
    key: element.getAttribute('data-key') ?? '',
    label: element.getAttribute('aria-label') ?? '',
  }));

const savedGovernance = (store: DocStore) =>
  (
    store.current()?.data[APP_MODE_SIDEBAR_CUSTOMIZATION_KEY] as
      | NavigationItem[]
      | undefined
  )?.find((item) => item.id === 'govern');

describe('AI sidebar customize page', suiteTimeout(180_000), () => {
  test('hides one Governance sub-menu item and keeps the module', async () => {
    const store = serveDocStore(PERSONA);
    // Save returns to the persona's settings page.
    serveEntity<Persona>('personas', PERSONA);
    await openSidebarEditor();

    await userEvent.click(
      page
        .getByRole('row', { name: 'Governance' })
        .getByTestId('tree-expand-btn')
    );

    await expect.element(subItemSwitch('Glossary')).toBeChecked();
    await expect.element(subItemSwitch('Workflows')).toBeChecked();

    // Sub-menu items keep their module's order: React Aria needs a drag slot
    // on every row, so theirs is there but disabled and hidden.
    await expect
      .element(
        page
          .getByRole('row', { name: 'Workflows', exact: true })
          .getByTestId('ask-sidebar-drag-handle')
      )
      .toBeDisabled();

    // The switch input is visually hidden; its label takes the click.
    await userEvent.click(
      page.getByTestId('ask-sidebar-switch-govern.workflows')
    );

    await expect.element(subItemSwitch('Workflows')).not.toBeChecked();

    await userEvent.click(page.getByTestId('save-button'));

    await expect.poll(() => store.creates.length).toBe(1);

    const governance = savedGovernance(store);

    expect(governance?.isHidden).toBe(false);
    expect(
      governance?.children?.map(({ id, isHidden }) => ({ id, isHidden }))
    ).toEqual([
      { id: 'govern.glossary', isHidden: false },
      { id: 'govern.ontology-explorer', isHidden: false },
      { id: 'govern.tags', isHidden: false },
      { id: 'govern.metrics', isHidden: false },
      { id: 'govern.workflows', isHidden: true },
    ]);

    await expect
      .poll(currentUrl, { timeout: scaled(10_000) })
      .toMatch(new RegExp(`/settings/persona/${PERSONA.name}$`));
  });

  test('opens a module with a hidden sub-item expanded, its switch off', async () => {
    serveDocStore(PERSONA, {
      [APP_MODE_SIDEBAR_CUSTOMIZATION_KEY]: [
        {
          id: 'govern',
          pageId: 'govern',
          title: 'label.governance',
          isHidden: false,
          children: [
            {
              id: 'govern.workflows',
              pageId: 'govern.workflows',
              title: 'label.workflow-plural',
              isHidden: true,
            },
          ],
        },
      ],
    });
    await openSidebarEditor();

    await expect.element(subItemSwitch('Workflows')).not.toBeChecked();
    await expect.element(subItemSwitch('Glossary')).toBeChecked();
    await expect.element(subItemSwitch('Governance')).toBeChecked();
  });

  test('keeps a sub-menu item pinned to the top level when saving', async () => {
    const store = serveDocStore(PERSONA, {
      [APP_MODE_SIDEBAR_CUSTOMIZATION_KEY]: [
        'govern.glossary',
        'govern',
        'explore',
      ].map((id) => ({ id, pageId: id, title: id, isHidden: false })),
    });
    serveEntity<Persona>('personas', PERSONA);
    await openSidebarEditor();

    expect(topLevelRows()[0].key).toBe('govern.glossary');

    await userEvent.click(page.getByTestId('ask-sidebar-switch-explore'));
    await userEvent.click(page.getByTestId('save-button'));

    await expect.poll(() => store.patches.length).toBe(1);

    const saved = store.current()?.data[APP_MODE_SIDEBAR_CUSTOMIZATION_KEY] as
      | NavigationItem[]
      | undefined;

    expect(saved?.[0]).toMatchObject({
      id: 'govern.glossary',
      isHidden: false,
    });
    expect(saved?.find(({ id }) => id === 'explore')?.isHidden).toBe(true);
  });

  // React Aria starts a keyboard drag only from a row's `slot="drag"` button.
  test('reorders modules with the keyboard through the drag handle', async () => {
    const store = serveDocStore(PERSONA);
    serveEntity<Persona>('personas', PERSONA);
    await openSidebarEditor();

    const [first, second, third] = topLevelRows();
    const dropTarget = (name: string) =>
      page.getByRole('treegrid').getByRole('button', { name, exact: true });

    (
      page
        .getByRole('row', { name: first.label, exact: true })
        .element() as HTMLElement
    ).focus();
    await userEvent.keyboard('{ArrowRight}');

    await expect
      .element(
        page
          .getByRole('row', { name: first.label, exact: true })
          .getByRole('button', { name: 'Move' })
      )
      .toHaveFocus();

    await userEvent.keyboard('{Enter}');

    await expect
      .element(dropTarget(`Insert between ${first.label} and ${second.label}`))
      .toHaveFocus();

    await userEvent.keyboard('{ArrowDown}');
    await userEvent.keyboard('{ArrowDown}');

    await expect
      .element(dropTarget(`Insert between ${second.label} and ${third.label}`))
      .toHaveFocus();

    await userEvent.keyboard('{Enter}');

    await expect
      .poll(() =>
        topLevelRows()
          .slice(0, 2)
          .map(({ key }) => key)
      )
      .toEqual([second.key, first.key]);

    await userEvent.click(page.getByTestId('save-button'));

    await expect.poll(() => store.creates.length).toBe(1);

    const saved = store.current()?.data[APP_MODE_SIDEBAR_CUSTOMIZATION_KEY] as
      | NavigationItem[]
      | undefined;

    expect(saved?.slice(0, 2).map(({ id }) => id)).toEqual([
      second.key,
      first.key,
    ]);
  });
});
