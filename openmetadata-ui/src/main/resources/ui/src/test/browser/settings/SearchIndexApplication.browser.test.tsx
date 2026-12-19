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
 * playwright/e2e/Pages/SearchIndexApplication.spec.ts: the classic
 * Settings › Applications pages for Search Indexing. Its schedule tab shows
 * the last run and its config, the schedule saves a timezone and then goes
 * back to on demand, the configuration form saves the picked entities and
 * language, the app uninstalls and installs again from the marketplace, and
 * Run now triggers it. The server's side: a run scoped to tables with its own
 * batch size succeeds (TestSuiteReindexIT#reindexScopedToTablesWithBatchSizeSucceeds,
 * the spec's split tag), a full run succeeds
 * (SearchIndexingFieldsParityIT#allEntityTypesReindexWithoutFieldValidationFailures)
 * and a PATCHed schedule timezone is stored (AppsResourceIT).
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  App,
  ScheduleTimeline,
} from '../../../generated/entity/applications/app';
import { pickOption } from '../advanced-search/queryBuilder';
import { pickSuggestion } from '../data-contracts/dataContract';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';
import { closeToastsAfterEach, renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';
import {
  dataRetentionApp,
  DATA_RETENTION_DEFINITION,
  serveApps,
} from './applications';

closeToastsAfterEach();

const APP = 'SearchIndexingApplication';
const CARD = 'search-indexing-application-card';

/** The marketplace definition the server seeds for Search Indexing. */
const SEARCH_INDEXING_DEFINITION = {
  ...DATA_RETENTION_DEFINITION,
  id: 'definition-search-indexing',
  name: APP,
  fullyQualifiedName: APP,
  displayName: 'Search Indexing',
  description:
    'OpenMetadata connects with Elastic/Open Search to provide search feature for Data Assets.',
  appScreenshots: ['SearchIndexPic1'],
  className: 'org.openmetadata.service.apps.bundles.searchIndex.SearchIndexApp',
  supportsInterrupt: true,
  appConfiguration: {
    entities: ['all'],
    batchSize: '100',
    searchIndexMappingLanguage: 'EN',
  },
};

/** The app as the server seeds it: every entity, English, Sundays at 00:30. */
const searchIndexingApp = (): App => ({
  ...dataRetentionApp(),
  ...(SEARCH_INDEXING_DEFINITION as unknown as App),
  id: 'app-search-indexing',
  appConfiguration: {
    entities: ['all'],
    batchSize: 100,
    searchIndexMappingLanguage: 'EN',
    autoTune: false,
  } as unknown as App['appConfiguration'],
  appSchedule: {
    scheduleTimeline: ScheduleTimeline.Custom,
    cronExpression: '30 0 * * 0',
  },
});

/**
 * `GET /apps/name/SearchIndexingApplication/status`: one successful run with
 * the config it ran with. Records each request's query.
 */
const serveLastRun = () => {
  const requests: URLSearchParams[] = [];
  const startedAt = Date.now() - 10 * 60_000;
  worker.use(
    http.get(`/api/v1/apps/name/${APP}/status`, ({ request }) => {
      requests.push(new URL(request.url).searchParams);

      return HttpResponse.json({
        data: [
          {
            appId: 'app-search-indexing',
            appName: APP,
            runType: 'OnDemand',
            status: 'success',
            timestamp: startedAt,
            startTime: startedAt,
            endTime: startedAt + 60_000,
            executionTime: 60_000,
            config: { entities: ['all'], batchSize: 100 },
          },
        ],
        paging: { total: 1 },
      });
    })
  );

  return requests;
};

/** `POST /apps/trigger/{name}`, counting the requests. */
const serveTrigger = () => {
  const triggers: string[] = [];
  worker.use(
    http.post('/api/v1/apps/trigger/:name', ({ params }) => {
      triggers.push(String(params.name));

      return HttpResponse.json({});
    })
  );

  return triggers;
};

const toast = (text: string) =>
  expect.element(page.getByText(text).first()).toBeVisible();

const card = () => page.getByTestId(CARD);

const openApplications = async () => {
  await renderWithToasts('/settings/apps');

  await expect.element(card(), { timeout: scaled(60_000) }).toBeVisible();
};

const openDetails = async () => {
  await userEvent.click(card().getByTestId('config-btn'));

  await expect
    .element(page.getByTestId('app-run-history-table'), {
      timeout: scaled(30_000),
    })
    .toBeVisible();
};

const scheduleModal = () => page.getByTestId('update-schedule-modal');

const saveSchedule = () =>
  userEvent.click(scheduleModal().getByTestId('deploy-button'));

describe(
  'Settings › Applications › Search Indexing',
  suiteTimeout(240_000),
  () => {
    let server: ReturnType<typeof serveApps>;
    let statusRequests: URLSearchParams[];

    beforeEach(() => {
      server = serveApps([searchIndexingApp()], [SEARCH_INDEXING_DEFINITION]);
      statusRequests = serveLastRun();
      worker.use(
        http.get('/api/v1/search/entityTypes', () =>
          HttpResponse.json(['table', 'tableColumn', 'topic', 'dashboard'])
        ),
        // The marketplace page reads the signed-in admin.
        http.get('/api/v1/users/name/:name', () =>
          HttpResponse.json(ADMIN_USER)
        )
      );
    });

    test('shows the last run and the config it ran with', async () => {
      await openApplications();
      await openDetails();

      await expect
        .element(page.getByTestId('pipeline-status'))
        .toHaveTextContent('Success');
      expect(statusRequests.at(-1)?.get('offset')).toBe('0');
      expect(statusRequests.at(-1)?.get('limit')).toBe('1');

      await userEvent.click(page.getByTestId('app-historical-config'));
      const configDialog = page.getByTestId('edit-table-type-property-modal');

      await expect
        .element(configDialog)
        .toHaveTextContent('Search Indexing Configuration');

      await userEvent.click(page.getByTestId('app-run-config-close'));

      await expect.element(configDialog).not.toBeInTheDocument();
    });

    test('schedules the app in a timezone, then back to on demand', async () => {
      await openApplications();
      await openDetails();
      await userEvent.click(page.getByTestId('edit-button'));
      await userEvent.click(page.getByTestId('schedular-schedule'));

      await expect.element(page.getByTestId('cron-container')).toBeVisible();

      await pickOption(page.getByTestId('timezone-select'), 'Asia/Tokyo', {
        leave: () =>
          scheduleModal().getByText('Schedule', { exact: true }).first(),
      });
      await saveSchedule();

      await expect.poll(() => server.patches).toHaveLength(1);

      expect(server.patches[0]).toContainEqual(
        expect.objectContaining({
          path: '/appSchedule/timezone',
          value: 'Asia/Tokyo',
        })
      );

      await toast('Schedule saved successfully');

      // The zone reads as its offset on the schedule interval; Tokyo has no
      // daylight saving, so it is always +09:00.
      await expect
        .element(page.getByTestId('cron-string'))
        .toHaveTextContent(/\(UTC\+09:00\)$/);

      await userEvent.click(page.getByTestId('edit-button'));
      await userEvent.click(page.getByTestId('schedular-on-demand'));

      await expect
        .element(page.getByTestId('cron-container'))
        .not.toBeInTheDocument();

      await saveSchedule();

      await expect.poll(() => server.patches).toHaveLength(2);

      expect(server.apps[0].appSchedule).toMatchObject({
        scheduleTimeline: ScheduleTimeline.None,
      });
      expect(server.apps[0].appSchedule).not.toHaveProperty('cronExpression');

      await expect
        .element(page.getByTestId('schedule-type'))
        .toHaveTextContent('None');
    });

    test('saves the configuration with Table in place of All and Japanese mappings', async () => {
      await openApplications();
      await openDetails();
      await userEvent.click(page.getByRole('tab', { name: 'Configuration' }));

      await expect
        .element(page.getByTestId('service-requirements'), {
          timeout: scaled(30_000),
        })
        .toHaveTextContent('Search Indexing Application');
      await expect.element(page.getByText('Auto Tune').first()).toBeVisible();

      await userEvent.fill(page.getByCSS('[id="root/batchSize"]'), '200');

      const entities = page.getByTestId('enum-multi-select-root/entities');
      // Waits for the filtered list: the unfiltered one is replaced under the click.
      await pickSuggestion(entities, 'Table');

      await expect
        .element(entities.getByText('Table', { exact: true }))
        .toBeVisible();
      await expect
        .element(entities.getByText('All', { exact: true }))
        .not.toBeInTheDocument();

      await userEvent.keyboard('{Escape}');

      await expect.element(page.getByRole('listbox')).not.toBeInTheDocument();

      const language = page.getByTestId(
        'select-widget-root/searchIndexMappingLanguage'
      );
      await userEvent.click(language.getByRole('button'));
      await userEvent.click(page.getByTestId('select-option-JP'));

      await expect.element(language).toHaveTextContent('JP');

      await userEvent.click(page.getByTestId('submit-btn'));

      await expect.poll(() => server.configures).toHaveLength(1);

      expect(server.configures[0]).toMatchObject({
        batchSize: 200,
        entities: ['table'],
        searchIndexMappingLanguage: 'JP',
      });
      expect(server.apps[0].appConfiguration).toMatchObject({
        batchSize: 200,
        entities: ['table'],
        searchIndexMappingLanguage: 'JP',
      });

      await toast('Configuration saved successfully');
    });

    test('uninstalls the app and installs it again from the marketplace', async () => {
      await openApplications();
      await openDetails();
      await userEvent.click(page.getByTestId('manage-button'));
      await userEvent.click(page.getByTestId('uninstall-button-title'));
      await userEvent.click(page.getByTestId('save-button'));

      await toast('Application uninstalled successfully');

      expect(server.deletes).toEqual([{ name: APP, hardDelete: 'true' }]);

      await expect
        .element(page.getByTestId('add-application'), {
          timeout: scaled(30_000),
        })
        .toBeVisible();
      await expect.element(card()).not.toBeInTheDocument();

      await userEvent.click(page.getByTestId('add-application'));
      await userEvent.click(card().getByTestId('config-btn'), {
        timeout: scaled(30_000),
      });
      await userEvent.click(page.getByTestId('install-application'));
      await userEvent.click(page.getByTestId('save-button'));
      await userEvent.click(page.getByTestId('submit-btn'), {
        timeout: scaled(30_000),
      });
      await userEvent.click(page.getByTestId('schedular-on-demand'));

      await expect
        .element(page.getByTestId('cron-container'))
        .not.toBeInTheDocument();

      await userEvent.click(page.getByTestId('deploy-button'));

      await expect.poll(() => server.installs).toHaveLength(1);

      expect(server.installs[0]).toMatchObject({
        name: APP,
        appConfiguration: { entities: ['all'] },
        appSchedule: { scheduleTimeline: ScheduleTimeline.None },
      });

      await toast('Application installed successfully');

      await expect.element(card(), { timeout: scaled(30_000) }).toBeVisible();
    });

    test('Run now triggers the app', async () => {
      const triggers = serveTrigger();
      await openApplications();
      await openDetails();
      await userEvent.click(page.getByTestId('run-now-button'));

      await toast('Application triggered successfully');

      expect(triggers).toEqual([APP]);
    });
  }
);
