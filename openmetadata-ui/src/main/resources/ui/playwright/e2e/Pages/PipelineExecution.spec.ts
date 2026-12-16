/*
 *  Copyright 2024 Collate.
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
import { Page, Response } from '@playwright/test';
import { migratedTo } from '../../constant/migration';
import {
  EntityTypeEndpoint,
  ENTITY_PATH,
} from '../../support/entity/Entity.interface';
import { PipelineClass } from '../../support/entity/PipelineClass';
import { expect, test } from '../../support/fixtures/base';
import {
  clickIgnoringToasts,
  createNewPage,
  redirectToHomePage,
} from '../../utils/common';
import { waitForResponseWithStatus } from '../../utils/waitHelpers';

// use the admin user to login
test.use({ storageState: 'playwright/.auth/admin.json' });

test.describe('Pipeline Execution Tab', () => {
  let pipeline: PipelineClass;

  test.beforeAll('Setup pipeline with executions', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    pipeline = new PipelineClass();
    await pipeline.create(apiContext);

    const fqn = pipeline.entityResponseData?.fullyQualifiedName;
    const now = Date.now();

    const executions = [
      {
        executionId: 'exec_001',
        timestamp: now - 3000000,
        executionStatus: 'Successful',
        taskStatus: pipeline.children.map((task) => ({
          name: task.name,
          executionStatus: 'Successful',
          startTime: now - 3600000,
          endTime: now - 3000000,
        })),
      },
    ];

    for (const execution of executions) {
      await apiContext.put(`/api/v1/pipelines/${fqn}/status`, {
        data: execution,
      });
    }

    await afterAction();
  });

  test.afterAll('Delete the pipeline', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    await pipeline.delete(apiContext);
    await afterAction();
  });

  test(
    'Execution tab should display start time, end time, and duration columns',
    migratedTo.browser(
      'src/components/Pipeline/Execution/Execution.browser.test.tsx'
    ),
    async ({ page }) => {
      await test.step('Navigate to pipeline entity page', async () => {
        await redirectToHomePage(page);
        await pipeline.visitEntityPage(page);
      });

      await test.step('Navigate to Executions tab', async () => {
        await page.getByTestId('executions').click();
        await expect(page.getByTestId('execution-tab')).toBeVisible();
      });

      await test.step('Verify ListView displays timing columns', async () => {
        await expect(page.getByTestId('list-view-table')).toBeVisible();

        await expect(page.getByText('Start Time')).toBeVisible();
        await expect(page.getByText('End Time')).toBeVisible();
        await expect(page.getByText('Duration')).toBeVisible();
      });

      await test.step('Verify execution data rows are present', async () => {
        const tableRows = page.locator(
          '[data-testid="list-view-table"] tbody tr'
        );
        await expect(tableRows).toHaveCount(2);
      });

      await test.step('Verify duration is 10 minutes for both tasks', async () => {
        const snowflakeTaskDuration = page.getByTestId(
          'duration-snowflake_task'
        );
        const prestoTaskDuration = page.getByTestId('duration-presto_task');

        await expect(snowflakeTaskDuration).toHaveText('10m');
        await expect(prestoTaskDuration).toHaveText('10m');
      });
    }
  );

  test(
    'Tree view shows every task and its execution markers',
    migratedTo.browser(
      'src/components/Pipeline/Execution/Execution.browser.test.tsx'
    ),
    async ({ page }) => {
      await redirectToHomePage(page);
      await pipeline.visitEntityPage(page);
      await page.getByTestId('executions').click();
      await page
        .getByTestId('radio-switch')
        .getByText('Tree', { exact: true })
        .click();

      const trees = page.getByRole('treegrid', { name: 'Tasks', exact: true });
      await expect(trees).toHaveCount(2);
      const [rootTask] = pipeline.children;
      const labels = trees.filter({
        has: page.getByText(rootTask.name, { exact: true }),
      });
      const executions = trees.filter({
        has: page.locator('.execution-node-container'),
      });
      for (const task of pipeline.children) {
        await expect(
          labels.getByText(task.name, { exact: true })
        ).toBeVisible();
      }
      const markers = executions.locator('.execution-node-container');
      await expect(markers).toHaveCount(pipeline.children.length);
      for (const marker of await markers.all()) {
        await expect(marker).toBeVisible();
      }
    }
  );
});

test.describe('Pipeline Execution list paging', () => {
  const PAGE_SIZE = 15;
  const RUN_COUNT = 35;
  let pagedPipeline: PipelineClass;
  let failingTask: PipelineClass['children'][number];

  const statusPage = (page: Page, cursor: 'after' | 'before' | 'taskStatus') =>
    waitForResponseWithStatus(
      page,
      (response: Response) =>
        response.request().method() === 'GET' &&
        response.url().includes('/status?') &&
        response.url().includes(`${cursor}=`),
      200
    );

  const pageTimestamps = async (response: Response) =>
    ((await response.json()).data as Array<{ timestamp: number }>).map(
      (run) => run.timestamp
    );

  const rows = (page: Page) =>
    page.locator('[data-testid="list-view-table"] tbody tr');

  test.beforeAll('Seed more runs than one page holds', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    pagedPipeline = new PipelineClass();
    failingTask = pagedPipeline.children[pagedPipeline.children.length - 1];
    await pagedPipeline.create(apiContext);
    const now = Date.now();
    const runs = Array.from({ length: RUN_COUNT }, (_, index) => ({
      timestamp: now - (index + 1) * 3_600_000,
      executionStatus: index === 0 ? 'Failed' : 'Successful',
      taskStatus: pagedPipeline.children.map((task) => ({
        name: task.name,
        executionStatus:
          index === 0 && task.name === failingTask.name
            ? 'Failed'
            : 'Successful',
      })),
    }));

    const response = await apiContext.put(
      `/api/v1/pipelines/${encodeURIComponent(
        pagedPipeline.entityResponseData.fullyQualifiedName ?? ''
      )}/status/bulk`,
      { data: runs }
    );
    expect(response.ok()).toBe(true);

    await afterAction();
  });

  test.afterAll('Delete the seeded pipeline', async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    await pagedPipeline.delete(apiContext);
    await afterAction();
  });

  const openExecutions = async (page: Page) => {
    const firstPage = waitForResponseWithStatus(
      page,
      (response: Response) =>
        response.request().method() === 'GET' &&
        response.url().includes('/status?') &&
        response.url().includes(`limit=${PAGE_SIZE}`),
      200
    );
    await page.goto(
      `/${ENTITY_PATH[EntityTypeEndpoint.Pipeline]}/${encodeURIComponent(
        pagedPipeline.entityResponseData.fullyQualifiedName ?? ''
      )}/executions?pageSize=${PAGE_SIZE}`,
      { waitUntil: 'domcontentloaded' }
    );
    await firstPage;
  };

  test(
    'Pages through runs on the server and back',
    migratedTo.split(
      'src/components/Pipeline/Execution/Execution.browser.test.tsx',
      'PipelineResourceIT#list_pipelineStatuses_pagedByDefault_200_OK'
    ),
    async ({ page }) => {
      const pageIndicator = page.getByTestId('page-indicator');
      const previous = page.getByTestId('previous');
      const next = page.getByTestId('next');
      const taskCount = pagedPipeline.children.length;
      let secondPage: number[] = [];

      await test.step('First page holds one page of runs', async () => {
        await openExecutions(page);
        await expect(pageIndicator).toHaveText(/1 of 3/);
        await expect(rows(page)).toHaveCount(PAGE_SIZE * taskCount);
        await expect(previous).toBeDisabled();
        await expect(next).toBeEnabled();
      });

      await test.step('Next reads the following pages', async () => {
        const afterFirst = statusPage(page, 'after');
        await clickIgnoringToasts(next);
        secondPage = await pageTimestamps(await afterFirst);
        await expect(pageIndicator).toHaveText(/2 of 3/);

        const afterSecond = statusPage(page, 'after');
        await clickIgnoringToasts(next);
        await afterSecond;
        await expect(pageIndicator).toHaveText(/3 of 3/);
        await expect(rows(page)).toHaveCount(
          (RUN_COUNT - 2 * PAGE_SIZE) * taskCount
        );
        await expect(next).toBeDisabled();
      });

      await test.step('Previous returns to the second page', async () => {
        const before = statusPage(page, 'before');
        await clickIgnoringToasts(previous);
        expect(await pageTimestamps(await before)).toEqual(secondPage);
        await expect(pageIndicator).toHaveText(/2 of 3/);
        await expect(rows(page)).toHaveCount(PAGE_SIZE * taskCount);
      });
    }
  );

  test(
    'Status filter keeps only runs with a task in that status',
    migratedTo.split(
      'src/components/Pipeline/Execution/Execution.browser.test.tsx',
      'PipelineResourceIT#list_pipelineStatuses_byTaskStatus_200_OK'
    ),
    async ({ page }) => {
      await openExecutions(page);
      await expect(page.getByTestId('page-indicator')).toHaveText(/1 of 3/);

      await page.getByTestId('status-button').click();
      const filtered = statusPage(page, 'taskStatus');
      await page.getByRole('menuitemradio', { name: 'Failed' }).click();
      await filtered;

      await expect(page.getByTestId('status-button')).toHaveText('Failed');
      await expect(rows(page)).toHaveCount(1);
      await expect(
        page.getByTestId(`duration-${failingTask.name}`)
      ).toBeVisible();
      await expect(page.getByTestId('page-indicator')).toHaveText(/1 of 1/);
      await expect(page.getByTestId('next')).toBeDisabled();

      await test.step('A reload keeps the filter the URL carries', async () => {
        const reloaded = statusPage(page, 'taskStatus');
        await page.reload({ waitUntil: 'domcontentloaded' });
        await reloaded;

        await expect(page.getByTestId('status-button')).toHaveText('Failed');
        await expect(rows(page)).toHaveCount(1);
      });
    }
  );
});
