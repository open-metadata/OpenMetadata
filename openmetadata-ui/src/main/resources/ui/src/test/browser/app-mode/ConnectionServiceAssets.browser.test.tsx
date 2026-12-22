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
 * The page side of playwright/e2e/Features/AIMode/ConnectionServiceDetails.spec.ts for the
 * services whose assets are not databases: a storage service lists only its top-level
 * containers, a dashboard service its data models under their own tab, and a drive service its
 * directories, files and spreadsheets, each tab counted before it is opened. A drive service
 * name too long for the header ends in an ellipsis, with the full name on hover.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, it } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { DefaultAppMode } from '../../../generated/api/configuration/appConfiguration';
import { LabelType, State, TagSource } from '../../../generated/type/tagLabel';
import { named } from '../fixtures/entities';
import { serveEmptyLists } from '../fixtures/hierarchy';
import { cursorPage, isListPage } from '../fixtures/paging';
import {
  makeDashboardService,
  makeDriveService,
  makeStorageService,
} from '../fixtures/services';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { scaled, suiteTimeout } from '../timeouts';
import { mountApp, serveShellChrome } from './appMode';

const firstRender = { timeout: scaled(60_000) };

interface Asset {
  name: string;
  displayName: string;
  parent?: { id: string; type: string };
}

const rowOf = (item: Asset) =>
  page.getByRole('row').filter({ hasText: item.displayName });

const serveService = (
  category: string,
  service: { fullyQualifiedName?: string }
) =>
  worker.use(
    http.get(`/api/v1/services/${category}/name/:fqn`, () =>
      HttpResponse.json(service)
    )
  );

/**
 * A child-asset list as the server answers it: `root=true` drops nested assets, `limit=0`
 * returns only the total. Records the page requests, not the counts.
 */
const serveAssets = (path: string, items: Asset[]) => {
  const calls: URL[] = [];
  worker.use(
    http.get(path, ({ request }) => {
      const url = new URL(request.url);
      if (isListPage(url)) {
        calls.push(url);
      }
      const listed =
        url.searchParams.get('root') === 'true'
          ? items.filter((item) => !item.parent)
          : items;

      return HttpResponse.json(cursorPage(listed, url));
    })
  );

  return calls;
};

describe('AI mode service assets', suiteTimeout(180_000), () => {
  beforeEach(serveShellChrome);

  it('a storage service lists only its top-level containers', async () => {
    const service = makeStorageService();
    const parent = named('container', 1, service.fullyQualifiedName);
    const child = {
      ...named('container', 2, `${parent.fullyQualifiedName}`),
      parent: { id: parent.id, type: 'container' },
    };
    serveService('storageServices', service);
    const calls = serveAssets('/api/v1/containers', [parent, child]);
    await mountApp(
      `/connections/storageServices/${service.fullyQualifiedName}`,
      DefaultAppMode.AI
    );

    await expect.element(rowOf(parent), firstRender).toBeVisible();
    await expect.element(rowOf(child)).not.toBeInTheDocument();
    expect(calls.at(-1)?.searchParams.get('root')).toBe('true');
  });

  it('a dashboard service lists its data models, with their tags, under a Data Model tab', async () => {
    const service = makeDashboardService();
    const dataModel = {
      ...named('data_model', 1, service.fullyQualifiedName),
      tags: [
        {
          tagFQN: 'PersonalData.Personal',
          name: 'Personal',
          source: TagSource.Classification,
          labelType: LabelType.Manual,
          state: State.Confirmed,
        },
      ],
    };
    serveService('dashboardServices', service);
    serveEmptyLists(['/api/v1/dashboards']);
    const calls = serveAssets('/api/v1/dashboard/datamodels', [dataModel]);
    await mountApp(
      `/connections/dashboardServices/${service.fullyQualifiedName}`,
      DefaultAppMode.AI
    );

    const tab = page.getByRole('tab', { name: 'Data Models 1', exact: true });

    // Counted before the tab is opened, as its list loads only then.
    await expect.element(tab, firstRender).toBeVisible();

    await networkIdle();

    expect(calls).toHaveLength(0);

    await userEvent.click(tab);

    const row = rowOf(dataModel);

    await expect.element(row).toBeVisible();
    await expect.element(row).toHaveTextContent('Personal');
    expect(calls).toHaveLength(1);
  });

  describe('drive service', () => {
    const service = makeDriveService();
    const fqn = service.fullyQualifiedName;
    const directory = named('directory', 1, fqn);
    const files = [named('file', 1, fqn), named('file', 2, fqn)];
    const spreadsheet = named('spreadsheet', 1, fqn);

    const serveDrive = (driveService = service) => {
      serveService('driveServices', driveService);

      return {
        directories: serveAssets('/api/v1/drives/directories', [directory]),
        files: serveAssets('/api/v1/drives/files', files),
        spreadsheets: serveAssets('/api/v1/drives/spreadsheets', [spreadsheet]),
      };
    };

    it('lists its directories', async () => {
      const calls = serveDrive();
      await mountApp(`/connections/driveServices/${fqn}`, DefaultAppMode.AI);

      await expect.element(rowOf(directory), firstRender).toBeVisible();
      expect(calls.directories.at(-1)?.searchParams.get('root')).toBe('true');
    });

    it('lists its files and its spreadsheets under their own tabs', async () => {
      const calls = serveDrive();
      await mountApp(`/connections/driveServices/${fqn}`, DefaultAppMode.AI);

      // Each tab counts its own assets before any of their lists has loaded.
      for (const name of ['Directories 1', 'Files 2', 'Spreadsheets 1']) {
        await expect
          .element(page.getByRole('tab', { name, exact: true }), firstRender)
          .toBeVisible();
      }
      await networkIdle();

      expect(calls.files).toHaveLength(0);
      expect(calls.spreadsheets).toHaveLength(0);

      await userEvent.click(
        page.getByRole('tab', { name: 'Files 2', exact: true })
      );

      await expect.element(rowOf(files[0])).toBeVisible();
      await expect.element(rowOf(files[1])).toBeVisible();
      await expect.element(rowOf(spreadsheet)).not.toBeInTheDocument();

      await userEvent.click(
        page.getByRole('tab', { name: 'Spreadsheets 1', exact: true })
      );

      await expect.element(rowOf(spreadsheet)).toBeVisible();
      await expect.element(rowOf(files[0])).not.toBeInTheDocument();
    });

    it('keeps a long service name to one line, with the full name on hover', async () => {
      const longName = `pw-drive-service-with-a-name-far-too-long-for-the-header-${'x'.repeat(
        120
      )}`;
      serveDrive({
        ...service,
        name: longName,
        displayName: longName,
        fullyQualifiedName: longName,
      });
      await mountApp(
        `/connections/driveServices/${longName}`,
        DefaultAppMode.AI
      );

      const title = page.getByTestId('entity-header-display-name');

      await expect.element(title, firstRender).toHaveTextContent(longName);
      // The header actions stay in reach rather than being pushed off by the name.
      await expect
        .element(page.getByRole('button', { name: 'Settings' }))
        .toBeInViewport();

      const shown = title.element() as HTMLElement;

      expect(shown.scrollWidth).toBeGreaterThan(shown.clientWidth);

      // react-aria opens a hover tooltip only once the page has seen a pointer press, as it
      // has for any user who got here by clicking.
      await userEvent.click(
        page.getByRole('tab', { name: 'Files 2', exact: true })
      );
      await userEvent.hover(title);

      await expect
        .element(page.getByRole('tooltip'))
        .toHaveTextContent(longName);
    });
  });
});
