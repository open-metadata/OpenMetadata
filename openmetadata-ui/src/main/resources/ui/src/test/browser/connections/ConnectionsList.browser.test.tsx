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
import { beforeEach, describe, expect, it } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DefaultAppMode } from '../../../generated/api/configuration/appConfiguration';
import { mountApp, serveShellChrome } from '../app-mode/appMode';
import { many } from '../fixtures/entities';
import { worker } from '../msw';
import { currentUrl } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  connectionsHandlers,
  makeServiceSummary,
  serviceDetailsHandlers,
} from './connections';

const PREFIX = 'views-service';

// More rows than the largest list page size (25), so paging has a page 2.
// Still under the estate limit, so the page sorts and pages it in the browser.
const SERVICES = many(30, (i) =>
  makeServiceSummary(`${PREFIX}-${String(i).padStart(2, '0')}`, i)
);
const OTHER = makeServiceSummary('unrelated-service', 99);
const ESTATE = [...SERVICES, OTHER];

// The first wait in any test may pay the AI shell's cold load.
const firstRender = { timeout: scaled(60_000) };

const rowNames = () =>
  page
    .getByTestId(/^connections-list-row-/)
    .elements()
    .map((row) => row.dataset.testid ?? '');

const renderAiMode = async (url: string) => {
  const { handlers, workspace } = connectionsHandlers(ESTATE);
  worker.use(...handlers);
  const screen = await mountApp(url, DefaultAppMode.AI);

  return { screen, workspace };
};

const openConnections = async (url = '/connections') => {
  const mounted = await renderAiMode(url);

  await expect
    .element(page.getByTestId('connections-results'), firstRender)
    .toBeVisible();

  return mounted;
};

const switchToList = async () => {
  await userEvent.click(page.getByTestId('list-view-toggle'));

  await expect.element(page.getByTestId('connections-list-view')).toBeVisible();
};

beforeEach(serveShellChrome);

// Replaces the list tests in Collate's ConnectionsPage.spec.ts and
// ConnectionsPageViews.spec.ts (open-metadata/openmetadata-collate#9195).
describe('Connections list', suiteTimeout(90_000), () => {
  it('shows the database category and finds a service by search', async () => {
    await openConnections();

    await expect
      .element(page.getByTestId('connections-nav-databaseServices'))
      .toBeVisible();

    await userEvent.fill(
      page.getByRole('textbox', { name: /search connections/i }),
      OTHER.name
    );

    await expect
      .element(page.getByTestId(`service-card-${OTHER.name}`))
      .toBeVisible();
    await expect
      .element(page.getByTestId(`service-card-${SERVICES[0].name}`))
      .not.toBeInTheDocument();
  });

  it('opens a service from its card', async () => {
    worker.use(...serviceDetailsHandlers(OTHER));
    await openConnections();

    await userEvent.click(page.getByTestId(`service-card-${OTHER.name}`));

    await expect
      .poll(currentUrl)
      .toBe(`/connections/databaseServices/${OTHER.name}`);
    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveTextContent(OTHER.name);
  });

  it('keeps the list view across a parameter-free navigation', async () => {
    const { screen } = await openConnections();
    await switchToList();

    await expect.poll(currentUrl).toContain('viewMode=list');

    // The choice is a stored preference, so a fresh mount without the query
    // parameter still opens the list. Unmount first: render() appends a new
    // container, and the old tree's list view would satisfy the assertion.
    await screen.unmount();
    await openConnections('/connections');

    await expect
      .element(page.getByTestId('connections-list-view'))
      .toBeVisible();
  });

  it('searches services in list view', async () => {
    await openConnections();
    await switchToList();

    await userEvent.fill(page.getByTestId('search-connections-input'), PREFIX);

    // Debounced: wait until every row shown matches, not until rows exist.
    await expect
      .poll(() => {
        const names = rowNames();

        return names.length > 0 && names.every((name) => name.includes(PREFIX));
      })
      .toBe(true);
  });

  it('pages the list a page size at a time', async () => {
    await openConnections();
    await switchToList();
    const pageSizeButton = page
      .getByTestId('rows-per-page-dropdown')
      .getByRole('button');

    await expect.element(pageSizeButton).toHaveTextContent(/\d+/);

    const pageSize = Number(
      pageSizeButton.element().textContent?.match(/\d+/)?.[0]
    );

    await expect.poll(() => rowNames().length).toBe(pageSize);

    const firstPage = rowNames().join();

    await userEvent.click(
      page.getByRole('button', { name: 'Page 2', exact: true })
    );

    await expect.poll(() => rowNames().join()).not.toBe(firstPage);
  });

  it('sorts the list by descending service name', async () => {
    await openConnections();
    await switchToList();

    await expect.poll(() => rowNames().length).toBeGreaterThan(1);

    const pageSize = rowNames().length;
    const rowId = (name: string) => `connections-list-row-${name}`;
    const byName = ESTATE.map(({ name }) => name).sort();

    expect(rowNames()).toEqual(byName.slice(0, pageSize).map(rowId));

    await userEvent.click(page.getByTestId('connections-list-name-header'));

    // The sort spans the whole estate, not the page on screen.
    await expect
      .poll(rowNames)
      .toEqual(byName.reverse().slice(0, pageSize).map(rowId));
  });

  it('opens a service from its list row', async () => {
    worker.use(...serviceDetailsHandlers(SERVICES[0]));
    await openConnections();
    await switchToList();

    await userEvent.click(
      page.getByTestId(`connections-list-row-${SERVICES[0].name}`)
    );

    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveTextContent(SERVICES[0].name);
    await expect
      .element(page.getByTestId('breadcrumb').getByText(SERVICES[0].name))
      .toBeVisible();
  });

  it('the sidebar Connections item opens the list', async () => {
    worker.use(...serviceDetailsHandlers(OTHER));
    const { workspace } = await renderAiMode(
      `/connections/databaseServices/${OTHER.name}`
    );

    await expect
      .element(page.getByTestId('entity-header-display-name'), firstRender)
      .toHaveTextContent(OTHER.name);

    await userEvent.click(
      page
        .getByTestId('ask-main-panel-nav')
        .getByTestId('ask-nav-item-connections')
    );

    await expect.poll(currentUrl).toBe('/connections');
    await expect.element(page.getByTestId('connections-results')).toBeVisible();
    await expect.poll(() => workspace.overviewCalls.length).toBeGreaterThan(0);
  });

  // Everything that linked to settings/services routes through /connections
  // now, and AI mode serves no such page: its not-found page renders in place,
  // with no redirect. The bare and tab paths are separate routes.
  it.each(['/settings/services', '/settings/services/databases'])(
    'does not serve %s in AI mode',
    async (path) => {
      await renderAiMode(path);

      await expect
        .element(page.getByTestId('ai-not-found-page'), firstRender)
        .toBeVisible();
      expect(currentUrl()).toBe(path);
    }
  );
});
