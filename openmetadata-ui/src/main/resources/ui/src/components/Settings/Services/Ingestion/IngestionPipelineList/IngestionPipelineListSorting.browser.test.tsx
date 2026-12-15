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
 * The agents list's Name column, from
 * playwright/e2e/Features/IngestionListNameSorting.spec.ts (collate#3919). The
 * column shows `displayName || name`, so it hands the order to the server
 * (`sortField=displayName`) and renders the rows as they come back. Whether the
 * server orders them correctly is IngestionPipelineSortIT's contract.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import { SORT_ORDER } from '../../../../../enums/common.enum';
import {
  IngestionPipeline,
  PipelineType,
} from '../../../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { many, uid } from '../../../../../test/browser/fixtures/entities';
import { worker } from '../../../../../test/browser/msw';
import { networkIdle } from '../../../../../test/browser/network';
import {
  currentUrl,
  renderApp,
} from '../../../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../../../test/browser/timeouts';

const PAGE_SIZE = 15;
const COUNT = PAGE_SIZE + 2;

// `name` ascending is the reverse of `displayName` ascending, so a listing
// sorted on `name` is told apart from one sorted on what the cell shows.
const PIPELINES = many(
  COUNT,
  (i): IngestionPipeline => ({
    id: uid('agent', i),
    name: `pw-agent-${String(COUNT - i).padStart(2, '0')}`,
    displayName: `sort-probe-${String(i).padStart(2, '0')}`,
    fullyQualifiedName: `pw_service.pw-agent-${i}`,
    pipelineType: PipelineType.Metadata,
    sourceConfig: { config: {} },
    airflowConfig: {},
    enabled: true,
    deployed: true,
    owners: [],
  })
);
const label = (pipeline: IngestionPipeline) =>
  pipeline.displayName || pipeline.name;
const byName = (a: IngestionPipeline, b: IngestionPipeline) =>
  a.name.localeCompare(b.name);
const byLabel = (a: IngestionPipeline, b: IngestionPipeline) =>
  label(a).localeCompare(label(b));

/**
 * Serves the list as the endpoint does: name order unless asked to sort, and
 * `before`/`after` cursors around the page (offsets here, opaque on the server).
 */
const servePipelines = () => {
  const listings: { url: URL; labels: string[] }[] = [];
  worker.use(
    http.get('/api/v1/services/ingestionPipelines', ({ request }) => {
      const url = new URL(request.url);
      const params = url.searchParams;
      const sorted = [...PIPELINES].sort(
        params.get('sortField') === 'displayName' ? byLabel : byName
      );
      if (params.get('sortOrder') === SORT_ORDER.DESC) {
        sorted.reverse();
      }
      const limit = Number(params.get('limit') ?? PAGE_SIZE);
      const before = params.get('before');
      const start = before
        ? Math.max(Number(before) - limit, 0)
        : Number(params.get('after') ?? 0);
      const end = start + limit;
      const data = sorted.slice(start, end);
      listings.push({ url, labels: data.map(label) });

      return HttpResponse.json({
        data,
        paging: {
          total: COUNT,
          ...(start > 0 && { before: String(start) }),
          ...(end < COUNT && { after: String(end) }),
        },
      });
    }),
    http.get('/api/v1/services/ingestionPipelines/status', () =>
      HttpResponse.json({ code: 200, platform: 'airflow' })
    )
  );

  return listings;
};

const rowLabels = () =>
  page
    .getByTestId('pipeline-name')
    .elements()
    .map((cell) => cell.textContent?.trim());
const nameHeader = () =>
  page.getByRole('columnheader', { name: 'Name' }).first();
const lastListing = (listings: { url: URL; labels: string[] }[]) =>
  listings[listings.length - 1];

const open = async (url: string) => {
  const listings = servePipelines();
  await renderApp(url);

  await expect
    .element(page.getByTestId('pipeline-name').first(), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  await networkIdle();

  return listings;
};

describe('Agents list › Name column sorting', suiteTimeout(150_000), () => {
  test('sorts on the shown name by asking the server, in both directions', async () => {
    const listings = await open('/settings/services/databases?tab=pipelines');

    for (const order of [SORT_ORDER.ASC, SORT_ORDER.DESC]) {
      const before = listings.length;
      await userEvent.click(nameHeader());

      await expect.poll(() => listings.length).toBeGreaterThan(before);

      const { url, labels } = lastListing(listings);

      expect(url.searchParams.get('sortField')).toBe('displayName');
      expect(url.searchParams.get('sortOrder')).toBe(order);

      await expect.poll(rowLabels).toEqual(labels);
    }

    expect(rowLabels()[0]).toBe([...PIPELINES].sort(byLabel).map(label).at(-1));
  });

  test('keeps a sorted second page across a reload', async () => {
    const listings = await open(
      `/settings/services/databases?tab=pipelines&pageSize=${PAGE_SIZE}`
    );
    await userEvent.click(nameHeader());

    await expect
      .poll(() => lastListing(listings).url.searchParams.get('sortOrder'))
      .toBe(SORT_ORDER.ASC);

    await networkIdle();
    await userEvent.click(page.getByTestId('next'));

    await expect
      .poll(() => lastListing(listings).url.searchParams.get('after'))
      .toBe(String(PAGE_SIZE));

    const secondPage = lastListing(listings).labels;

    await expect.poll(rowLabels).toEqual(secondPage);

    const url = currentUrl();
    await cleanup();
    const reloaded = await open(url);
    const { url: replayed } = lastListing(reloaded);

    // Replaying a sorted cursor down the name-ordered listing used to come
    // back empty under a "page 2" paginator.
    expect(replayed.searchParams.get('sortField')).toBe('displayName');
    expect(replayed.searchParams.get('sortOrder')).toBe(SORT_ORDER.ASC);
    expect(replayed.searchParams.get('after')).toBe(String(PAGE_SIZE));
    await expect.poll(rowLabels).toEqual(secondPage);
    await expect.element(page.getByTestId('previous')).toBeEnabled();
  });
});
