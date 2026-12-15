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
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { PAGE_SIZE_BASE } from '../../../constants/constants';
import { many, named } from '../../../test/browser/fixtures/entities';
import {
  encodeCursor,
  RecordedCall,
  serveList,
} from '../../../test/browser/fixtures/paging';
import { worker } from '../../../test/browser/msw';
import { networkIdle } from '../../../test/browser/network';
import { renderApp } from '../../../test/browser/renderWithApp';
import { scaled } from '../../../test/browser/timeouts';
import { formatDateTime } from '../../../utils/date-time/DateTimeUtils';

const PIPELINE_FQN = 'pw_airflow.pw_pipeline';
const ROUTE = `/pipeline/${PIPELINE_FQN}/executions`;
const STATUS_PATH = '/api/v1/pipelines/:fqn/status';
const NEWEST_RUN = Date.UTC(2026, 0, 1);

const runs = many(40, (i) => ({
  timestamp: NEWEST_RUN - i * 60_000,
  executionStatus: 'Successful',
  taskStatus: [
    {
      name: `pw_run_${String(i).padStart(2, '0')}`,
      executionStatus: 'Successful',
    },
  ],
}));
const runLabel = (run: (typeof runs)[number]) => run.taskStatus[0].name;

const servePipeline = () =>
  worker.use(
    http.get('/api/v1/pipelines/name/:fqn', () =>
      HttpResponse.json({
        ...named('pipeline', 1),
        name: 'pw_pipeline',
        fullyQualifiedName: PIPELINE_FQN,
        service: {
          id: '00000000-0000-4000-8000-0000000000d1',
          type: 'pipelineService',
          name: 'pw_airflow',
          fullyQualifiedName: 'pw_airflow',
        },
        serviceType: 'Airflow',
        tasks: [],
        owners: [],
        tags: [],
        domains: [],
        dataProducts: [],
        followers: [],
        version: 0.1,
      })
    )
  );

describe('Pipeline › Executions list', () => {
  const last = (calls: RecordedCall[]) => calls[calls.length - 1];
  const indicator = () => page.getByTestId('page-indicator');

  const openExecutions = async (query: Record<string, string>) => {
    servePipeline();
    const calls = serveList(STATUS_PATH, runs);
    await renderApp(`${ROUTE}?${new URLSearchParams(query)}`);

    return calls;
  };

  const openPageTwo = async () => {
    const calls = await openExecutions({
      pageSize: String(PAGE_SIZE_BASE),
      currentPage: '2',
      cursorType: 'after',
      cursorValue: encodeCursor(PAGE_SIZE_BASE),
    });

    await expect
      .element(page.getByText(runLabel(runs[PAGE_SIZE_BASE])), {
        timeout: scaled(60_000),
      })
      .toBeVisible();
    await expect.element(indicator()).toHaveTextContent(/2\s*of\s*3/);

    return calls;
  };

  test(
    'Next and Previous follow the server cursors, one read per page',
    async () => {
      const calls = await openExecutions({ pageSize: String(PAGE_SIZE_BASE) });
      const goTo = async (button: string, row: number) => {
        await networkIdle();
        const before = calls.length;
        await userEvent.click(page.getByTestId(button));

        await expect.element(page.getByText(runLabel(runs[row]))).toBeVisible();

        await networkIdle();

        expect(calls.length - before, 'reads per page change').toBe(1);

        return last(calls).searchParams;
      };

      await expect
        .element(page.getByText(runLabel(runs[0])), {
          timeout: scaled(60_000),
        })
        .toBeVisible();
      await expect.element(page.getByTestId('previous')).toBeDisabled();

      expect((await goTo('next', 15)).get('after')).toBe(encodeCursor(15));
      expect((await goTo('next', 30)).get('after')).toBe(encodeCursor(30));
      await expect.element(page.getByTestId('next')).toBeDisabled();
      expect((await goTo('previous', 15)).get('before')).toBe(encodeCursor(30));

      const firstPage = await goTo('previous', 0);

      expect(firstPage.get('before')).toBeNull();
      expect(firstPage.get('after')).toBeNull();
      await expect.element(indicator()).toHaveTextContent(/1\s*of\s*3/);
    },
    scaled(90_000)
  );

  const expectFirstPageRead = async (
    calls: RecordedCall[],
    param: string,
    value: string
  ) => {
    await expect.poll(() => last(calls).searchParams.get(param)).toBe(value);

    expect(last(calls).searchParams.get('after')).toBeNull();
    expect(last(calls).searchParams.get('before')).toBeNull();
    await expect.element(page.getByTestId('previous')).toBeDisabled();
    await expect.element(indicator()).toHaveTextContent(/1\s*of/);
    expect(new URL(location.href).searchParams.get('cursorValue')).toBeNull();

    await networkIdle();
  };

  test(
    'a task search returns to the first page and asks the server',
    async () => {
      const calls = await openPageTwo();

      await userEvent.fill(page.getByTestId('searchbar'), 'pw_run');

      await expectFirstPageRead(calls, 'search', 'pw_run');

      expect(new URL(location.href).searchParams.get('search')).toBe('pw_run');
    },
    scaled(90_000)
  );

  test(
    'a status filter returns to the first page and asks the server',
    async () => {
      const calls = await openPageTwo();

      await userEvent.click(page.getByTestId('status-button'));
      await userEvent.click(
        page.getByRole('menuitemradio', { name: 'Failed' })
      );

      await expectFirstPageRead(calls, 'taskStatus', 'Failed');

      expect(new URL(location.href).searchParams.get('taskStatus')).toBe(
        'Failed'
      );
    },
    scaled(90_000)
  );

  test(
    'a page size change returns to the first page',
    async () => {
      const calls = await openPageTwo();

      await userEvent.click(page.getByTestId('page-size-selection-dropdown'));
      await userEvent.click(page.getByRole('menuitem', { name: '25 / Page' }));

      await expectFirstPageRead(calls, 'limit', '25');

      await expect.element(page.getByText(runLabel(runs[24]))).toBeVisible();
    },
    scaled(90_000)
  );

  test(
    'Date and Time shows when a backfill ran, not its logical date',
    async () => {
      const logicalDate = Date.UTC(2025, 0, 1);
      const startedAt = Date.UTC(2026, 0, 1, 9, 30);
      servePipeline();
      serveList(STATUS_PATH, [
        {
          timestamp: logicalDate,
          startTime: startedAt,
          executionStatus: 'Failed',
          taskStatus: [{ name: 'pw_backfill', executionStatus: 'Failed' }],
        },
      ]);
      await renderApp(ROUTE);

      const row = page.getByRole('row').filter({ hasText: 'pw_backfill' });

      await expect
        .element(row, { timeout: scaled(60_000) })
        .toHaveTextContent(formatDateTime(startedAt));
      await expect
        .element(row)
        .not.toHaveTextContent(formatDateTime(logicalDate));
    },
    scaled(90_000)
  );
});
