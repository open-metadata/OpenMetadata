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
 * A glossary term's Assets tab, ported from
 * playwright/e2e/Features/Glossary/GlossaryAssets.spec.ts: adding assets from
 * the Add Assets dialog, the summary panel a card opens, searching the tab,
 * and removing one asset or a bulk selection. The fake keeps which assets
 * carry the term, the way the bulk add / remove endpoints do, and answers the
 * tab's search (assets with the term) and the dialog's (assets without it)
 * from that. That the server applies the writes is the Java ITs' job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { AddGlossaryToAssetsRequest } from '../../../generated/api/addGlossaryToAssetsRequest';
import { Status } from '../../../generated/type/bulkOperationResult';
import { makePipeline, makeTopic } from '../fixtures/dataAssets';
import { uid } from '../fixtures/entities';
import { serveEntity } from '../fixtures/entityPage';
import { makeTable } from '../fixtures/table';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { glossaryOf, serveGlossaryPage } from './glossaryPage';

const GLOSSARY = glossaryOf('PW_Asset_Ops', 72);
const TERM_FQN = `${GLOSSARY.fullyQualifiedName}.PW_Asset_Term`;

interface Asset {
  id: string;
  name: string;
  fullyQualifiedName?: string;
  entityType: string;
}

const TOPIC = { ...makeTopic(), entityType: 'topic' };
const TOPIC_2 = {
  ...makeTopic(),
  id: uid('6d1e0c00', 2),
  name: 'pw_topic_shipments',
  fullyQualifiedName: 'pw_messaging_service.pw_topic_shipments',
  entityType: 'topic',
};
const PIPELINE = { ...makePipeline(), entityType: 'pipeline' };

type Write = { action: string; body: AddGlossaryToAssetsRequest };

/**
 * The term's page over `assets`, the ids in `linked` carrying the term. The
 * tab searches `index=all`, the dialog `index=dataAsset`; both match `q`
 * by name, and the dialog's exact-name filter (`name.keyword`) by whole
 * name, ignoring case. Returns the bulk writes and the tab's searches.
 */
// The term page asks for its asset count 500ms after it loads (to let a
// rename reach the index), and the new count makes the tab search again,
// briefly swapping its list for a loader. Nothing may be clicked before then.
let countSearches = 0;

const serveTermAssets = (assets: Asset[], linked: string[] = []) => {
  countSearches = 0;
  serveGlossaryPage([
    { glossary: GLOSSARY, terms: [{ name: 'PW_Asset_Term' }] },
  ]);
  const withTerm = new Set(linked);
  const writes: Write[] = [];
  const tabSearches: URLSearchParams[] = [];
  const pickerFilters: string[] = [];

  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      const index = params.get('index');
      if (!['all', 'dataAsset'].includes(index ?? '')) {
        return undefined;
      }
      const filter = params.get('query_filter') ?? '';
      const inTab = index === 'all';
      if (inTab && params.get('size') === '0') {
        countSearches++;
      } else if (inTab) {
        tabSearches.push(params);
      } else {
        pickerFilters.push(filter);
      }
      const q = (params.get('q') ?? '').replace(/\*/g, '').toLowerCase();
      const exact = /"name\.keyword":\{"value":"([^"]*)"/
        .exec(filter)?.[1]
        ?.toLowerCase();
      const docs = assets
        .filter((a) => withTerm.has(a.id) === inTab)
        .filter((a) => a.name.toLowerCase().includes(q))
        .filter((a) => exact === undefined || a.name.toLowerCase() === exact);

      return HttpResponse.json({
        hits: {
          total: { value: docs.length },
          hits: docs.map((doc) => ({
            _index: `${doc.entityType}_search_index`,
            _id: doc.id,
            _source: doc,
          })),
        },
        aggregations: {},
      });
    }),
    http.put(
      '/api/v1/glossaryTerms/:id/assets/:action',
      async ({ params, request }) => {
        const body = (await request.json()) as AddGlossaryToAssetsRequest;
        const action = String(params.action);
        writes.push({ action, body });
        body.assets?.forEach(({ id }) =>
          action === 'add' ? withTerm.add(id) : withTerm.delete(id)
        );

        return HttpResponse.json({
          dryRun: false,
          status: Status.Success,
          numberOfRowsProcessed: body.assets?.length,
          numberOfRowsPassed: body.assets?.length,
        });
      }
    ),
    // The summary panel the tab opens on a card.
    http.get('/api/v1/lineage/getPaginationInfo', () =>
      HttpResponse.json({ upstreamDepthInfo: [], downstreamDepthInfo: [] })
    ),
    http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
      HttpResponse.json(EMPTY_LIST)
    )
  );
  serveEntity('topics', TOPIC);
  serveEntity('pipelines', PIPELINE);

  return { writes, tabSearches, pickerFilters };
};

const card = (fqn = '') => page.getByTestId(`table-data-card_${fqn}`);
const panel = () => page.getByTestId('entity-summary-panel-container');
const assetCount = () => page.getByTestId('assets').getByTestId('filter-count');
const sent = (writes: Write[]) =>
  writes.map((w) => [w.action, w.body.assets?.map((a) => a.id)]);

const openAssetsTab = async (ready = page.getByTestId('empty-placeholder')) => {
  await renderApp(`/glossary/${TERM_FQN}/assets`);

  await expect.element(ready, { timeout: scaled(60_000) }).toBeVisible();
  await expect
    .poll(() => countSearches, { timeout: scaled(10_000) })
    .toBeGreaterThan(0);

  await networkIdle();
};

const openAddAssets = async () => {
  await userEvent.click(page.getByTestId('glossary-term-add-button-menu'));
  await userEvent.click(page.getByRole('menuitem', { name: 'Assets' }));
  const modal = page.getByTestId('asset-selection-modal');

  await expect.element(modal).toHaveTextContent('Add Assets');

  return modal;
};

describe('A glossary term’s Assets tab', suiteTimeout(150_000), () => {
  test.each([
    ['topic', TOPIC],
    ['pipeline', PIPELINE],
  ])(
    'a %s found in Add Assets is added to the term and listed in the tab',
    async (_type, asset) => {
      const { writes } = serveTermAssets([TOPIC, PIPELINE]);
      await openAssetsTab();
      const modal = await openAddAssets();

      await userEvent.fill(modal.getByTestId('searchbar'), asset.name);
      const other = asset === TOPIC ? PIPELINE : TOPIC;

      await expect
        .element(card(other.fullyQualifiedName))
        .not.toBeInTheDocument();

      await userEvent.click(
        card(asset.fullyQualifiedName).getByTestId('asset-checkbox')
      );

      await expect.element(modal.getByText('1 selected')).toBeVisible();

      await userEvent.click(page.getByTestId('save-btn'));

      await expect.element(modal).not.toBeInTheDocument();
      await expect.element(card(asset.fullyQualifiedName)).toBeVisible();
      await expect.element(assetCount()).toHaveTextContent('1');
      expect(sent(writes)).toEqual([['add', [asset.id]]]);
      expect(writes[0].body).toMatchObject({
        dryRun: false,
        assets: [{ id: asset.id, type: asset.entityType }],
      });
    }
  );

  test('clicking an asset card opens its summary panel', async () => {
    serveTermAssets([TOPIC, PIPELINE], [TOPIC.id, PIPELINE.id]);
    await openAssetsTab(card(PIPELINE.fullyQualifiedName));

    await userEvent.click(card(PIPELINE.fullyQualifiedName));

    await expect
      .element(panel().getByTestId('entity-link'))
      .toHaveTextContent(PIPELINE.name);

    await userEvent.click(card(TOPIC.fullyQualifiedName));

    await expect
      .element(panel().getByTestId('entity-link'))
      .toHaveTextContent(TOPIC.name);
  });

  test('searching the tab sends the text and lists only the match', async () => {
    const { tabSearches } = serveTermAssets(
      [TOPIC, TOPIC_2],
      [TOPIC.id, TOPIC_2.id]
    );
    await openAssetsTab(card(TOPIC_2.fullyQualifiedName));

    await userEvent.fill(
      page.getByTestId('table-container').getByTestId('searchbar'),
      TOPIC_2.name
    );

    await expect
      .element(card(TOPIC.fullyQualifiedName))
      .not.toBeInTheDocument();
    await expect.element(card(TOPIC_2.fullyQualifiedName)).toBeVisible();

    const last = tabSearches.at(-1);

    expect(last?.get('q')).toBe(`*${TOPIC_2.name}*`);
    expect(last?.get('query_filter')).toContain(TERM_FQN);
  });

  test('an asset removed from its card menu leaves the tab', async () => {
    const { writes } = serveTermAssets([TOPIC], [TOPIC.id]);
    await openAssetsTab(card(TOPIC.fullyQualifiedName));
    await userEvent.click(
      page.getByTestId(`manage-button-${TOPIC.fullyQualifiedName}`)
    );
    await userEvent.click(page.getByTestId('delete-button'));
    await userEvent.click(
      page.getByTestId('confirmation-modal').getByTestId('save-button')
    );

    await expect
      .element(card(TOPIC.fullyQualifiedName))
      .not.toBeInTheDocument();
    expect(sent(writes)).toEqual([['remove', [TOPIC.id]]]);
    expect(writes[0].body.dryRun).toBe(false);
  });

  test('two selected assets are removed together', async () => {
    const { writes } = serveTermAssets(
      [TOPIC, TOPIC_2],
      [TOPIC.id, TOPIC_2.id]
    );
    await openAssetsTab(card(TOPIC_2.fullyQualifiedName));

    for (const asset of [TOPIC, TOPIC_2]) {
      await userEvent.click(
        card(asset.fullyQualifiedName).getByTestId('asset-checkbox')
      );
    }

    await expect
      .element(page.getByText('2 items selected', { exact: false }))
      .toBeVisible();

    await userEvent.click(page.getByTestId('delete-all-button'));

    await expect.element(page.getByTestId('empty-placeholder')).toBeVisible();
    expect(sent(writes)).toEqual([['remove', [TOPIC.id, TOPIC_2.id]]]);
  });
});

describe('Add Assets with Exact name', suiteTimeout(150_000), () => {
  const TABLE = makeTable();
  const column = (i: number, name: string): Asset => ({
    id: uid('6d1e0d00', i),
    name,
    fullyQualifiedName: `${TABLE.fullyQualifiedName}.${name}`,
    entityType: 'tableColumn',
  });
  const EXACT = column(1, 'pw_exact_col');
  const SIMILAR = column(2, 'pw_exact_col_adjusted');

  test('sends the name filter, lists only that column and adds only it', async () => {
    const { writes, pickerFilters } = serveTermAssets([EXACT, SIMILAR]);
    // The modal closes with the pointer over the added column's card, which
    // can open its hover card.
    worker.use(
      http.get('/api/v1/columns/name/:fqn', () => HttpResponse.json(EXACT))
    );
    await openAssetsTab();
    const modal = await openAddAssets();

    await userEvent.fill(modal.getByTestId('searchbar'), EXACT.name);

    await expect.element(card(SIMILAR.fullyQualifiedName)).toBeVisible();
    await expect.element(card(EXACT.fullyQualifiedName)).toBeVisible();

    await userEvent.click(modal.getByTestId('exact-name-toggle'));

    await expect
      .element(card(SIMILAR.fullyQualifiedName))
      .not.toBeInTheDocument();
    await expect.element(card(EXACT.fullyQualifiedName)).toBeVisible();
    expect(
      JSON.parse(pickerFilters.at(-1) ?? '{}').query.bool.must
    ).toContainEqual({
      term: {
        'name.keyword': { value: EXACT.name, case_insensitive: true },
      },
    });

    await userEvent.click(modal.getByText('Select All'));

    await expect
      .element(modal.getByRole('checkbox', { name: 'Select All' }))
      .toBeChecked();

    await userEvent.click(page.getByTestId('save-btn'));

    await expect.poll(() => writes.length).toBe(1);
    expect(
      writes[0].body.assets?.map((a) => [a.type, a.fullyQualifiedName])
    ).toEqual([['tableColumn', EXACT.fullyQualifiedName]]);

    // The modal refreshes the term's asset count 500 ms after the save, then
    // closes. Ending before that let the count fire during the next test in
    // this page, which failed it as an unmocked `search/query?index=all`.
    await expect.element(modal).not.toBeInTheDocument();
  });
});
