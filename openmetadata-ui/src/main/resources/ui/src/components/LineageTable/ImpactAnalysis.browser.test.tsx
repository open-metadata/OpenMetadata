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
 * playwright/e2e/Features/ImpactAnalysis.spec.ts: the Impact Analysis table
 * of a table's Lineage tab over a graph of mixed entity types: what it asks
 * the lineage endpoints for (direction, depth bounds, column_filter), the rows
 * and counts it draws for each direction and level, its columns, the lineage
 * config, the node-depth menu and the URL state. The quick filters and the
 * search box are LineageTable.browser.test.tsx's; which nodes, counts and
 * column pairs the server returns for a filter is the lineage Java ITs' job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { EdgeDetails } from '../../interface/lineage.interface';
import {
  columnEdge,
  LineageDoc,
  lineageImpactUrl,
  LineageNode,
  lineageTable,
  LINEAGE_ROOT,
  serveLineage,
} from '../../test/browser/fixtures/lineage';
import { worker } from '../../test/browser/msw';
import { currentUrl, renderApp } from '../../test/browser/renderWithApp';
import { scaled } from '../../test/browser/timeouts';

const ROOT: LineageDoc = {
  id: LINEAGE_ROOT.id ?? '',
  type: 'table',
  name: LINEAGE_ROOT.name,
  fullyQualifiedName: LINEAGE_ROOT.fullyQualifiedName ?? '',
};

/** A search document names its type in `entityType` too; rows link and hover by it. */
const indexed = (doc: LineageDoc) =>
  ({ ...doc, entityType: doc.type } as LineageDoc);

const asset = (
  n: number,
  type: string,
  name: string,
  serviceType: string,
  fields: Partial<LineageDoc> = {}
): LineageDoc =>
  indexed({
    id: `00000000-0000-4000-8000-0000000002${String(n).padStart(2, '0')}`,
    type,
    name,
    displayName: name,
    fullyQualifiedName: `pw_${serviceType.toLowerCase()}.${name}`,
    serviceType,
    ...fields,
  });

const SALES = indexed(
  lineageTable(1, 'sales_mart', { tier: { tagFQN: 'Tier.Tier1' } })
);
const EVENTS = asset(2, 'topic', 'order_events', 'Kafka', {
  domains: [
    {
      id: '00000000-0000-4000-8000-0000000000d3',
      name: 'Sales',
      fullyQualifiedName: 'Sales',
      displayName: 'Sales',
      type: 'domain',
    },
  ],
});
const MODEL = asset(3, 'dashboardDataModel', 'orders_model', 'Looker');
const FLOW = asset(4, 'pipeline', 'orders_etl', 'Airflow', {
  ownerDisplayName: ['Aaron Johnson'],
});
const FORECAST = asset(5, 'mlmodel', 'orders_forecast', 'Mlflow');
const REPORT = indexed(lineageTable(6, 'sales_report'));
const BOARD = asset(7, 'dashboard', 'orders_board', 'Looker');
const BOARD_SOURCE = indexed(lineageTable(8, 'board_seed'));

const DOWNSTREAM: LineageNode[] = [
  { doc: SALES, depth: 1 },
  { doc: EVENTS, depth: 1 },
  { doc: MODEL, depth: 1 },
  { doc: FLOW, depth: 1 },
  { doc: FORECAST, depth: 1 },
  { doc: REPORT, depth: 2 },
];
const UPSTREAM: LineageNode[] = [
  { doc: BOARD, depth: 1 },
  { doc: BOARD_SOURCE, depth: 2 },
];

/** Three source columns into `x`, two into `y`: five column pairs. */
const COLUMN_PAIRS: Array<[string, string]> = [
  ['order_id', 'x'],
  ['amount', 'x'],
  ['customer_id', 'x'],
  ['region', 'y'],
  ['customer_id', 'y'],
];
const rowKeyOf = (
  [from, to]: [string, string],
  source: LineageDoc,
  target: LineageDoc
) => `${source.fullyQualifiedName}.${from}->${target.fullyQualifiedName}.${to}`;

const FACETS = {
  'tier.tagFQN': ['Tier.Tier1'],
  'tags.tagFQN': ['PII.Sensitive'],
  glossaryTags: ['Business.Revenue'],
};

/** Records every request to `path` and lets the fixture's handler answer it. */
const record = (path: string) => {
  const urls: URL[] = [];
  worker.use(
    http.get(path, ({ request }) => {
      urls.push(new URL(request.url));
    })
  );

  return urls;
};

const serveDownstream = (columnEdges: EdgeDetails[] = []) =>
  serveLineage({
    downstream: DOWNSTREAM,
    upstream: UPSTREAM,
    facets: FACETS,
    columnEdges,
  });

const rowKeys = () =>
  [
    ...page
      .getByTestId('lineage-card-table')
      .element()
      .querySelectorAll('[data-row-key]'),
  ].map((row) => row.getAttribute('data-row-key'));

const fqns = (nodes: LineageNode[]) =>
  nodes.map(({ doc }) => doc.fullyQualifiedName);

const last = (urls: URL[]) => urls[urls.length - 1];

const radio = (name: string) => page.getByRole('radio', { name });

const open = async (query?: string) => {
  const screen = await renderApp(
    query
      ? lineageImpactUrl(query)
      : `/table/${encodeURIComponent(
          ROOT.fullyQualifiedName
        )}/lineage?mode=impact_analysis`
  );

  await expect
    .element(page.getByTestId('lineage-card-table'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();

  return screen;
};

/** Saves upstream/downstream depths in the Lineage config dialog. */
const configure = async (upstream: number, downstream: number) => {
  await userEvent.click(page.getByTestId('lineage-config'));
  const dialog = page.getByRole('dialog');

  await expect.element(dialog).toBeVisible();

  await userEvent.fill(dialog.getByTestId('field-upstream'), String(upstream));
  await userEvent.fill(
    dialog.getByTestId('field-downstream'),
    String(downstream)
  );
  await userEvent.click(dialog.getByRole('button', { name: 'OK' }));

  await expect.element(dialog).not.toBeInTheDocument();
};

const toLevel = async (level: 'Column Level' | 'Asset Level') => {
  await userEvent.click(page.getByTestId('impact-on-dropdown'));
  await userEvent.click(page.getByRole('menuitemradio', { name: level }));
};

const headers = () =>
  [
    ...page
      .getByTestId('lineage-card-table')
      .element()
      .querySelectorAll('thead th'),
  ].map((th) => th.textContent?.trim());

describe('Impact analysis on a table’s Lineage tab', () => {
  test(
    'the radios count the entities of every type in each direction',
    async () => {
      serveDownstream();
      await open();

      await expect.element(radio('Downstream')).toHaveTextContent('6');

      await userEvent.click(radio('Upstream'));

      await expect.element(radio('Upstream')).toHaveTextContent('2');
    },
    scaled(90_000)
  );

  test(
    'a lineage config change asks for the entity type, its depths and the pagination info',
    async () => {
      const { entityCount } = serveDownstream();
      await open();

      await expect.poll(rowKeys).toHaveLength(6);

      const before = entityCount.length;

      await configure(5, 3);

      await expect.poll(() => entityCount.length).toBeGreaterThan(before);

      const params = last(entityCount).searchParams;

      expect(params.get('entityType')).toBe('table');
      expect(params.get('fqn')).toBe(ROOT.fullyQualifiedName);
      expect(params.get('upstreamDepth')).toBe('5');
      expect(params.get('downstreamDepth')).toBe('3');
      expect(params.get('nodeDepth')).toBe('3');
      expect(params.get('maxDepth')).toBe(params.get('nodeDepth'));
      expect(params.get('include_pagination_info')).toBe('true');
    },
    scaled(90_000)
  );

  test(
    'each direction lists its assets of every type, deeper ones once the config reaches them',
    async () => {
      serveDownstream();
      await open('dir=Downstream&depth=1&pageSize=15');

      await expect
        .poll(rowKeys)
        .toEqual(fqns(DOWNSTREAM.filter(({ depth }) => depth === 1)));

      for (const { doc } of DOWNSTREAM.filter(({ depth }) => depth === 1)) {
        await expect
          .element(
            page
              .getByTestId('lineage-card-table')
              .getByRole('link', { name: doc.name, exact: true })
          )
          .toBeVisible();
      }

      await configure(2, 2);

      await expect.poll(rowKeys).toEqual(fqns(DOWNSTREAM));

      await userEvent.click(radio('Upstream'));

      await expect.poll(rowKeys).toEqual(fqns(UPSTREAM));
      await expect
        .element(
          page
            .getByTestId('lineage-card-table')
            .getByRole('link', { name: BOARD.name, exact: true })
        )
        .toBeVisible();
    },
    scaled(90_000)
  );

  test(
    'the depth column shows each row’s node depth',
    async () => {
      serveDownstream();
      await open('dir=Downstream&depth=2&pageSize=15');

      await expect.poll(rowKeys).toHaveLength(6);

      const depths = [
        ...page
          .getByTestId('lineage-card-table')
          .element()
          .querySelectorAll('tbody tr[data-row-key] td:nth-child(2)'),
      ].map((cell) => cell.textContent);

      expect(depths).toEqual(['1', '1', '1', '1', '1', '2']);
    },
    scaled(90_000)
  );

  test(
    'the asset table shows Name, Node Depth and Owners, each name a link',
    async () => {
      serveDownstream();
      await open();

      await expect.poll(rowKeys).toHaveLength(6);

      expect(headers()).toEqual(
        expect.arrayContaining(['Name', 'Node Depth', 'Owners'])
      );

      const firstName = page
        .getByTestId('lineage-card-table')
        .element()
        .querySelector('tbody tr[data-row-key] td:first-child a');

      expect(firstName?.textContent).toBe(SALES.name);
      expect(firstName?.getAttribute('href')).toContain(
        SALES.fullyQualifiedName
      );
    },
    scaled(90_000)
  );

  test(
    'hovering an asset’s name opens its hover card with its owners',
    async () => {
      serveDownstream();
      const sales = {
        ...LINEAGE_ROOT,
        id: SALES.id,
        name: SALES.name,
        fullyQualifiedName: SALES.fullyQualifiedName,
      };
      worker.use(
        // The card reads the table's latest profile for its row count.
        http.get('/api/v1/tables/:fqn/tableProfile/latest', () =>
          HttpResponse.json(sales)
        ),
        http.get('/api/v1/tables/name/:fqn', ({ params }) =>
          params.fqn === SALES.fullyQualifiedName
            ? HttpResponse.json({
                ...sales,
                owners: [
                  {
                    id: '00000000-0000-4000-8000-000000000301',
                    type: 'user',
                    name: 'aaron',
                    displayName: 'Aaron Johnson',
                  },
                ],
              })
            : undefined
        )
      );
      await open();

      await userEvent.hover(
        page
          .getByTestId('lineage-card-table')
          .getByRole('link', { name: SALES.name, exact: true })
      );
      const card = page.getByTestId('context-card');

      await expect.element(card).toBeVisible();
      await expect
        .element(page.getByTestId('context-card-title'))
        .toHaveTextContent(SALES.name);
      await expect
        .element(page.getByTestId('context-card-row-owners'))
        .toHaveTextContent(/Aaron Johnson/);
    },
    scaled(90_000)
  );

  test(
    'Tab from an asset in the grid enters its hover card, past the grid’s own Tab handling',
    async () => {
      serveDownstream();
      const sales = {
        ...LINEAGE_ROOT,
        id: SALES.id,
        name: SALES.name,
        fullyQualifiedName: SALES.fullyQualifiedName,
      };
      worker.use(
        http.get('/api/v1/tables/:fqn/tableProfile/latest', () =>
          HttpResponse.json(sales)
        ),
        http.get('/api/v1/tables/name/:fqn', ({ params }) =>
          params.fqn === SALES.fullyQualifiedName
            ? HttpResponse.json({
                ...sales,
                tags: [
                  {
                    tagFQN: 'PII.Sensitive',
                    name: 'Sensitive',
                    source: 'Classification',
                    labelType: 'Manual',
                    state: 'Confirmed',
                  },
                ],
              })
            : undefined
        )
      );
      await open();
      const asset = page
        .getByTestId('lineage-card-table')
        .getByRole('link', { name: SALES.name, exact: true });

      await expect.element(asset).toBeVisible();

      // The grid has one Tab stop, a row or the cell last focused; the arrows
      // move from there to the asset's link.
      asset.element().focus();
      await userEvent.tab({ shift: true });
      await userEvent.tab();
      for (
        let step = 0;
        step < 3 && document.activeElement !== asset.element();
        step++
      ) {
        await userEvent.keyboard('{ArrowRight}');
      }

      await expect.element(asset).toHaveFocus();
      await expect
        .element(page.getByRole('link', { name: 'PII.Sensitive' }), {
          timeout: scaled(5_000),
        })
        .toBeVisible();

      await userEvent.tab();

      await expect
        .element(page.getByRole('link', { name: 'PII.Sensitive' }))
        .toHaveFocus();
    },
    scaled(90_000)
  );

  test(
    'switching direction and back keeps the rows of the direction',
    async () => {
      serveDownstream();
      await open();
      await configure(2, 2);

      await expect.poll(rowKeys).toEqual(fqns(DOWNSTREAM));

      await userEvent.click(radio('Upstream'));

      await expect.poll(rowKeys).toEqual(fqns(UPSTREAM));

      await userEvent.click(radio('Downstream'));

      await expect.poll(rowKeys).toEqual(fqns(DOWNSTREAM));
    },
    scaled(90_000)
  );

  test(
    'the node depth picked in full screen stays in the URL after leaving it and after a reload',
    async () => {
      const { entityCount } = serveDownstream();
      const screen = await open();

      await expect.poll(rowKeys).toHaveLength(6);

      const nodeDepth = page.getByRole('button', { name: /Node Depth:/ });

      await userEvent.click(page.getByTestId('filters-button'));

      await expect.poll(currentUrl).toMatch(/fullscreen=true/);
      await expect.element(nodeDepth).toHaveTextContent(/Node Depth:\s*3$/);

      await userEvent.click(nodeDepth);
      await userEvent.click(
        page.getByRole('menuitemradio', { name: '1', exact: true })
      );

      await expect.poll(currentUrl).toMatch(/depth=1/);
      await expect
        .poll(() => last(entityCount).searchParams.get('nodeDepth'))
        .toBe('1');
      await expect.element(nodeDepth).toHaveTextContent(/Node Depth:\s*1$/);

      await userEvent.click(
        page
          .getByTestId('lineage-card-table')
          .getByLabelText('Exit Full Screen')
      );

      await expect.poll(currentUrl).toMatch(/fullscreen=false/);
      expect(currentUrl()).toMatch(/depth=1/);
      await expect.element(nodeDepth).toHaveTextContent(/Node Depth:\s*1$/);

      const url = currentUrl();
      await screen.unmount();
      const requestsBefore = entityCount.length;
      await renderApp(url);

      await expect
        .poll(() => entityCount.slice(requestsBefore).map((u) => u.search))
        .not.toHaveLength(0);
      expect(
        last(entityCount).searchParams.get('nodeDepth'),
        'the reloaded page asks for the depth in its URL'
      ).toBe('1');
      expect(currentUrl()).toMatch(/depth=1/);
    },
    scaled(90_000)
  );

  test(
    'going to column level and back to asset level clears the quick filters',
    async () => {
      const { entityCount } = serveDownstream([
        columnEdge(SALES, COLUMN_PAIRS),
      ]);
      await open();

      await expect.poll(rowKeys).toHaveLength(6);

      await userEvent.click(page.getByTestId('filters-button'));
      await userEvent.click(page.getByTestId('search-dropdown-Tier'));
      await userEvent.click(
        page.getByTestId('drop-down-menu').getByTestId('Tier.Tier1')
      );
      await userEvent.click(page.getByTestId('update-btn'));

      await expect.poll(rowKeys).toEqual([SALES.fullyQualifiedName]);

      await toLevel('Column Level');

      await expect.poll(rowKeys).toHaveLength(COLUMN_PAIRS.length);

      const requestsBeforeAssetLevel = entityCount.length;
      await toLevel('Asset Level');

      await expect.poll(rowKeys).toHaveLength(6);
      // The unfiltered rows loaded on open come back from the lineage cache.
      expect(entityCount).toHaveLength(requestsBeforeAssetLevel);
    },
    scaled(90_000)
  );
});

describe('Impact analysis at column level', () => {
  test(
    'the column table shows its source and impacted columns',
    async () => {
      serveDownstream([columnEdge(SALES, COLUMN_PAIRS)]);
      await open();
      await toLevel('Column Level');

      await expect.poll(rowKeys).toHaveLength(COLUMN_PAIRS.length);

      expect(headers()).toEqual(
        expect.arrayContaining([
          'Source',
          'Source Columns',
          'Impacted',
          'Impacted Columns',
          'Node Depth',
        ])
      );
    },
    scaled(90_000)
  );

  test(
    'downstream lists one row per column pair and counts them, without the pagination info',
    async () => {
      const paginationInfo = record('/api/v1/lineage/getPaginationInfo');
      const { directional } = serveDownstream([
        columnEdge(SALES, COLUMN_PAIRS),
      ]);
      await open();
      await toLevel('Column Level');

      await expect
        .poll(rowKeys)
        .toEqual(COLUMN_PAIRS.map((pair) => rowKeyOf(pair, ROOT, SALES)));
      expect(last(directional).pathname).toBe(
        '/api/v1/lineage/getLineage/Downstream'
      );

      for (const [from, to] of COLUMN_PAIRS) {
        const row = page
          .getByRole('row')
          .filter({
            has: page.getByRole('gridcell', { name: from, exact: true }),
          })
          .filter({
            has: page.getByRole('gridcell', { name: to, exact: true }),
          });

        await expect
          .element(row.getByRole('gridcell', { name: from, exact: true }))
          .toBeVisible();
        await expect
          .element(row.getByRole('gridcell', { name: to, exact: true }))
          .toBeVisible();
      }

      await expect.element(radio('Downstream')).toHaveTextContent('5');

      await userEvent.click(radio('Upstream'));

      await expect.element(radio('Upstream')).toHaveTextContent('0');
      expect(paginationInfo).toHaveLength(0);
    },
    scaled(90_000)
  );

  test(
    'on the impacted table, Upstream asks for the upstream depth only and lists the pairs',
    async () => {
      const source = lineageTable(9, 'orders_source');
      const { directional } = serveLineage({
        upstream: [{ doc: source, depth: 1 }],
        columnEdges: [columnEdge(ROOT, COLUMN_PAIRS, source)],
      });
      await open();
      await configure(2, 2);
      await toLevel('Column Level');

      await expect
        .poll(() => last(directional)?.pathname)
        .toBe('/api/v1/lineage/getLineage/Downstream');

      expect(last(directional).searchParams.get('upstreamDepth')).toBe('0');
      expect(last(directional).searchParams.get('downstreamDepth')).toBe('2');
      await expect.element(radio('Downstream')).toHaveTextContent('0');
      expect(rowKeys()).toEqual([]);

      await userEvent.click(radio('Upstream'));

      await expect
        .poll(rowKeys)
        .toEqual(COLUMN_PAIRS.map((pair) => rowKeyOf(pair, source, ROOT)));
      expect(last(directional).pathname).toBe(
        '/api/v1/lineage/getLineage/Upstream'
      );
      expect(last(directional).searchParams.get('upstreamDepth')).toBe('2');
      expect(last(directional).searchParams.get('downstreamDepth')).toBe('0');
      await expect.element(radio('Upstream')).toHaveTextContent('5');
    },
    scaled(90_000)
  );

  test(
    'the search box filters the pairs by column name',
    async () => {
      const { directional } = serveDownstream([
        columnEdge(SALES, COLUMN_PAIRS),
      ]);
      await open();
      await toLevel('Column Level');

      await expect.poll(rowKeys).toHaveLength(COLUMN_PAIRS.length);

      await userEvent.fill(page.getByTestId('searchbar'), 'customer_id');

      await expect
        .poll(rowKeys)
        .toEqual(
          COLUMN_PAIRS.filter(([from]) => from === 'customer_id').map((pair) =>
            rowKeyOf(pair, ROOT, SALES)
          )
        );
      expect(last(directional).searchParams.get('column_filter')).toBe(
        'columnName:customer_id'
      );
      expect(last(directional).searchParams.get('query_filter')).toBeNull();
    },
    scaled(90_000)
  );

  test.each([
    ['Tag', 'PII.Sensitive', 'tag:PII.Sensitive'],
    ['Glossary Terms', 'Business.Revenue', 'glossary:Business.Revenue'],
  ])(
    'the %s filter is sent as column_filter',
    async (label, option, expected) => {
      const { directional } = serveDownstream([
        columnEdge(SALES, COLUMN_PAIRS),
      ]);
      await open();
      await toLevel('Column Level');

      await expect.poll(rowKeys).toHaveLength(COLUMN_PAIRS.length);

      await userEvent.click(page.getByTestId('filters-button'));
      await userEvent.click(page.getByTestId(`search-dropdown-${label}`));
      await userEvent.click(
        page.getByTestId('drop-down-menu').getByTestId(option)
      );
      await userEvent.click(page.getByTestId('update-btn'));

      await expect
        .poll(() => last(directional).searchParams.get('column_filter'))
        .toBe(expected);
      expect(last(directional).pathname).toBe(
        '/api/v1/lineage/getLineage/Downstream'
      );
      expect(last(directional).searchParams.get('query_filter')).toBeNull();
    },
    scaled(90_000)
  );
});
