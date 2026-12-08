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
import { expect } from '@playwright/test';
import { Table } from '../../../src/generated/entity/data/table';
import { TableClass } from '../../support/entity/TableClass';
import { DatabaseServiceClass } from '../../support/entity/service/DatabaseServiceClass';
import { okJson } from '../../utils/apiResponse';
import {
  getApiContext,
  getWorkerAdminAPIContext,
  redirectToHomePage,
} from '../../utils/common';
import { updateDescription } from '../../utils/entity';
import { test as base } from '../fixtures/pages';

const CREATED_TIMESTAMP = Date.parse('2021-01-01T23:45:12.345Z');
const UPDATED_TIMESTAMP = Date.parse('2021-02-02T00:10:34.567Z');
const PLACEHOLDER_TIMESTAMP = -62135596800000;
const ACCESSED_TIMESTAMP = Date.parse('2023-09-18T17:58:20Z');

const test = base.extend<{ sourceTable: TableClass }>({
  sourceTable: async ({ page }, use) => {
    const { apiContext, afterAction } = await getApiContext(page);
    const service = new DatabaseServiceClass(undefined, {
      serviceType: 'Snowflake',
      connection: {
        config: {
          type: 'Snowflake',
          account: 'local-fixture',
          username: 'fixture',
          warehouse: 'fixture',
          password: 'fixture',
        },
      },
    });
    const table = new TableClass({ service });

    try {
      await service.create(apiContext);
      await table.create(apiContext);
      await use(table);
    } finally {
      try {
        if (service.isCreated()) {
          await service.delete(apiContext);
        }
      } finally {
        await afterAction();
      }
    }
  },
  page: async ({ adminPage, browser }, use) => {
    const context = await browser.newContext({
      storageState: await adminPage.context().storageState({ indexedDB: true }),
      timezoneId: 'Asia/Kolkata',
      locale: 'en-US',
      viewport: { width: 1920, height: 1080 },
    });

    try {
      const page = await context.newPage();
      await redirectToHomePage(page);
      await use(page);
    } finally {
      await context.close();
    }
  },
});

test.describe(
  'Table source lifecycle in the entity header',
  { tag: ['@Pages', '@Discovery', '@Observability'] },
  () => {
    test('keeps source times separate from catalog edits and profiler execution', async ({
      page,
      sourceTable,
    }) => {
      test.slow();
      const apiContext = await getWorkerAdminAPIContext();
      const tableId = sourceTable.entityResponseData.id;
      const lifeCycle = {
        created: { timestamp: CREATED_TIMESTAMP },
        updated: { timestamp: UPDATED_TIMESTAMP },
      };

      await test.step('Show persisted source times in the browser timezone', async () => {
        await sourceTable.patch({
          apiContext,
          patchData: [{ op: 'add', path: '/lifeCycle', value: lifeCycle }],
        });
        await sourceTable.visitEntityPage(page);

        await expect(page.getByTestId('table-created-time-label')).toHaveText(
          'Created at source'
        );
        await expect(page.getByTestId('source-updated-at-label')).toHaveText(
          'Updated at source'
        );
        await expect(page.getByTestId('table-created-time')).toHaveText(
          'Jan 02, 2021, 05:15 AM'
        );

        // React Aria determines pointer modality on movement before entering a tooltip trigger.
        await page.mouse.move(1, 1);
        await page.getByTestId('table-created-time').hover();
        await expect(page.getByRole('tooltip')).toContainText(
          'Jan 02, 2021, 05:15 AM (UTC+05:30)'
        );
        await page.mouse.move(0, 0);
        await expect(page.getByRole('tooltip')).not.toBeVisible();
        await page.getByTestId('source-updated-at').hover();
        await expect(page.getByRole('tooltip')).toContainText(
          'Feb 02, 2021, 05:40 AM (UTC+05:30)'
        );
        await page.mouse.move(0, 0);
        await expect(page.getByRole('tooltip')).not.toBeVisible();
        await expect(
          page.getByTestId('source-updated-at-help')
        ).toHaveAccessibleName('Updated at source');
        await page.getByTestId('source-updated-at-help').hover();
        await expect(page.getByRole('tooltip')).toContainText(
          /committed.*row/i
        );
        await expect(page.getByRole('tooltip')).toContainText(/same.*value/i);
        await page.mouse.move(0, 0);
        await expect(page.getByRole('tooltip')).not.toBeVisible();
      });

      const createdText = await page
        .getByTestId('table-created-time')
        .innerText();
      const updatedText = await page
        .getByTestId('source-updated-at')
        .innerText();

      await test.step('Editing the catalog description preserves the source times', async () => {
        await updateDescription(
          page,
          'Catalog documentation changed without writing to Snowflake.'
        );
        await page.reload();

        await expect(page.getByTestId('table-created-time')).toHaveText(
          createdText
        );
        await expect(page.getByTestId('source-updated-at')).toHaveText(
          updatedText
        );
      });

      await test.step('Writing a profile preserves the source times after reload', async () => {
        const profileTimestamp = Date.now();
        const profileResponse = await apiContext.put(
          `/api/v1/tables/${tableId}/tableProfile`,
          {
            data: {
              tableProfile: {
                timestamp: profileTimestamp,
                createDateTime: '2020-06-01T12:00:00.000Z',
                columnCount: sourceTable.entity.columns.length,
                rowCount: 7,
              },
              systemProfile: [
                {
                  timestamp: profileTimestamp - 60_000,
                  operation: 'UPDATE',
                  rowsAffected: 2,
                },
              ],
            },
          }
        );
        expect(profileResponse.status(), await profileResponse.text()).toBe(
          200
        );

        const stored = await okJson<Table>(
          await apiContext.get(`/api/v1/tables/${tableId}?fields=lifeCycle`),
          'Read table after catalog and profiler writes'
        );
        expect(stored.lifeCycle).toEqual(lifeCycle);
        expect(stored.createdAt).not.toBe(CREATED_TIMESTAMP);
        expect(stored.updatedAt).toBeGreaterThan(UPDATED_TIMESTAMP);
        const profiled = await okJson<Table>(
          await apiContext.get(
            `/api/v1/tables/${encodeURIComponent(
              sourceTable.entityResponseData.fullyQualifiedName
            )}/tableProfile/latest`
          ),
          'Read persisted profile'
        );
        expect(profiled.profile?.timestamp).toBe(profileTimestamp);
        expect(profiled.profile?.rowCount).toBe(7);

        await page.reload();
        await expect(page.getByTestId('table-created-time')).toHaveText(
          createdText
        );
        await expect(page.getByTestId('source-updated-at')).toHaveText(
          updatedText
        );
        await page.mouse.move(1, 1);
        await page.getByTestId('source-updated-at').hover();
        await expect(page.getByRole('tooltip')).toContainText(
          'Feb 02, 2021, 05:40 AM (UTC+05:30)'
        );
      });
    });

    test('shows unavailable source times without falling back to catalog or profile times', async ({
      page,
      sourceTable,
    }) => {
      const apiContext = await getWorkerAdminAPIContext();
      const response = await apiContext.put(
        `/api/v1/tables/${sourceTable.entityResponseData.id}/tableProfile`,
        {
          data: {
            tableProfile: {
              timestamp: Date.now(),
              rowCount: 3,
              columnCount: sourceTable.entity.columns.length,
            },
          },
        }
      );
      expect(response.status(), await response.text()).toBe(200);

      await sourceTable.visitEntityPage(page);
      await expect(page.getByTestId('table-created-time')).toHaveText(
        'Unavailable'
      );
      await expect(page.getByTestId('source-updated-at')).toHaveText(
        'Unavailable'
      );
      await page.mouse.move(1, 1);
      await page.getByTestId('source-updated-at-help').hover();
      await expect(page.getByRole('tooltip')).toContainText(/history/i);
      await expect(page.getByRole('tooltip')).toContainText(/unavailable/i);
    });

    test('drops the year-0001 placeholder and keeps other reported lifecycle times', async ({
      page,
      sourceTable,
    }) => {
      const apiContext = await getWorkerAdminAPIContext();
      await sourceTable.patch({
        apiContext,
        patchData: [
          {
            op: 'add',
            path: '/lifeCycle',
            value: {
              created: { timestamp: PLACEHOLDER_TIMESTAMP },
              accessed: { timestamp: ACCESSED_TIMESTAMP },
            },
          },
        ],
      });
      const stored = await okJson<Table>(
        await apiContext.get(
          `/api/v1/tables/${sourceTable.entityResponseData.id}?fields=lifeCycle`
        ),
        'Read normalized source timestamps'
      );

      expect(stored.lifeCycle?.created).toBeUndefined();
      expect(stored.lifeCycle?.accessed?.timestamp).toBe(ACCESSED_TIMESTAMP);

      await sourceTable.visitEntityPage(page);
      await expect(page.getByTestId('table-created-time')).toHaveText(
        'Unavailable'
      );
      await expect(page.getByTestId('source-updated-at')).toHaveText(
        'Unavailable'
      );
    });
  }
);
