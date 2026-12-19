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
 * A data product's page: following it, and adding then removing an asset from
 * its Assets tab. The fake keeps the asset's data products the way
 * DataProductRepository's bulk add / remove do, and answers the tab's search
 * (assets in the product) and the picker's (assets outside it) from that.
 * That the server applies the writes is DataProductResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { BulkAssets } from '../../../generated/api/bulkAssets';
import { Status } from '../../../generated/type/bulkOperationResult';
import { EntityReference } from '../../../generated/type/entityReference';
import { DATA_PRODUCTS } from '../fixtures/domains';
import { uid } from '../fixtures/entities';
import { serveEntity } from '../fixtures/entityPage';
import { ADMIN_USER } from '../fixtures/user';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const [DATA_PRODUCT] = DATA_PRODUCTS;
const PRODUCT_REF: EntityReference = {
  id: DATA_PRODUCT.id,
  type: 'dataProduct',
  name: DATA_PRODUCT.name,
  fullyQualifiedName: DATA_PRODUCT.fullyQualifiedName,
};

interface Asset {
  id: string;
  name: string;
  displayName: string;
  fullyQualifiedName: string;
  entityType: 'table';
  dataProducts: EntityReference[];
}

const ASSET: Asset = {
  id: uid('6d1e0b00', 1),
  name: 'pw_dp_orders',
  displayName: 'pw_dp_orders',
  fullyQualifiedName: 'pw_svc.pw_db.pw_schema.pw_dp_orders',
  entityType: 'table',
  dataProducts: [],
};

/** The data product's page, ports and Assets tab over one stored asset. */
const serveDataProductAssets = () => {
  const asset = { ...ASSET };
  const writes: { action: 'add' | 'remove'; body: BulkAssets }[] = [];
  const server = serveEntity('dataProducts', DATA_PRODUCT);
  const inProduct = () =>
    asset.dataProducts.some((p) => p.id === DATA_PRODUCT.id);
  const bulk =
    (action: 'add' | 'remove') =>
    async ({ request }: { request: Request }) => {
      const body = (await request.json()) as BulkAssets;
      writes.push({ action, body });
      if (!body.dryRun) {
        asset.dataProducts = action === 'add' ? [PRODUCT_REF] : [];
      }

      return HttpResponse.json({
        dryRun: body.dryRun ?? false,
        status: Status.Success,
        numberOfRowsProcessed: 1,
        numberOfRowsPassed: 1,
      });
    };

  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      const filter = params.get('query_filter') ?? '';
      // The picker lists what is outside the product; the tab what is in it.
      const outside = filter.includes('must_not');
      const listed =
        params.get('index') === 'all' &&
        filter.includes(`"${DATA_PRODUCT.fullyQualifiedName}"`) &&
        inProduct() !== outside;

      return HttpResponse.json({
        hits: {
          total: { value: listed ? 1 : 0 },
          hits: listed
            ? [{ _index: 'table_search_index', _id: asset.id, _source: asset }]
            : [],
        },
        aggregations: {},
      });
    }),
    http.put('/api/v1/dataProducts/:fqn/assets/add', bulk('add')),
    http.put('/api/v1/dataProducts/:fqn/assets/remove', bulk('remove')),
    http.get('/api/v1/dataProducts/name/:fqn/portsView', () =>
      HttpResponse.json({
        entity: { id: DATA_PRODUCT.id, type: 'dataProduct' },
        inputPorts: EMPTY_LIST,
        outputPorts: EMPTY_LIST,
      })
    ),
    http.get('/api/v1/dataProducts/name/:fqn/outputPorts', () =>
      HttpResponse.json(EMPTY_LIST)
    ),
    // The summary panel the tab opens on its first asset.
    http.get('/api/v1/tables/name/:fqn', () => HttpResponse.json(asset)),
    http.get('/api/v1/lineage/getPaginationInfo', () =>
      HttpResponse.json({ upstreamDepthInfo: [], downstreamDepthInfo: [] })
    ),
    http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
      HttpResponse.json(EMPTY_LIST)
    )
  );

  return { server, writes };
};

const open = async (tab = '') => {
  await renderApp(`/dataProduct/${DATA_PRODUCT.fullyQualifiedName}${tab}`);

  await expect
    .element(page.getByTestId('entity-header-name'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent(DATA_PRODUCT.name);

  await networkIdle();
};

const card = () =>
  page.getByTestId(`table-data-card_${ASSET.fullyQualifiedName}`);

describe('Data product page', suiteTimeout(150_000), () => {
  test('a data product is followed and unfollowed for the signed-in user', async () => {
    const { server } = serveDataProductAssets();
    await open();
    const follow = page.getByTestId('entity-follow-button');

    await userEvent.click(follow);

    await expect.element(follow).toHaveTextContent('Unfollow');
    // The button flips before the request lands, so wait for the write itself.
    await expect.poll(() => server.followed).toEqual([ADMIN_USER.id]);

    await userEvent.click(follow);

    await expect.element(follow).not.toHaveTextContent('Unfollow');
    await expect.poll(() => server.unfollowed).toEqual([ADMIN_USER.id]);
  });

  test('an asset is added from the picker, then removed from the tab', async () => {
    const { writes } = serveDataProductAssets();
    await open('/assets');

    await expect.element(page.getByTestId('empty-placeholder')).toBeVisible();

    await userEvent.click(page.getByTestId('data-product-details-add-button'));
    const modal = page.getByTestId('asset-selection-modal');
    await userEvent.click(card().getByTestId('asset-checkbox'));

    await expect.element(modal.getByText('1 selected')).toBeVisible();

    await userEvent.click(page.getByTestId('save-btn'));

    await expect.element(modal).not.toBeInTheDocument();
    await expect.element(card()).toBeVisible();

    await userEvent.click(card().getByTestId('asset-checkbox'));
    await userEvent.click(page.getByTestId('delete-all-button'));

    await expect.element(card()).not.toBeInTheDocument();

    expect(
      writes
        .filter((w) => !w.body.dryRun)
        .map((w) => [w.action, w.body.assets?.map((a) => a.id)])
    ).toEqual([
      ['add', [ASSET.id]],
      ['remove', [ASSET.id]],
    ]);
  });
});
