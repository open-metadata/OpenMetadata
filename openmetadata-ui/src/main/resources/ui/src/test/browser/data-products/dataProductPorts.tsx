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
import { ToastProvider } from '@openmetadata/ui-core-components';
import { http, HttpResponse } from 'msw';
import { expect } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import { BulkAssets } from '../../../generated/api/bulkAssets';
import { DataProduct } from '../../../generated/entity/domains/dataProduct';
import {
  BulkOperationResult,
  Status,
} from '../../../generated/type/bulkOperationResult';
import { EntityReference } from '../../../generated/type/entityReference';
import { DATA_PRODUCTS } from '../fixtures/domains';
import { uid } from '../fixtures/entities';
import { serveEntity } from '../fixtures/entityPage';
import { EMPTY_LIST, worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled } from '../timeouts';

export const PRODUCT: DataProduct = DATA_PRODUCTS[0];
const PRODUCT_REF: EntityReference = {
  id: PRODUCT.id,
  type: 'dataProduct',
  name: PRODUCT.name,
  fullyQualifiedName: PRODUCT.fullyQualifiedName,
};

export type AssetType = 'table' | 'topic' | 'dashboard';

/** An asset as the search index holds it (`_source`). */
export interface Asset {
  id: string;
  name: string;
  displayName: string;
  fullyQualifiedName: string;
  entityType: AssetType;
  service: EntityReference;
  tier?: { tagFQN: string };
  dataProducts: EntityReference[];
  deleted: boolean;
}

const SERVICE_TYPE: Record<AssetType, string> = {
  table: 'databaseService',
  topic: 'messagingService',
  dashboard: 'dashboardService',
};

/** One asset of `type`; `i` keeps ids and names unique within a test. */
export const asset = (
  type: AssetType,
  i: number,
  { tier }: { tier?: string } = {}
): Asset => {
  const name = `pw_${type}_${String(i).padStart(2, '0')}`;
  const service = `pw_${type}_svc`;

  return {
    id: uid(
      { table: '7a100000', topic: '7b100000', dashboard: '7c100000' }[type],
      i
    ),
    name,
    displayName: `PW ${type} ${String(i).padStart(2, '0')}`,
    fullyQualifiedName:
      type === 'table'
        ? `${service}.pw_db.pw_schema.${name}`
        : `${service}.${name}`,
    entityType: type,
    service: {
      id: uid('7d100000', i),
      type: SERVICE_TYPE[type],
      name: service,
      fullyQualifiedName: service,
    },
    ...(tier ? { tier: { tagFQN: tier } } : {}),
    dataProducts: [],
    deleted: false,
  };
};

type Clause = Record<string, unknown>;

/** Every value at a dotted path, flattening arrays on the way, as ES does. */
const valuesAt = (doc: unknown, path: string[]): string[] => {
  if (Array.isArray(doc)) {
    return doc.flatMap((item) => valuesAt(item, path));
  }
  if (path.length === 0) {
    return doc === undefined || doc === null ? [] : [String(doc)];
  }
  if (typeof doc !== 'object' || doc === null) {
    return [];
  }

  return valuesAt((doc as Record<string, unknown>)[path[0]], path.slice(1));
};

const fieldValues = (doc: Asset, field: string) =>
  valuesAt(doc, field.replace(/\.keyword$/, '').split('.')).map((v) =>
    v.toLowerCase()
  );

const termValue = (value: unknown) =>
  String(
    typeof value === 'object' && value !== null
      ? (value as { value: unknown }).value
      : value
  ).toLowerCase();

/** Field clauses: the values at the clause's field against its value. */
const FIELD_CLAUSES: Record<
  string,
  (values: string[], value: unknown) => boolean
> = {
  term: (values, value) => values.includes(termValue(value)),
  match: (values, value) => values.includes(termValue(value)),
  terms: (values, value) =>
    (value as unknown[]).some((v) => values.includes(termValue(v))),
  prefix: (values, value) => values.some((v) => v.startsWith(termValue(value))),
};

/** The query DSL the pickers and the Assets tab send, evaluated like ES. */
const matches = (doc: Asset, clause: Clause): boolean => {
  const [[kind, body]] = Object.entries(clause);
  const entries = Object.entries(body as Record<string, unknown>);
  if (kind in FIELD_CLAUSES) {
    return FIELD_CLAUSES[kind](fieldValues(doc, entries[0][0]), entries[0][1]);
  }
  switch (kind) {
    case 'match_all':
      return true;
    case 'ids':
      return (body as { values: string[] }).values.includes(doc.id);
    case 'bool': {
      const bool = body as Record<string, Clause | Clause[] | undefined>;
      const list = (key: string) => [bool[key] ?? []].flat();
      const should = list('should');

      return (
        [...list('must'), ...list('filter')].every((c) => matches(doc, c)) &&
        list('must_not').every((c) => !matches(doc, c)) &&
        (should.length === 0 || should.some((c) => matches(doc, c)))
      );
    }
    default:
      throw new Error(`dataProductPorts: unsupported clause ${kind}`);
  }
};

const matchesText = (doc: Asset, q: string) => {
  const term = q.replace(/\*/g, '').trim().toLowerCase();

  return (
    !term ||
    [doc.name, doc.displayName, doc.fullyQualifiedName].some((v) =>
      v.toLowerCase().includes(term)
    )
  );
};

const buckets = (docs: Asset[], field: string) => {
  const counts = new Map<string, number>();
  docs.forEach((doc) =>
    new Set(valuesAt(doc, field.split('.'))).forEach((value) =>
      counts.set(value, (counts.get(value) ?? 0) + 1)
    )
  );

  return [...counts].map(([key, doc_count]) => ({ key, doc_count }));
};

const AGGREGATED = ['entityType', 'tier.tagFQN'];

const searchResponse = (docs: Asset[], size: number, from: number) => ({
  hits: {
    total: { value: docs.length },
    hits: docs.slice(from, from + size).map((doc) => ({
      _index: `${doc.entityType}_search_index`,
      _id: doc.id,
      _source: doc,
    })),
  },
  aggregations: Object.fromEntries(
    AGGREGATED.map((field) => [
      `sterms#${field}`,
      { buckets: buckets(docs, field) },
    ])
  ),
});

const pageOf = <T,>(items: T[], limit: number, offset: number) => ({
  data: items.slice(offset, offset + limit),
  paging: { total: items.length, limit, offset },
});

const result = (
  assets: EntityReference[],
  failures: Map<string, string>
): BulkOperationResult => {
  const passed = assets.filter((a) => !failures.has(a.id));
  const failed = assets.filter((a) => failures.has(a.id));
  let status = Status.PartialSuccess;
  if (failed.length === 0) {
    status = Status.Success;
  } else if (passed.length === 0) {
    status = Status.Failure;
  }

  return {
    dryRun: false,
    status,
    numberOfRowsProcessed: assets.length,
    numberOfRowsPassed: passed.length,
    numberOfRowsFailed: failed.length,
    successRequest: passed.map((request) => ({ request })),
    failedRequest: failed.map((request) => ({
      request,
      message: failures.get(request.id),
    })),
  };
};

export interface PortsServer {
  assets: () => Asset[];
  inputPorts: () => string[];
  outputPorts: () => string[];
  /** Each `PUT …/{inputPorts,outputPorts,assets}/{add,remove}` the page sent. */
  writes: { path: string; body: BulkAssets }[];
  /** Each search the page sent. */
  searches: URLSearchParams[];
  /** Each port list read (`inputPorts`/`outputPorts`) the page sent. */
  portReads: { kind: 'input' | 'output'; params: URLSearchParams }[];
}

export interface PortsSetup {
  /** Every asset the search index holds. */
  catalog: Asset[];
  /** Ids of `catalog` assets that belong to the data product. */
  members?: string[];
  inputPorts?: string[];
  outputPorts?: string[];
}

/**
 * The data product page over one product: the product, its ports (portsView,
 * paged lists, add/remove with DataProductRepository's port rules), its assets
 * (add/remove; removing an asset also drops it from the output ports, as
 * `bulkRemoveAssets` does) and the search index the pickers and the Assets tab
 * query.
 */
export const serveDataProductPorts = ({
  catalog,
  members = [],
  inputPorts = [],
  outputPorts = [],
}: PortsSetup): PortsServer => {
  const store = new Map(
    catalog.map((a) => [
      a.id,
      { ...a, dataProducts: members.includes(a.id) ? [PRODUCT_REF] : [] },
    ])
  );
  const ports = { input: [...inputPorts], output: [...outputPorts] };
  const isMember = (id: string) =>
    store.get(id)?.dataProducts.some((d) => d.id === PRODUCT.id) ?? false;
  const portEntities = (kind: 'input' | 'output') =>
    ports[kind].flatMap((id) => store.get(id) ?? []);

  const server: PortsServer = {
    assets: () => [...store.values()],
    inputPorts: () => [...ports.input],
    outputPorts: () => [...ports.output],
    writes: [],
    searches: [],
    portReads: [],
  };

  serveEntity('dataProducts', {
    ...PRODUCT,
    assets: members.map((id) => ({
      id,
      type: store.get(id)?.entityType ?? 'table',
    })),
  });

  const readBody = async (request: Request, path: string) => {
    const body = (await request.json()) as BulkAssets;
    server.writes.push({ path, body });

    return body.assets ?? [];
  };

  const respond = (assets: EntityReference[], failures: Map<string, string>) =>
    HttpResponse.json(result(assets, failures), {
      status: failures.size === assets.length && assets.length ? 400 : 200,
    });

  // A quick filter's options: the field's values among the assets the
  // facet's query filter matches, narrowed by the typed `.*text.*`.
  const aggregate = (field: string, value: string, q: string) => {
    const include = new RegExp(`^${value}$`, 'i');
    const query = q.startsWith('{')
      ? (JSON.parse(q) as { query?: Clause }).query
      : undefined;
    const docs = [...store.values()].filter(
      (doc) => !query || matches(doc, query)
    );

    return HttpResponse.json({
      hits: { total: { value: 0 }, hits: [] },
      aggregations: {
        [`sterms#${field}`]: {
          buckets: buckets(docs, field).filter(({ key }) => include.test(key)),
        },
      },
    });
  };

  const addPorts =
    (kind: 'input' | 'output') =>
    async ({ request }: { request: Request }) => {
      const assets = await readBody(request, `${kind}Ports/add`);
      const opposite = kind === 'input' ? 'output' : 'input';
      const failures = new Map<string, string>();
      assets.forEach(({ id }) => {
        const fqn = store.get(id)?.fullyQualifiedName;
        if (ports[opposite].includes(id)) {
          failures.set(
            id,
            `Asset '${fqn}' is already an ${opposite} port of this data product; an asset cannot be both an input and an output port`
          );
        } else if (kind === 'output' && !isMember(id)) {
          failures.set(
            id,
            `Asset '${fqn}' must belong to the data product before it can be added as an output port`
          );
        }
      });
      assets
        .filter(({ id }) => !failures.has(id) && !ports[kind].includes(id))
        .forEach(({ id }) => ports[kind].push(id));

      return respond(assets, failures);
    };

  const removePorts =
    (kind: 'input' | 'output') =>
    async ({ request }: { request: Request }) => {
      const assets = await readBody(request, `${kind}Ports/remove`);
      const ids = new Set(assets.map((a) => a.id));
      ports[kind] = ports[kind].filter((id) => !ids.has(id));

      return respond(assets, new Map());
    };

  const listPorts =
    (kind: 'input' | 'output') =>
    ({ request }: { request: Request }) => {
      const params = new URL(request.url).searchParams;
      server.portReads.push({ kind, params });

      return HttpResponse.json(
        pageOf(
          portEntities(kind),
          Number(params.get('limit') ?? 50),
          Number(params.get('offset') ?? 0)
        )
      );
    };

  worker.use(
    http.get('/api/v1/dataProducts/name/:fqn/portsView', ({ request }) => {
      const params = new URL(request.url).searchParams;
      const of = (kind: 'input' | 'output') =>
        pageOf(
          portEntities(kind),
          Number(params.get(`${kind}Limit`) ?? 50),
          Number(params.get(`${kind}Offset`) ?? 0)
        );

      return HttpResponse.json({
        entity: PRODUCT_REF,
        inputPorts: of('input'),
        outputPorts: of('output'),
      });
    }),
    http.get('/api/v1/dataProducts/name/:fqn/inputPorts', listPorts('input')),
    http.get('/api/v1/dataProducts/name/:fqn/outputPorts', listPorts('output')),
    http.put('/api/v1/dataProducts/:fqn/inputPorts/add', addPorts('input')),
    http.put('/api/v1/dataProducts/:fqn/outputPorts/add', addPorts('output')),
    http.put(
      '/api/v1/dataProducts/:fqn/inputPorts/remove',
      removePorts('input')
    ),
    http.put(
      '/api/v1/dataProducts/:fqn/outputPorts/remove',
      removePorts('output')
    ),
    http.put('/api/v1/dataProducts/:fqn/assets/remove', async ({ request }) => {
      const assets = await readBody(request, 'assets/remove');
      const ids = new Set(assets.map((a) => a.id));
      ids.forEach((id) => {
        const doc = store.get(id);
        if (doc) {
          store.set(id, { ...doc, dataProducts: [] });
        }
      });
      // DataProductRepository#bulkRemoveAssets drops the removed assets'
      // output ports in the same call.
      ports.output = ports.output.filter((id) => !ids.has(id));

      return respond(assets, new Map());
    }),
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      server.searches.push(params);
      const index = params.get('index') ?? '';
      const filter = params.get('query_filter');
      const query = filter
        ? (JSON.parse(filter) as { query?: Clause }).query
        : undefined;
      const docs = ['all', 'dataAsset'].includes(index)
        ? [...store.values()].filter(
            (doc) =>
              !doc.deleted &&
              matchesText(doc, params.get('q') ?? '') &&
              (!query || matches(doc, query))
          )
        : [];

      return HttpResponse.json(
        searchResponse(
          docs,
          Number(params.get('size') ?? 10),
          Number(params.get('from') ?? 0)
        )
      );
    }),
    http.get('/api/v1/search/aggregate', ({ request }) => {
      const params = new URL(request.url).searchParams;

      return aggregate(
        params.get('field') ?? '',
        params.get('value') ?? '.*',
        params.get('q') ?? ''
      );
    }),
    // The asset pickers post it: their filter can list every linked asset id.
    http.post('/api/v1/search/aggregate', async ({ request }) => {
      const body = (await request.json()) as {
        fieldName?: string;
        fieldValue?: string;
        query?: string;
      };

      return aggregate(
        body.fieldName ?? '',
        body.fieldValue ?? '.*',
        body.query ?? ''
      );
    }),
    // The summary panel a port or asset opens.
    http.get('/api/v1/:collection/name/:fqn', ({ params }) => {
      const doc = [...store.values()].find(
        (a) => a.fullyQualifiedName === params.fqn
      );

      return doc ? HttpResponse.json(doc) : undefined;
    }),
    http.get('/api/v1/lineage/getPaginationInfo', () =>
      HttpResponse.json({ upstreamDepthInfo: [], downstreamDepthInfo: [] })
    ),
    http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
      HttpResponse.json(EMPTY_LIST)
    )
  );

  return server;
};

/** A test that mounts the data product page: cold lazy chunks need room. */
export const TIMEOUT = { timeout: scaled(90_000) };

/** An asset's card, in a port list, a picker or the Assets tab. */
export const card = (a: Asset, within?: Locator) =>
  (within ?? page).getByTestId(`table-data-card_${a.fullyQualifiedName}`);

/** Serves `setup` and opens the data product on `tab`, with the toast host. */
export const openDataProduct = async (
  setup: PortsSetup,
  tab: 'input_output_ports' | 'assets'
): Promise<PortsServer> => {
  const server = serveDataProductPorts(setup);
  await renderApp(
    `/dataProduct/${PRODUCT.fullyQualifiedName}/${tab}`,
    undefined,
    {
      wrap: (app) => (
        <>
          <ToastProvider />
          {app}
        </>
      ),
    }
  );

  return server;
};

/** The four assets the Playwright quick-filter matrix seeded: one table carries Tier1. */
export const seededForQuickFilters = () => {
  const tiered = asset('table', 1, { tier: 'Tier.Tier1' });
  const plain = asset('table', 2);
  const all = [tiered, plain, asset('topic', 1), asset('dashboard', 1)];

  return { tiered, plain, all };
};

/**
 * The asset picker's quick filters (playwright/utils/assetDrawerQuickFilter.ts):
 * the popover's search filters its options, Close discards a staged pick,
 * Update narrows the list, and a second filter intersects with the first.
 * `open` opens the picker over `assets.all`; returns the last query filter.
 */
export const runAssetDrawerQuickFilterMatrix = async (
  server: Pick<PortsServer, 'searches'>,
  open: () => Promise<void>,
  { tiered, plain, all }: ReturnType<typeof seededForQuickFilters>
) => {
  const drawer = () => page.getByTestId('asset-selection-modal');
  const popover = () => page.getByTestId('drop-down-menu');
  const trigger = (key: string) => page.getByTestId(`search-dropdown-${key}`);
  const badge = (key: string) => trigger(key).getByTestId('filter-count-badge');
  const openFilter = async (key: string) => {
    await userEvent.click(trigger(key));

    await expect.element(popover()).toBeVisible();
  };
  const listed = () =>
    [
      ...drawer()
        .element()
        .querySelectorAll('[data-testid^="table-data-card_"]'),
    ]
      .map((el) =>
        el.getAttribute('data-testid')?.replace('table-data-card_', '')
      )
      .sort();
  const fqns = (...assets: Asset[]) =>
    assets.map((a) => a.fullyQualifiedName).sort();
  const lastFilter = () => server.searches.at(-1)?.get('query_filter') ?? '';

  await open();

  await expect.poll(listed).toEqual(fqns(...all));

  // The popover is interactive and its search filters its options.
  await openFilter('entityType');

  await expect.element(popover().getByTestId('table')).toBeVisible();
  await expect.element(popover().getByTestId('topic')).toBeVisible();

  await userEvent.fill(popover().getByRole('textbox'), 'table');

  await expect.element(popover().getByTestId('table')).toBeVisible();
  await expect.element(popover().getByTestId('topic')).not.toBeInTheDocument();

  await userEvent.fill(
    popover().getByRole('textbox'),
    'a-non-existent-option-value'
  );

  await expect.element(popover()).toHaveTextContent(/no data available/i);

  await userEvent.click(popover().getByTestId('close-btn'));

  await expect.element(popover()).not.toBeInTheDocument();

  // Close discards the staged selection.
  await openFilter('entityType');
  await userEvent.click(popover().getByTestId('dashboard'));
  await userEvent.click(popover().getByTestId('close-btn'));

  await expect.element(popover()).not.toBeInTheDocument();
  await expect.element(badge('entityType')).not.toBeInTheDocument();
  expect(listed()).toEqual(fqns(...all));

  // Selecting a type and Update narrows the list to it.
  await openFilter('entityType');
  await userEvent.click(popover().getByTestId('table'));
  await userEvent.click(popover().getByTestId('update-btn'));

  await expect.element(popover()).not.toBeInTheDocument();
  await expect.element(badge('entityType')).toHaveTextContent('1');
  await expect.poll(listed).toEqual(fqns(tiered, plain));
  expect(lastFilter()).toContain('{"term":{"entityType":"table"}}');

  // A second filter intersects with the first.
  await openFilter('tier.tagFQN');
  await userEvent.click(popover().getByTestId('Tier.Tier1'));
  await userEvent.click(popover().getByTestId('update-btn'));

  await expect.element(popover()).not.toBeInTheDocument();
  await expect.poll(listed).toEqual(fqns(tiered));

  const filter = lastFilter();

  expect(filter).toContain('{"term":{"entityType":"table"}}');
  expect(filter).toContain('{"term":{"tier.tagFQN":"Tier.Tier1"}}');

  return filter;
};
