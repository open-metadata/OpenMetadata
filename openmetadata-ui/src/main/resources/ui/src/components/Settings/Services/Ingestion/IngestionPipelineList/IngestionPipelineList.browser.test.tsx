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
 * The Data Observability pipelines list sorts by name on the server: the Name
 * header asks for `sortField=displayName` and the order, and shows the rows in
 * the order the server returns them. Replaces the Data Observability test of
 * Features/TableSorting.spec.ts; the server's ordering is pinned by
 * IngestionPipelineSortIT.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  IngestionPipeline,
  PipelineType,
} from '../../../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { many, uid } from '../../../../../test/browser/fixtures/entities';
import { EMPTY_LIST, worker } from '../../../../../test/browser/msw';
import { renderApp } from '../../../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../../../test/browser/timeouts';

const ROUTE = '/settings/services/dataObservability?tab=pipelines';

// Served unsorted, so the default listing differs from either sort order.
const NAMES = ['pw-suite-b', 'pw-suite-c', 'pw-suite-a'];
const PIPELINES = many(
  NAMES.length,
  (i): IngestionPipeline => ({
    id: uid('dqpipe00', i),
    name: NAMES[i - 1],
    displayName: NAMES[i - 1],
    fullyQualifiedName: `pw_suite_${i}.${NAMES[i - 1]}`,
    pipelineType: PipelineType.TestSuite,
    sourceConfig: { config: {} },
    airflowConfig: {},
    enabled: true,
    deployed: true,
    owners: [],
  })
);

/** Orders by display name when asked, the way the listing endpoint does. */
const servePipelines = () => {
  const requests: URL[] = [];
  worker.use(
    http.get('/api/v1/services/ingestionPipelines', ({ request }) => {
      const url = new URL(request.url);
      requests.push(url);
      const order = url.searchParams.get('sortOrder');
      const data =
        url.searchParams.get('sortField') === 'displayName' && order
          ? [...PIPELINES].sort(
              (a, b) =>
                (order === 'desc' ? -1 : 1) *
                (a.displayName ?? '').localeCompare(b.displayName ?? '')
            )
          : PIPELINES;

      return HttpResponse.json({ data, paging: { total: data.length } });
    }),
    http.get('/api/v1/services/ingestionPipelines/status', () =>
      HttpResponse.json({ code: 200, platform: 'airflow' })
    ),
    http.get('/api/v1/governance/workflowInstances', () =>
      HttpResponse.json(EMPTY_LIST)
    )
  );

  return requests;
};

const shownNames = () =>
  Array.from(document.querySelectorAll('tbody tr[data-row-key]')).map((row) =>
    NAMES.find((name) => row.textContent?.includes(name))
  );

describe('Data Observability pipelines', suiteTimeout(120_000), () => {
  test('sorting by Name asks the server for each order and shows its rows', async () => {
    const requests = servePipelines();
    await renderApp(ROUTE);
    const header = page.getByRole('columnheader', { name: /^Name/ });
    const sortSent = () => {
      const params = requests.at(-1)?.searchParams;

      return `${params?.get('sortField')}|${params?.get('sortOrder')}`;
    };

    await expect
      .element(page.getByText(NAMES[0]), { timeout: scaled(60_000) })
      .toBeVisible();
    await expect.poll(shownNames).toEqual(NAMES);
    expect(sortSent()).toBe('null|null');

    await userEvent.click(header);

    await expect.poll(sortSent).toBe('displayName|asc');
    await expect
      .poll(shownNames)
      .toEqual(['pw-suite-a', 'pw-suite-b', 'pw-suite-c']);
    expect(new URL(location.href).searchParams.get('sortOrder')).toBe('asc');

    await userEvent.click(header);

    await expect.poll(sortSent).toBe('displayName|desc');
    await expect
      .poll(shownNames)
      .toEqual(['pw-suite-c', 'pw-suite-b', 'pw-suite-a']);

    await userEvent.click(header);

    await expect.poll(sortSent).toBe('null|null');
    await expect.poll(shownNames).toEqual(NAMES);
  });
});
