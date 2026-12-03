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
import { ToastProvider } from '@openmetadata/ui-core-components';
import { applyPatch, Operation } from 'fast-json-patch';
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import AuthenticatedAppRouter from '../../../components/AppRouter/AuthenticatedAppRouter';
import AppSidebar from '../../../components/AppSidebar/AppSidebar.component';
import { Document } from '../../../generated/entity/docStore/document';
import { NavigationItem } from '../../../generated/system/ui/uiCustomization';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { closeToastsAfterEach } from '../session';
import { scaled, suiteTimeout } from '../timeouts';

const PERSONA = {
  id: 'persona-navigation',
  name: 'pw_navigation_persona',
  fullyQualifiedName: 'pw_navigation_persona',
  displayName: 'PW Navigation Persona',
  users: [],
  version: 0.1,
};
const DOCUMENT_FQN = `persona.${PERSONA.fullyQualifiedName}`;
const NAVIGATION_URL = `/customize-page/${PERSONA.fullyQualifiedName}/navigation`;

interface DocStore {
  document?: Document;
  creates: Document[];
  patches: Operation[][];
}

/**
 * The persona's customization document as the server keeps it: none until
 * the first save creates it (404 meanwhile), then PATCHes apply to it.
 */
const servePersonaDocument = (): DocStore => {
  const store: DocStore = { creates: [], patches: [] };
  worker.use(
    http.get('/api/v1/personas/name/:fqn', () => HttpResponse.json(PERSONA)),
    http.get('/api/v1/docStore/name/:fqn', ({ params }) =>
      store.document && params.fqn === DOCUMENT_FQN
        ? HttpResponse.json(store.document)
        : HttpResponse.json(
            {
              code: 404,
              message: `document instance for ${params.fqn} not found`,
            },
            { status: 404 }
          )
    ),
    http.post('/api/v1/docStore', async ({ request }) => {
      const body = (await request.json()) as Document;
      store.creates.push(body);
      store.document = { ...body, id: 'persona-document', version: 0.1 };

      return HttpResponse.json(store.document, { status: 201 });
    }),
    http.patch('/api/v1/docStore/:id', async ({ request }) => {
      const ops = (await request.json()) as Operation[];
      store.patches.push(ops);
      store.document = applyPatch(
        structuredClone(store.document as Document),
        ops
      ).newDocument;

      return HttpResponse.json(store.document);
    })
  );

  return store;
};

/** The navigation the last save stored. */
const savedNavigation = (store: DocStore) =>
  (store.document?.data as { navigation?: NavigationItem[] } | undefined)
    ?.navigation ?? [];

const findItem = (
  items: NavigationItem[],
  id: string
): NavigationItem | undefined =>
  items.reduce<NavigationItem | undefined>(
    (found, item) =>
      found ?? (item.id === id ? item : findItem(item.children ?? [], id)),
    undefined
  );

closeToastsAfterEach();

const openNavigation = async () => {
  await renderApp(NAVIGATION_URL, undefined, {
    // The app's left sidebar, as AppContainer mounts it beside the routes.
    router: (
      <>
        <AppSidebar />
        <AuthenticatedAppRouter />
      </>
    ),
    wrap: (app) => (
      <>
        <ToastProvider />
        {app}
      </>
    ),
  });

  await expect
    .element(page.getByRole('treegrid'), { timeout: scaled(60_000) })
    .toBeVisible();
};

const saveButton = () => page.getByTestId('save-button');
const treegrid = () => page.getByRole('treegrid');
const row = (label: string) =>
  treegrid().getByRole('row', { name: label, exact: true });
const switchIn = (label: string) =>
  row(label).getByCSS('[data-testid^="navigation-switch-"]');

/** Keys of the rows in the order the tree renders them. */
const rowOrder = () =>
  [...treegrid().element().querySelectorAll('[role="row"][data-key]')].map(
    (element) => element.getAttribute('data-key')
  );

describe('Settings › Persona navigation', suiteTimeout(150_000), () => {
  test('should show navigation blocker when leaving with unsaved changes', async () => {
    const store = servePersonaDocument();
    await openNavigation();
    await userEvent.click(page.getByTestId('navigation-switch-/explore'));

    await expect.element(saveButton()).toBeEnabled();

    await userEvent.click(
      page.getByTestId('left-sidebar').getByTestId('app-bar-item-settings')
    );

    await expect
      .element(page.getByTestId('unsaved-changes-modal-title'))
      .toHaveTextContent('Unsaved changes');
    await expect
      .element(page.getByTestId('unsaved-changes-modal-description'))
      .toHaveTextContent('Do you want to save or discard changes?');
    await expect
      .element(page.getByTestId('unsaved-changes-modal-save'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('unsaved-changes-modal-discard'));

    await expect.poll(() => globalThis.location.pathname).toBe('/settings');
    expect(store.creates).toHaveLength(0);
    expect(store.patches).toHaveLength(0);
  });

  test('should handle reset functionality and prevent navigation blocker after save', async () => {
    const store = servePersonaDocument();
    await openNavigation();
    const domainSwitch = switchIn('Domains');
    const exploreSwitch = page.getByTestId('navigation-switch-/explore');

    // As after the earlier Playwright tests: a stored layout equal to the
    // default, saved through the page (hide Explore, save, show it, save).
    await userEvent.click(exploreSwitch);
    await userEvent.click(saveButton());

    await expect.poll(() => store.creates.length).toBe(1);

    await userEvent.click(exploreSwitch);
    await userEvent.click(saveButton());

    await expect.poll(() => store.patches.length).toBe(1);

    await expect.element(saveButton()).toBeDisabled();

    await expect.element(domainSwitch.getByRole('switch')).toBeChecked();

    await userEvent.click(domainSwitch);

    await expect.element(saveButton()).toBeEnabled();
    await expect.element(domainSwitch.getByRole('switch')).not.toBeChecked();

    await userEvent.click(page.getByTestId('reset-button'));

    await expect
      .element(page.getByTestId('unsaved-changes-modal-title'))
      .toHaveTextContent('Reset Default Layout');
    await expect
      .element(page.getByTestId('unsaved-changes-modal-description'))
      .toHaveTextContent(
        'Are you sure you want to apply the "Default Layout"?'
      );
    await expect
      .element(page.getByTestId('unsaved-changes-modal-discard'))
      .toBeVisible();

    await userEvent.click(page.getByTestId('unsaved-changes-modal-save'));

    await expect.element(domainSwitch.getByRole('switch')).toBeChecked();
    await expect.element(saveButton()).toBeDisabled();
  });

  test('should support drag and drop reordering of navigation items', async () => {
    servePersonaDocument();
    await openNavigation();

    const [first, second] = rowOrder();

    await userEvent.dragAndDrop(row('Home'), row('Explore'), {
      // The middle of a row is a drop "on" it; its bottom edge drops after it.
      targetPosition: {
        x: row('Explore').element().getBoundingClientRect().width / 2,
        y: row('Explore').element().getBoundingClientRect().height - 2,
      },
    });

    await expect.poll(() => rowOrder().slice(0, 2)).toEqual([second, first]);
    await expect.element(saveButton()).toBeEnabled();
  });

  // React Aria only wires keyboard drag-start through a `slot="drag"` button,
  // so each draggable row must render Tree.DragButton (WCAG 2.1.1).
  test('keyboard users can reorder navigation items via the drag handle button (a11y regression)', async () => {
    servePersonaDocument();
    await openNavigation();

    const topRows = [
      ...treegrid()
        .element()
        .querySelectorAll('[role="row"][data-key][aria-level="1"]'),
    ]
      .slice(0, 3)
      .map((element) => ({
        key: element.getAttribute('data-key'),
        label: element.getAttribute('aria-label') ?? '',
      }));
    const [first, second, third] = topRows;
    const dropTarget = (name: string) =>
      treegrid().getByRole('button', { name, exact: true });

    (row(first.label).element() as HTMLElement).focus();
    await userEvent.keyboard('{ArrowRight}');

    await expect
      .element(row(first.label).getByRole('button', { name: 'Move' }))
      .toHaveFocus();

    await userEvent.keyboard('{Enter}');

    await expect
      .element(dropTarget(`Insert between ${first.label} and ${second.label}`))
      .toHaveFocus();

    await userEvent.keyboard('{ArrowDown}');

    await expect.element(dropTarget(`Drop on ${second.label}`)).toHaveFocus();

    await userEvent.keyboard('{ArrowDown}');

    await expect
      .element(dropTarget(`Insert between ${second.label} and ${third.label}`))
      .toHaveFocus();

    await userEvent.keyboard('{Enter}');

    await expect.element(saveButton()).toBeEnabled();
    await expect
      .poll(() => rowOrder().slice(0, 2))
      .toEqual([second.key, first.key]);
  });

  // Regression for issue #28738: navigation ordering customisations used to
  // revert to the default tree order after saving and reopening the page.
  test('should persist a reordered sub-item after reload', async () => {
    const store = servePersonaDocument();
    await openNavigation();
    const isDataQualityBelowIncidentManager = () => {
      const order = rowOrder();

      return (
        order.indexOf('/data-quality') > order.indexOf('/incident-manager')
      );
    };

    await expect.element(row('Data Quality')).toBeVisible();
    await expect.element(row('Incident Manager')).toBeVisible();
    expect(isDataQualityBelowIncidentManager()).toBe(false);

    const target = row('Incident Manager').element().getBoundingClientRect();
    await userEvent.dragAndDrop(row('Data Quality'), row('Incident Manager'), {
      targetPosition: { x: target.width / 2, y: target.height - 2 },
    });

    await expect.poll(isDataQualityBelowIncidentManager).toBe(true);

    await userEvent.click(saveButton());

    await expect.poll(() => store.creates.length).toBe(1);

    const observability = savedNavigation(store).find(({ children }) =>
      children?.some(({ id }) => id === '/data-quality')
    );
    const childIds = observability?.children?.map(({ id }) => id) ?? [];

    expect(childIds.indexOf('/data-quality')).toBeGreaterThan(
      childIds.indexOf('/incident-manager')
    );
    expect(findItem(savedNavigation(store), '/data-quality')).toBeDefined();

    // Reopen the page: the new order must persist, not revert to default.
    await cleanup();
    await openNavigation();

    await expect.element(row('Data Quality')).toBeVisible();
    await expect.poll(isDataQualityBelowIncidentManager).toBe(true);
  });
});
