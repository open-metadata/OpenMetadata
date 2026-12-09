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
import { deepClone } from 'fast-json-patch';
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { BulkAssets } from '../../../generated/api/bulkAssets';
import { DataProduct } from '../../../generated/entity/domains/dataProduct';
import { Domain } from '../../../generated/entity/domains/domain';
import {
  BulkOperationResult,
  Response as BulkResponse,
  Status,
} from '../../../generated/type/bulkOperationResult';
import { EntityReference } from '../../../generated/type/entityReference';
import { DATA_PRODUCTS, DOMAINS } from '../fixtures/domains';
import { uid } from '../fixtures/entities';
import { serveEntity } from '../fixtures/entityPage';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled } from '../timeouts';

const [DOMAIN_A, DOMAIN_B] = DOMAINS;
const [DATA_PRODUCT] = DATA_PRODUCTS;

const refTo = (
  entity: Domain | DataProduct,
  type: string
): EntityReference => ({
  id: entity.id,
  type,
  name: entity.name,
  fullyQualifiedName: entity.fullyQualifiedName,
});

interface Asset {
  id: string;
  name: string;
  displayName: string;
  fullyQualifiedName: string;
  entityType: 'table';
  domains: EntityReference[];
  dataProducts: EntityReference[];
}

const table = (
  i: number,
  domain?: Domain,
  dataProduct?: DataProduct
): Asset => ({
  id: uid('6d1e0a00', i),
  name: `pw_orders_${i}`,
  displayName: `pw_orders_${i}`,
  fullyQualifiedName: `pw_svc.pw_db.pw_schema.pw_orders_${i}`,
  entityType: 'table',
  domains: domain ? [refTo(domain, 'domain')] : [],
  dataProducts: dataProduct ? [refTo(dataProduct, 'dataProduct')] : [],
});

const fqnOf = (refs: EntityReference[]) =>
  refs.map((r) => r.fullyQualifiedName).join(', ');

/**
 * The preview DomainRepository.buildDryRunImpactResponse returns, for one
 * table and the single-domain rule: adding moves it out of its other domain
 * and drops its data products; removing drops its data products.
 */
const preview = (
  asset: Asset,
  target: Domain,
  action: 'add' | 'remove'
): BulkResponse => {
  const ref = {
    id: asset.id,
    type: 'table',
    fullyQualifiedName: asset.fullyQualifiedName,
  };
  const movedFrom = asset.domains.filter((d) => d.id !== target.id);
  const dropped = fqnOf(asset.dataProducts);
  const subject = `table '${asset.fullyQualifiedName}'`;
  const message =
    action === 'add'
      ? [
          movedFrom.length
            ? `${subject} will be moved from domain '${fqnOf(movedFrom)}'.`
            : `${subject} will be added to the domain.`,
          dropped &&
            `The following data product relationships will be removed: ${dropped}.`,
        ]
      : [
          `${subject} will be removed from the domain.`,
          dropped &&
            `The following data product relationships will also be removed: ${dropped}.`,
        ];

  return {
    request: ref,
    message: message.filter(Boolean).join(' '),
    hasSideEffects: movedFrom.length > 0 || dropped !== '',
  };
};

const inDomain = (asset: Asset, fqn: string) =>
  asset.domains.some((d) => d.fullyQualifiedName === fqn);

/**
 * A domain's Assets tab and the add-assets modal over a store of tables: the
 * tab searches the domain's assets, the modal the assets outside it, and
 * `PUT /domains/{fqn}/assets/{add,remove}` previews with `dryRun` or writes.
 */
const serveDomainAssets = (target: Domain, assets: Asset[]) => {
  let store = deepClone(assets) as Asset[];
  const writes: { action: 'add' | 'remove'; body: BulkAssets }[] = [];
  serveEntity('domains', target);

  const bulk =
    (action: 'add' | 'remove') =>
    async ({ request }: { request: Request }) => {
      const body = (await request.json()) as BulkAssets;
      writes.push({ action, body });
      const ids = new Set(body.assets?.map((a) => a.id));
      const touched = store.filter((a) => ids.has(a.id));
      if (!body.dryRun) {
        store = store.map((a) =>
          ids.has(a.id)
            ? {
                ...a,
                domains: action === 'add' ? [refTo(target, 'domain')] : [],
                dataProducts: [],
              }
            : a
        );
      }
      const result: BulkOperationResult = {
        dryRun: body.dryRun ?? false,
        status: Status.Success,
        numberOfRowsProcessed: touched.length,
        numberOfRowsPassed: touched.length,
        successRequest: touched.map((a) => preview(a, target, action)),
      };

      return HttpResponse.json(result);
    };

  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      const filter = params.get('query_filter') ?? '';
      const term = (params.get('q') ?? '').replace(/\*/g, '');
      const domainTerm = `{"term":{"domains.fullyQualifiedName":"${target.fullyQualifiedName}"}}`;
      // The modal lists what is outside the domain; the tab what is in it.
      const outside = filter.includes(`"must_not":[${domainTerm}]`);
      const docs =
        params.get('index') === 'all' && filter.includes(domainTerm)
          ? store.filter(
              (a) =>
                inDomain(a, target.fullyQualifiedName ?? '') !== outside &&
                a.name.includes(term)
            )
          : [];
      const size = Number(params.get('size') ?? 10);

      return HttpResponse.json({
        hits: {
          total: { value: docs.length },
          hits: docs.slice(0, size).map((doc) => ({
            _index: 'table_search_index',
            _id: doc.id,
            _source: doc,
          })),
        },
        aggregations: {},
      });
    }),
    http.put('/api/v1/domains/:fqn/assets/add', bulk('add')),
    http.put('/api/v1/domains/:fqn/assets/remove', bulk('remove')),
    // The summary panel the tab opens on its first asset.
    http.get('/api/v1/tables/name/:fqn', ({ params }) =>
      HttpResponse.json(store.find((a) => a.fullyQualifiedName === params.fqn))
    ),
    http.get('/api/v1/lineage/getPaginationInfo', () =>
      HttpResponse.json({ upstreamDepthInfo: [], downstreamDepthInfo: [] })
    ),
    http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
      HttpResponse.json(EMPTY_LIST)
    )
  );

  return {
    writes,
    dryRuns: () => writes.filter((w) => w.body.dryRun),
    commits: () => writes.filter((w) => !w.body.dryRun),
  };
};

const assetCount = () => page.getByTestId('assets').getByTestId('filter-count');
const dryRunModal = () => page.getByTestId('domain-dry-run-modal');
const card = (asset: Asset) =>
  page.getByTestId(`table-data-card_${asset.fullyQualifiedName}`);

const openAssetsTab = async (domain: Domain, count: number) => {
  await renderApp(`/domain/${domain.fullyQualifiedName}/assets`);

  await expect
    .element(assetCount(), { timeout: scaled(30_000) })
    .toHaveTextContent(String(count));
};

const pickInAddModal = async (asset: Asset) => {
  await userEvent.click(page.getByTestId('domain-details-add-button'));
  await userEvent.click(
    page.getByRole('menuitem', { name: 'Assets', exact: true })
  );
  const modal = page.getByTestId('asset-selection-modal');
  await userEvent.click(
    modal
      .getByTestId(`table-data-card_${asset.fullyQualifiedName}`)
      .getByTestId('asset-checkbox')
  );

  await expect.element(modal.getByText('1 selected')).toBeVisible();

  await userEvent.click(page.getByTestId('save-btn'));
};

describe('Domain assets: add previews a move before committing it', () => {
  test(
    'a cross-domain move shows the preview and commits on Move Anyway',
    { timeout: scaled(90_000) },
    async () => {
      const moved = table(1, DOMAIN_A);
      const server = serveDomainAssets(DOMAIN_B, [moved]);
      await openAssetsTab(DOMAIN_B, 0);

      await pickInAddModal(moved);

      const warnings = dryRunModal().getByTestId('add-dry-run-warnings');

      await expect.element(warnings).toHaveTextContent('will be moved from');
      await expect
        .element(warnings)
        .toHaveTextContent(DOMAIN_A.fullyQualifiedName ?? '');
      expect(server.dryRuns().map((w) => w.body.assets)).toEqual([
        [expect.objectContaining({ id: moved.id, type: 'table' })],
      ]);
      expect(server.commits()).toEqual([]);

      await userEvent.click(dryRunModal().getByTestId('save-button'));

      await expect.element(dryRunModal()).not.toBeInTheDocument();
      await expect.element(assetCount()).toHaveTextContent('1');
      expect(server.commits().map((w) => w.body)).toEqual([
        { assets: [expect.objectContaining({ id: moved.id })] },
      ]);
    }
  );

  test(
    'cancel on the preview aborts the move',
    { timeout: scaled(90_000) },
    async () => {
      const moved = table(2, DOMAIN_A);
      const server = serveDomainAssets(DOMAIN_B, [moved]);
      await openAssetsTab(DOMAIN_B, 0);

      await pickInAddModal(moved);
      await userEvent.click(dryRunModal().getByTestId('cancel'));

      await expect.element(dryRunModal()).not.toBeInTheDocument();

      await networkIdle();

      expect(server.dryRuns()).toHaveLength(1);
      expect(server.commits()).toEqual([]);
      await expect.element(assetCount()).toHaveTextContent('0');
    }
  );

  test(
    'the preview names the data products the move drops',
    { timeout: scaled(90_000) },
    async () => {
      const moved = table(3, DOMAIN_A, DATA_PRODUCT);
      const server = serveDomainAssets(DOMAIN_B, [moved]);
      await openAssetsTab(DOMAIN_B, 0);

      await pickInAddModal(moved);

      const warnings = dryRunModal().getByTestId('add-dry-run-warnings');

      await expect
        .element(warnings)
        .toHaveTextContent('data product relationships will be removed');
      await expect
        .element(warnings)
        .toHaveTextContent(DATA_PRODUCT.fullyQualifiedName ?? '');

      await userEvent.click(dryRunModal().getByTestId('save-button'));

      await expect.element(assetCount()).toHaveTextContent('1');
      expect(server.commits()).toHaveLength(1);
    }
  );

  test(
    'a first-time add commits without the preview',
    { timeout: scaled(90_000) },
    async () => {
      const added = table(4);
      const server = serveDomainAssets(DOMAIN_B, [added]);
      await openAssetsTab(DOMAIN_B, 0);

      await pickInAddModal(added);

      await expect.element(assetCount()).toHaveTextContent('1');
      expect(server.writes.map((w) => w.body.dryRun ?? false)).toEqual([
        true,
        false,
      ]);
      await expect.element(dryRunModal()).not.toBeInTheDocument();
    }
  );
});

describe('Domain assets: removing one with a data product previews the loss', () => {
  /** Selects `assets` on the tab and presses Delete once all are selected. */
  const removeOnTab = async (...assets: Asset[]) => {
    for (const asset of assets) {
      await userEvent.click(card(asset).getByTestId('asset-checkbox'));
    }

    await expect
      .element(page.getByText(`${assets.length} items selected`))
      .toBeVisible();

    await userEvent.click(page.getByTestId('delete-all-button'));
  };

  test(
    'a single remove shows the preview and commits on Remove Anyway',
    { timeout: scaled(90_000) },
    async () => {
      const linked = table(5, DOMAIN_A, DATA_PRODUCT);
      const server = serveDomainAssets(DOMAIN_A, [linked]);
      await openAssetsTab(DOMAIN_A, 1);

      await removeOnTab(linked);

      const warnings = dryRunModal().getByTestId('remove-dry-run-warnings');

      await expect
        .element(warnings)
        .toHaveTextContent('data product relationships will also be removed');
      await expect
        .element(warnings)
        .toHaveTextContent(DATA_PRODUCT.fullyQualifiedName ?? '');
      expect(server.commits()).toEqual([]);

      await userEvent.click(dryRunModal().getByTestId('save-button'));

      await expect.element(dryRunModal()).not.toBeInTheDocument();
      await expect.element(assetCount()).toHaveTextContent('0');
      expect(server.commits().map((w) => w.action)).toEqual(['remove']);
    }
  );

  test(
    'cancel on the preview keeps the asset in the domain',
    { timeout: scaled(90_000) },
    async () => {
      const linked = table(6, DOMAIN_A, DATA_PRODUCT);
      const server = serveDomainAssets(DOMAIN_A, [linked]);
      await openAssetsTab(DOMAIN_A, 1);

      await removeOnTab(linked);
      await userEvent.click(dryRunModal().getByTestId('cancel'));

      await expect.element(dryRunModal()).not.toBeInTheDocument();

      await networkIdle();

      expect(server.dryRuns()).toHaveLength(1);
      expect(server.commits()).toEqual([]);
      await expect.element(card(linked)).toBeVisible();
      await expect.element(assetCount()).toHaveTextContent('1');
    }
  );

  test(
    'a bulk remove previews the linked asset and removes both',
    { timeout: scaled(90_000) },
    async () => {
      const linked = table(7, DOMAIN_A, DATA_PRODUCT);
      const plain = table(8, DOMAIN_A);
      const server = serveDomainAssets(DOMAIN_A, [linked, plain]);
      await openAssetsTab(DOMAIN_A, 2);

      await removeOnTab(linked, plain);

      const warnings = dryRunModal().getByTestId('remove-dry-run-warnings');

      await expect
        .element(warnings)
        .toHaveTextContent(DATA_PRODUCT.fullyQualifiedName ?? '');
      // Only the asset with a side effect is listed.
      expect(warnings.element().querySelectorAll('li')).toHaveLength(1);

      await userEvent.click(dryRunModal().getByTestId('save-button'));

      await expect.element(assetCount()).toHaveTextContent('0');
      expect(
        server.commits().map((w) => w.body.assets?.map((a) => a.id).sort())
      ).toEqual([[linked.id, plain.id].sort()]);
    }
  );
});
