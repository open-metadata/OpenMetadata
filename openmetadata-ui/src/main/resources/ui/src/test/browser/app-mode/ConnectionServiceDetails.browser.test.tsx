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
 * The page side of playwright/e2e/Features/AIMode/ConnectionServiceDetails.spec.ts for a
 * database service: the AI-mode service page (`/connections/<category>/<fqn>`) lists its
 * databases with their owners and tags, pages them (and keeps the page across a reload), lists
 * soft-deleted ones behind the Deleted switch, restores the full list once a search is cleared,
 * opens the version history, shows the active announcement on every tab, and offers no header
 * edits on a soft-deleted service. A metadata service gets no data-assets tab.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, it } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DefaultAppMode } from '../../../generated/api/configuration/appConfiguration';
import { AnnouncementStatus } from '../../../generated/entity/feed/announcement';
import { DatabaseService } from '../../../generated/entity/services/databaseService';
import {
  MetadataService,
  MetadataServiceType,
} from '../../../generated/entity/services/metadataService';
import { serveAnnouncements } from '../fixtures/announcements';
import { many, named, uid } from '../fixtures/entities';
import { isListPage } from '../fixtures/paging';
import { ADMIN, servePersona } from '../fixtures/personas';
import { serveWildcardSearch } from '../fixtures/search';
import { makeDatabaseService } from '../fixtures/services';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { describePaginatedList } from '../paginationContract';
import { currentUrl } from '../renderWithApp';
import { suiteTimeout } from '../timeouts';
import { mountApp, serveShellChrome } from './appMode';
import {
  firstRender,
  PERSONAL_TAG,
  rowOf,
  serveAssets,
  serveService,
} from './connectionService';

const SERVICE: DatabaseService = {
  ...makeDatabaseService(),
  description: 'Orders and payments',
  version: 0.2,
};
const SERVICE_FQN = SERVICE.fullyQualifiedName ?? '';
const SERVICE_REF = {
  id: SERVICE.id,
  type: 'databaseService',
  name: SERVICE.name,
  fullyQualifiedName: SERVICE_FQN,
};

const OWNER = {
  id: uid('7c2e3d4f', 1),
  type: 'user',
  name: 'pw_db_owner',
  displayName: 'PW Database Owner',
  fullyQualifiedName: 'pw_db_owner',
};

const database = (i: number) => ({
  ...named('database', i, SERVICE_FQN),
  service: SERVICE_REF,
  owners: i === 1 ? [OWNER] : [],
  tags: i === 1 ? [PERSONAL_TAG] : [],
  deleted: false,
});

const DATABASES = many(3, database);
const DELETED_DATABASE = { ...database(4), deleted: true };

const serveDatabases = () =>
  serveAssets('/api/v1/databases', DATABASES, [DELETED_DATABASE]);

const openService = (query = '', fqn = SERVICE_FQN) =>
  mountApp(`/connections/databaseServices/${fqn}${query}`, DefaultAppMode.AI);

describe('AI mode database service details', suiteTimeout(180_000), () => {
  beforeEach(() => {
    serveShellChrome();
    serveService('databaseServices', SERVICE);
  });

  it('shows the owners and tags of each database', async () => {
    const calls = serveDatabases();
    await openService();

    const owned = rowOf(DATABASES[0]);

    await expect.element(owned, firstRender).toBeVisible();
    await expect.element(owned).toHaveTextContent(OWNER.displayName);
    await expect.element(owned).toHaveTextContent('Personal');

    const sent = calls.at(-1)?.searchParams;

    expect(sent?.get('service')).toBe(SERVICE_FQN);
    expect(sent?.get('include')).toBe('non-deleted');
    expect(sent?.get('fields')?.split(',')).toEqual(
      expect.arrayContaining(['owners', 'tags'])
    );
  });

  it('opens the version history from the current version in the header', async () => {
    const versions: string[] = [];
    worker.use(
      http.get('/api/v1/services/databaseServices/:id/versions', () =>
        HttpResponse.json({
          entityType: 'databaseService',
          versions: [
            JSON.stringify(SERVICE),
            JSON.stringify({ ...SERVICE, version: 0.1, description: '' }),
          ],
        })
      ),
      http.get(
        '/api/v1/services/databaseServices/:id/versions/:version',
        ({ params }) => {
          versions.push(String(params.version));

          return HttpResponse.json(SERVICE);
        }
      )
    );
    serveDatabases();
    await openService();

    const button = page.getByTestId('version-btn');

    await expect.element(button, firstRender).toHaveTextContent('0.2');

    await userEvent.click(button);

    // As Context Center articles: the version's own route, beside the version history.
    await expect
      .poll(currentUrl)
      .toMatch(
        new RegExp(`/service/databaseServices/${SERVICE_FQN}/versions/0\\.2$`)
      );

    const history = page.getByTestId('versions-list-container');

    await expect.element(history, firstRender).toHaveTextContent(/v0\.2/);
    await expect.element(history).toHaveTextContent(/v0\.1/);
    expect(versions).toEqual(['0.2']);
  });

  it('shows its active announcement under the header on every tab', async () => {
    const title = 'Read-only during the migration';
    const announcements = serveAnnouncements([
      {
        id: uid('9f4a5b6e', 1),
        name: 'service-announcement',
        displayName: title,
        description: 'Orders are frozen',
        entityLink: `<#E::databaseService::${SERVICE_FQN}>`,
        startTime: Date.now() - 60_000,
        endTime: Date.now() + 24 * 60 * 60 * 1000,
        status: AnnouncementStatus.Active,
      },
    ]);
    serveDatabases();
    await openService();

    const banner = page.getByTestId('entity-header-announcements');

    await expect.element(banner, firstRender).toHaveTextContent(title);

    const sent = announcements.lists.at(-1);

    expect(sent?.get('entityLink')).toBe(
      `<#E::databaseService::${SERVICE_FQN}>`
    );
    expect(sent?.get('active')).toBe('true');

    await userEvent.click(page.getByRole('tab', { name: 'Connection' }));

    await expect
      .element(page.getByRole('tab', { name: 'Connection' }))
      .toHaveAttribute('aria-selected', 'true');
    await expect.element(banner).toHaveTextContent(title);
  });

  it('lists soft-deleted databases when the Deleted switch is on', async () => {
    const calls = serveDatabases();
    await openService();

    await expect.element(rowOf(DATABASES[0]), firstRender).toBeVisible();
    await expect.element(rowOf(DELETED_DATABASE)).not.toBeInTheDocument();

    const deletedSwitch = page.getByTestId('show-deleted').getByRole('switch');

    await expect.element(deletedSwitch).not.toBeChecked();

    await userEvent.click(page.getByTestId('show-deleted'));

    await expect.element(deletedSwitch).toBeChecked();
    await expect.element(rowOf(DELETED_DATABASE)).toBeVisible();
    await expect.element(rowOf(DATABASES[0])).not.toBeInTheDocument();
    expect(calls.at(-1)?.searchParams.get('include')).toBe('deleted');
  });

  it('clearing the search brings every database back', async () => {
    const calls = serveDatabases();
    const searches = serveWildcardSearch(DATABASES);
    const searched = DATABASES[1];
    await openService();

    await expect.element(rowOf(DATABASES[0]), firstRender).toBeVisible();

    await networkIdle();

    const searchBar = page.getByTestId('searchbar');
    await userEvent.fill(searchBar, searched.name);

    await expect.element(rowOf(searched)).toBeVisible();
    await expect.element(rowOf(DATABASES[0])).not.toBeInTheDocument();
    expect(searches.at(-1)?.searchParams.get('index')).toBe('database');

    const listsBefore = calls.length;
    await userEvent.clear(searchBar);

    await expect.element(rowOf(DATABASES[0])).toBeVisible();
    await expect.element(rowOf(searched)).toBeVisible();
    expect(calls.length).toBeGreaterThan(listsBefore);
  });
});

describe('AI mode soft-deleted database service', suiteTimeout(120_000), () => {
  // Asserted present on a live service first, so their absence on a deleted one is not vacuous.
  const HEADER_EDIT_BUTTONS = [
    'edit-domain-button',
    'edit-owner-button',
    'edit-tier-button',
  ];

  beforeEach(() => {
    serveShellChrome();
    servePersona(ADMIN);
  });

  it('offers no domain, owner or tier edits', async () => {
    serveService('databaseServices', SERVICE);
    const calls = serveDatabases();
    let screen = await openService();

    for (const testId of HEADER_EDIT_BUTTONS) {
      await expect.element(page.getByTestId(testId), firstRender).toBeVisible();
    }

    await expect.element(rowOf(DATABASES[0])).toBeVisible();
    expect(calls.at(-1)?.searchParams.get('include')).toBe('non-deleted');

    await screen.unmount();
    serveService('databaseServices', { ...SERVICE, deleted: true });
    calls.length = 0;
    screen = await openService();

    await expect
      .element(page.getByTestId('deleted-badge'), firstRender)
      .toBeVisible();
    // A deleted service's databases are deleted with it, so the page lists the deleted ones.
    await expect.element(rowOf(DELETED_DATABASE)).toBeVisible();
    expect(calls.at(-1)?.searchParams.get('include')).toBe('deleted');

    for (const testId of HEADER_EDIT_BUTTONS) {
      await expect.element(page.getByTestId(testId)).not.toBeInTheDocument();
    }

    await screen.unmount();
  });
});

describe('AI mode metadata service details', suiteTimeout(120_000), () => {
  const METADATA_SERVICE: MetadataService = {
    id: uid('7c2e3d50', 1),
    name: 'OpenMetadata',
    fullyQualifiedName: 'OpenMetadata',
    serviceType: MetadataServiceType.OpenMetadata,
    owners: [],
    tags: [],
    domains: [],
    followers: [],
    version: 0.1,
  };

  beforeEach(serveShellChrome);

  // As classic: a metadata service has no child assets, so no data-assets tab.
  it('offers no data-assets tab', async () => {
    serveService('metadataServices', METADATA_SERVICE);
    await mountApp(
      '/connections/metadataServices/OpenMetadata/connection',
      DefaultAppMode.AI
    );

    await expect
      .element(page.getByRole('tab', { name: 'Connection' }), firstRender)
      .toHaveAttribute('aria-selected', 'true');
    await expect
      .element(page.getByTestId('dataAssets-tab'))
      .not.toBeInTheDocument();
  });
});

describePaginatedList({
  name: 'AI mode service databases',
  route: `/connections/databaseServices/${SERVICE_FQN}`,
  listPath: '/api/v1/databases',
  isPageRequest: isListPage,
  items: many(40, database),
  itemLabel: (item) => item.displayName,
  setup: () => {
    serveShellChrome();
    serveService('databaseServices', SERVICE);
  },
  mount: (url) => mountApp(url, DefaultAppMode.AI),
  rowSelector: 'tbody tr',
});
