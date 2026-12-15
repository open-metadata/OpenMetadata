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
 * A metric's linked assets, from playwright/e2e/Features/MetricAssets.spec.ts:
 * linking assets from the header, the tab order, searching the Assets tab and
 * previewing a card, unlinking one asset and a bulk selection, and a data
 * consumer seeing the assets without the controls that change them.
 *
 * The fake keeps which assets the metric links, the way
 * `PUT /metrics/{fqn}/assets/add|remove` do, and answers the metric's
 * `GET /metrics/{id}/assets`, the tab's search (the linked ids) and the
 * picker's (everything but the linked ids) from it. That the server stores
 * the links is MetricResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Direction } from '../../../generated/api/data/metricObservability';
import { Status } from '../../../generated/type/bulkOperationResult';
import { EntityReference } from '../../../generated/type/entityReference';
import {
  entityConfig,
  mountEntityPage,
  PageConfig,
} from '../entity-matrix/entityMatrix';
import { makeTopic } from '../fixtures/dataAssets';
import { uid } from '../fixtures/entities';
import { serveEntity } from '../fixtures/entityPage';
import { ADMIN, DATA_CONSUMER, Persona } from '../fixtures/personas';
import { makeTable } from '../fixtures/table';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

interface Asset {
  id: string;
  name: string;
  fullyQualifiedName: string;
  entityType: string;
}

const TABLE: Asset = {
  ...makeTable(),
  fullyQualifiedName: makeTable().fullyQualifiedName ?? '',
  entityType: 'table',
};
const SECOND_TABLE: Asset = {
  ...makeTable(),
  id: uid('6d1e0e00', 1),
  name: 'shipments',
  fullyQualifiedName: `${TABLE.fullyQualifiedName.replace(
    /\.orders$/,
    ''
  )}.shipments`,
  entityType: 'table',
};
const TOPIC: Asset = {
  ...makeTopic(),
  fullyQualifiedName: makeTopic().fullyQualifiedName ?? '',
  entityType: 'topic',
};
const ASSETS = [TABLE, SECOND_TABLE, TOPIC];

type Write = { action: string; assets: EntityReference[] };

type SearchBody = { query?: string; queryFilter?: string };

/** The ids a search filter keeps (`must` ids) or drops (`must_not` ids). */
const idsIn = (filter: string, clause: 'must' | 'must_not') => {
  const bool = filter ? JSON.parse(filter)?.query?.bool : undefined;
  const ids = (bool?.[clause] ?? []).find(
    (part: { ids?: { values: string[] } }) => part.ids
  );

  return ids?.ids.values as string[] | undefined;
};

/**
 * Opens the metric as `persona`, its links being `linked`. Returns the
 * add/remove writes and the bodies of the tab's linked-asset searches.
 */
const openMetric = async (persona: Persona, linked: Asset[] = [], tab = '') => {
  const links = new Set(linked.map(({ id }) => id));
  const writes: Write[] = [];
  const tabSearches: SearchBody[] = [];
  const pickerSearches: SearchBody[] = [];
  const metric = entityConfig('Metric');
  const config: PageConfig = {
    ...metric,
    url: `${metric.url}${tab}`,
    serveExtras: (server) => {
      const child = metric.serveExtras(server);
      worker.use(
        http.get('/api/v1/metrics/:id/assets', () => {
          const data = ASSETS.filter(({ id }) => links.has(id)).map(
            ({ id, entityType, fullyQualifiedName, name }) => ({
              asset: { id, type: entityType, fullyQualifiedName, name },
              direction: Direction.Unrelated,
            })
          );

          return HttpResponse.json({ data, paging: { total: data.length } });
        }),
        http.put(
          '/api/v1/metrics/:fqn/assets/:action',
          async ({ params, request }) => {
            const { assets } = (await request.json()) as {
              assets: EntityReference[];
            };
            const action = String(params.action);
            writes.push({ action, assets });
            assets.forEach(({ id }) =>
              action === 'add' ? links.add(id) : links.delete(id)
            );

            return HttpResponse.json({
              dryRun: false,
              status: Status.Success,
              numberOfRowsProcessed: assets.length,
              numberOfRowsPassed: assets.length,
            });
          }
        ),
        http.post('/api/v1/search/query', async ({ request }) => {
          const body = (await request.json()) as SearchBody;
          const filter = body.queryFilter ?? '';
          const kept = idsIn(filter, 'must');
          const dropped = idsIn(filter, 'must_not');
          if (kept) {
            tabSearches.push(body);
          } else {
            pickerSearches.push(body);
          }
          const q = (body.query ?? '').replace(/\*/g, '').toLowerCase();
          const docs = ASSETS.filter(
            ({ id }) =>
              (!kept || kept.includes(id)) &&
              (!dropped || !dropped.includes(id))
          ).filter(({ name }) => name.toLowerCase().includes(q));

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
        // The summary panel a card opens.
        http.get('/api/v1/lineage/getPaginationInfo', () =>
          HttpResponse.json({ upstreamDepthInfo: [], downstreamDepthInfo: [] })
        ),
        http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
          HttpResponse.json(EMPTY_LIST)
        )
      );
      serveEntity('topics', makeTopic());
      serveEntity('tables', makeTable());

      return child;
    },
  };
  await mountEntityPage(config, persona);

  return { writes, tabSearches, pickerSearches, links };
};

const card = (asset: Asset) =>
  page.getByTestId(`table-data-card_${asset.fullyQualifiedName}`);
const modal = () => page.getByTestId('asset-selection-modal');
const assetCount = () => page.getByTestId('assets').getByTestId('count');
const sent = (writes: Write[]) =>
  writes.map(({ action, assets }) => [action, assets.map(({ id }) => id)]);

/** Opens the Assets tab and waits for `ready`. */
const openAssetsTab = async (ready: ReturnType<typeof card>) => {
  await userEvent.click(page.getByRole('tab', { name: /^Assets/ }));

  await expect.element(ready, { timeout: scaled(30_000) }).toBeVisible();

  await networkIdle();
};

const pick = async (asset: Asset) => {
  await userEvent.fill(modal().getByTestId('searchbar'), asset.name);
  await userEvent.click(card(asset).getByTestId('asset-checkbox'));

  await expect.element(card(asset).getByRole('checkbox')).toBeChecked();
};

describe('Metric assets', suiteTimeout(150_000), () => {
  test(
    'admin links assets from the header and they show on the Assets tab',
    async () => {
      const { writes, pickerSearches } = await openMetric(ADMIN);
      await userEvent.click(page.getByTestId('metric-add-assets-button'));

      await expect.element(modal()).toBeVisible();

      await pick(TABLE);
      await pick(TOPIC);
      await userEvent.click(modal().getByTestId('save-btn'));

      await expect.element(modal()).not.toBeInTheDocument();
      await expect.poll(currentUrl).toMatch(/\/assets$/);
      await expect.element(assetCount()).toHaveTextContent('2');
      await expect.element(card(TABLE)).toBeVisible();
      await expect.element(card(TOPIC)).toBeVisible();
      expect(sent(writes)).toEqual([['add', [TABLE.id, TOPIC.id]]]);

      // A linked asset no longer shows in the picker. "s" matches both tables'
      // names, so the unlinked one shows and the linked one must not.
      await userEvent.click(page.getByTestId('metric-add-assets-button'));
      await userEvent.fill(modal().getByTestId('searchbar'), 's');

      await expect
        .poll(() =>
          pickerSearches.some(
            ({ query = '', queryFilter = '' }) =>
              query.replace(/\*/g, '') === 's' &&
              [TABLE.id, TOPIC.id].every((id) =>
                idsIn(queryFilter, 'must_not')?.includes(id)
              )
          )
        )
        .toBe(true);
      await expect
        .element(
          modal().getByTestId(
            `table-data-card_${SECOND_TABLE.fullyQualifiedName}`
          )
        )
        .toBeVisible();
      await expect
        .element(
          modal().getByTestId(`table-data-card_${TABLE.fullyQualifiedName}`)
        )
        .not.toBeInTheDocument();
      await expect
        .element(
          modal().getByTestId(`table-data-card_${TOPIC.fullyQualifiedName}`)
        )
        .not.toBeInTheDocument();

      await userEvent.click(modal().getByRole('button', { name: 'Cancel' }));

      await expect.element(modal()).not.toBeInTheDocument();
    },
    scaled(150_000)
  );

  test(
    'the tabs keep Assets between Lineage and Activity Feed',
    async () => {
      await openMetric(ADMIN, [TABLE, TOPIC]);

      const tabs = page
        .getByTestId('tabs')
        .getByRole('tablist')
        .getByRole('tab');

      await expect.poll(() => tabs.elements().length).toBe(5);

      expect(tabs.elements().map((tab) => tab.textContent)).toEqual([
        expect.stringMatching(/^Overview/),
        expect.stringMatching(/^Lineage/),
        expect.stringMatching(/^Assets/),
        expect.stringMatching(/^Activity Feeds & Tasks/),
        expect.stringMatching(/^Custom Properties/),
      ]);
    },
    scaled(90_000)
  );

  test(
    'admin searches the linked assets and previews the match',
    async () => {
      const { tabSearches } = await openMetric(ADMIN, [TABLE, TOPIC]);
      await openAssetsTab(card(TOPIC));
      await userEvent.fill(
        page.getByTestId('table-container').getByTestId('searchbar'),
        TOPIC.name
      );

      await expect.element(card(TABLE)).not.toBeInTheDocument();
      await expect.element(card(TOPIC)).toBeVisible();
      expect(tabSearches.at(-1)?.query).toContain(TOPIC.name);
      await expect
        .element(page.getByTestId('entity-summary-panel-container'))
        .toHaveTextContent(TOPIC.name);
    },
    scaled(90_000)
  );

  test(
    'admin unlinks one asset from its menu, then the rest in bulk',
    async () => {
      const { writes } = await openMetric(ADMIN, [TABLE, SECOND_TABLE]);
      await openAssetsTab(card(SECOND_TABLE));
      await userEvent.click(
        page.getByTestId(`manage-button-${SECOND_TABLE.fullyQualifiedName}`)
      );
      await userEvent.click(page.getByTestId('delete-button'));
      await userEvent.click(
        page.getByRole('dialog').getByTestId('save-button')
      );

      await expect.element(card(SECOND_TABLE)).not.toBeInTheDocument();
      await expect.element(assetCount()).toHaveTextContent('1');
      expect(sent(writes)).toEqual([['remove', [SECOND_TABLE.id]]]);

      await networkIdle();
      await userEvent.click(card(TABLE).getByTestId('asset-checkbox'));
      await userEvent.click(page.getByTestId('delete-all-button'));

      await expect
        .element(page.getByText('No assets linked yet'))
        .toBeVisible();
      await expect.element(assetCount()).toHaveTextContent('0');
      expect(sent(writes)).toEqual([
        ['remove', [SECOND_TABLE.id]],
        ['remove', [TABLE.id]],
      ]);
    },
    scaled(120_000)
  );

  test(
    'a data consumer sees the linked assets but cannot change them',
    async () => {
      await openMetric(DATA_CONSUMER, [TABLE, TOPIC]);
      await openAssetsTab(card(TABLE));

      await expect.element(card(TOPIC)).toBeVisible();
      await expect
        .element(page.getByTestId('metric-add-assets-button'))
        .not.toBeInTheDocument();
      await expect
        .element(page.getByTestId(`manage-button-${TABLE.fullyQualifiedName}`))
        .not.toBeInTheDocument();
      await expect
        .element(card(TABLE).getByRole('checkbox'))
        .not.toBeInTheDocument();
    },
    scaled(90_000)
  );
});
