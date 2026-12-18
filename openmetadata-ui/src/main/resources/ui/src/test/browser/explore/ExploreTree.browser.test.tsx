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
 * The Explore page's browse tree.
 *
 * playwright/e2e/Pages/ExploreBrowse.spec.ts, every test but the result-card
 * breadcrumbs (ExploreResults.browser.test.tsx): drilling the database and
 * dashboard hierarchies, the Data Assets filter on leaves and counts, browse
 * chips and `browsePath`, the service-type drill-down, the selection kept
 * across selects, chip removals and reloads, and the Governance leaves.
 *
 * playwright/e2e/Pages/ExploreTree.spec.ts: "Explore Tree", "Verify
 * Database and Database Schema available in explore tree", "Verify
 * charts are visible in explore tree", "Verify columns are visible in
 * explore tree hierarchy" and "Clicking Columns node filters search
 * results to show only columns".
 *
 * Real page; only the network is mocked. The tree's aggregations are answered
 * from a small asset list filtered by each request's own filter, so a count
 * only follows a filter the page actually sent. That the real index counts
 * and filters these documents so is the search server's concern.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import {
  Explore,
  isResultsSearch,
  openExplore,
  serveExplore,
} from '../advanced-search/queryBuilder';
import { uid } from '../fixtures/entities';
import { matchesQueryFilter, TermsBucket, valuesAt } from '../fixtures/search';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

/** One indexed document, shaped like the index's, or (with `count`) that many alike. */
interface Asset {
  entityType: string;
  serviceType?: string;
  service?: { displayName: string };
  database?: { displayName: string };
  databaseSchema?: { displayName: string };
  count?: number;
}

const DB_SERVICE = '0-pw-database-service';
const DB_SERVICE_2 = '0-pw-database-service-two';
const DB = 'pw_database';
const DB_2 = 'pw_database_two';
const SCHEMA = 'pw_schema';
const SCHEMA_2 = 'pw_schema_two';
const DASHBOARD_SERVICE = '0-pw-dashboard-service';
const CHART = {
  id: uid('4d5e6f70', 1),
  name: 'pw_revenue_chart',
  displayName: 'pw_revenue_chart',
  fullyQualifiedName: `${DASHBOARD_SERVICE}.pw_revenue_chart`,
  entityType: 'chart',
  service: {
    id: uid('4d5e6f70', 2),
    type: 'dashboardService',
    name: DASHBOARD_SERVICE,
    fullyQualifiedName: DASHBOARD_SERVICE,
  },
};

/**
 * Columns, nested ones included. The column index holds one document per
 * column (ColumnSearchIndexIT#nestedColumnsAreIndexedOneDocEach), so the mock
 * serves the flat count as the Columns bucket.
 */
const COLUMN_TREE = [
  { name: 'id' },
  { name: 'address', children: [{ name: 'street' }, { name: 'city' }] },
  {
    name: 'contact',
    children: [{ name: 'phone', children: [{ name: 'mobile' }] }],
  },
];
type ColumnNode = { name: string; children?: ColumnNode[] };
const flatCount = (columns: ColumnNode[]): number =>
  columns.reduce(
    (sum, column) => sum + 1 + flatCount(column.children ?? []),
    0
  );
const COLUMN_COUNT = flatCount(COLUMN_TREE);

const inSchema = (
  service: string,
  database: string,
  schema: string
): Asset[] => {
  const at = {
    serviceType: 'mysql',
    service: { displayName: service },
    database: { displayName: database },
  };

  return [
    { entityType: 'databaseSchema', ...at },
    { entityType: 'table', ...at, databaseSchema: { displayName: schema } },
    {
      entityType: 'tableColumn',
      ...at,
      databaseSchema: { displayName: schema },
      count: COLUMN_COUNT,
    },
  ];
};

const other = (
  entityType: string,
  serviceType?: string,
  service?: string
): Asset => ({
  entityType,
  ...(serviceType && { serviceType }),
  ...(service && { service: { displayName: service } }),
});

const ASSETS: Asset[] = [
  other('database', 'mysql', DB_SERVICE),
  ...inSchema(DB_SERVICE, DB, SCHEMA),
  other('database', 'mysql', DB_SERVICE_2),
  ...inSchema(DB_SERVICE_2, DB_2, SCHEMA_2),
  other('dashboard', 'superset', DASHBOARD_SERVICE),
  other('chart', 'superset', DASHBOARD_SERVICE),
  other('pipeline', 'airflow', 'pw_pipeline_service'),
  other('topic', 'kafka', 'pw_messaging_service'),
  other('mlmodel', 'mlflow', 'pw_mlmodel_service'),
  other('container', 's3', 'pw_storage_service'),
  other('searchIndex', 'elasticsearch', 'pw_search_service'),
  other('tag'),
  other('glossaryTerm'),
  other('metric'),
];

/** The tree's bucketed level fields. */
const FIELDS = [
  'entityType',
  'serviceType',
  'service.displayName.keyword',
  'database.displayName',
  'databaseSchema.displayName',
];

// A search carries its filter in `query_filter`, the tree's aggregate in `query`.
const aggregations = (params: URLSearchParams) => {
  const hits = ASSETS.filter((asset) =>
    matchesQueryFilter(asset, params.get('query_filter') ?? params.get('query'))
  );

  return Object.fromEntries(
    FIELDS.map((field) => {
      const counts = new Map<string, number>();
      hits.forEach((asset) => {
        const [key] = valuesAt(asset, field);
        if (key) {
          counts.set(key, (counts.get(key) ?? 0) + (asset.count ?? 1));
        }
      });

      return [
        field,
        [...counts].map(
          ([key, doc_count]): TermsBucket => ({ key, doc_count })
        ),
      ];
    })
  );
};

const title = (id: string) => page.getByTestId(`explore-tree-title-${id}`);
const row = (id: string) => page.getByRole('row').filter({ has: title(id) });
const badge = (id: string) => row(id).getByText(/^\d+$/);

// The Data Assets dropdown lists entityType.keyword, which the index lowercases.
const DATA_ASSET_KEYS = [
  'table',
  'tablecolumn',
  'glossaryterm',
  'tag',
  'metric',
];

const open = async (
  url = '/explore',
  results: Pick<
    Parameters<typeof serveExplore>[0] & object,
    'corpus' | 'counts'
  > = {}
) => {
  const explore = serveExplore({
    aggregations,
    values: DATA_ASSET_KEYS,
    ...results,
  });
  await openExplore(url);

  await expect
    .element(title('Databases'), { timeout: scaled(30_000) })
    .toBeVisible();

  return explore;
};

/**
 * Expands a collapsed node and waits for its children to load. A filter change
 * rebuilds the tree behind a spinner, so wait for the network to settle first:
 * a click on the row about to be replaced would be lost.
 */
const expand = async (id: string, child: string) => {
  await networkIdle();

  await expect.element(row(id)).toBeVisible();
  // A collapsed row whose children are not loaded yet carries no
  // aria-expanded at all, so assert it is not expanded rather than "false".
  await expect.element(row(id)).not.toHaveAttribute('aria-expanded', 'true');

  await userEvent.click(row(id).getByTestId('tree-expand-btn'));

  await expect.element(row(id)).toHaveAttribute('aria-expanded', 'true');
  await expect.element(title(child)).toBeVisible();
};

/**
 * A node already expanded: Databases, the Tables tab's default category (it
 * stays expanded through a filter rebuild), or one this test expanded.
 */
const expectExpanded = async (id: string, child: string) => {
  await expect.element(row(id)).toHaveAttribute('aria-expanded', 'true');
  await expect.element(title(child)).toBeVisible();
};

const drillToSchema = async (
  service = DB_SERVICE,
  db = DB,
  schema = SCHEMA
) => {
  await expectExpanded('Databases', 'mysql');
  await expand('mysql', service);
  await expand(service, db);
  await expand(db, schema);
  await expand(schema, 'table');
};

const browsePath = () =>
  new URLSearchParams(currentUrl().split('?')[1]).get('browsePath');

const expectSelected = (id: string, selected = true) =>
  selected
    ? expect.element(row(id)).toHaveAttribute('aria-selected', 'true')
    : expect.element(row(id)).not.toHaveAttribute('aria-selected', 'true');

const typeChip = (key: string) =>
  page.getByTestId(`remove-chip-entityType.keyword-${key}`);

const menu = () => page.getByTestId('drop-down-menu');

/** Opens the Data Assets dropdown and returns the option for `key`. */
const dataAssetOption = async (key: string) => {
  await userEvent.click(page.getByTestId('search-dropdown-Data Assets'));

  await expect.element(menu().getByTestId(key)).toBeVisible();

  return menu().getByTestId(key);
};

const closeMenu = async () => {
  await userEvent.keyboard('{Escape}');

  await expect.element(menu()).not.toBeInTheDocument();
};

const pickDataAsset = async (key: string) => {
  await userEvent.click(await dataAssetOption(key));
  await closeMenu();

  await expect.element(typeChip(key)).toBeVisible();
};

/** The latest results search, once one carries `clause`. */
const resultsFilterWith = async (explore: Explore, clause: object) => {
  const has = (q: URLSearchParams) =>
    isResultsSearch(q) &&
    (q.get('query_filter') ?? '').includes(JSON.stringify(clause));

  await expect.poll(() => explore.searches.some(has)).toBe(true);
};

const typeTerm = (key: string) => ({ term: { 'entityType.keyword': key } });

describe('Explore tree', suiteTimeout(120_000), () => {
  test('drills the database hierarchy to the Tables and Columns leaves, each showing its served count', async () => {
    await open();
    await drillToSchema();

    await expect.element(badge('table')).toHaveTextContent('1');
    // The badge shows the served bucket count; that nested columns count one
    // each is the index's concern (ColumnSearchIndexIT).
    await expect
      .element(badge('tableColumn'))
      .toHaveTextContent(String(COLUMN_COUNT));
  });

  test('database and schema of two services appear in the tree', async () => {
    await open();
    await drillToSchema();
    await expectExpanded('mysql', DB_SERVICE_2);
    await expand(DB_SERVICE_2, DB_2);
    await expand(DB_2, SCHEMA_2);

    await expect.element(title(DB)).toBeVisible();
    await expect.element(title(SCHEMA)).toBeVisible();
  });

  test('the Data Assets Table filter hides the Columns leaf and removing it restores the leaf', async () => {
    const explore = await open();
    await pickDataAsset('table');
    await drillToSchema();

    await expect.element(title('tableColumn')).not.toBeInTheDocument();

    await resultsFilterWith(explore, typeTerm('table'));

    await userEvent.click(typeChip('table'));

    await expect.element(typeChip('table')).not.toBeInTheDocument();

    await drillToSchema();

    await expect.element(title('tableColumn')).toBeVisible();
  });

  test('a non-leaf count follows the Data Assets filter', async () => {
    const explore = await open();
    await expectExpanded('Databases', 'mysql');
    await expand('mysql', DB_SERVICE);
    await expand(DB_SERVICE, DB);
    await expand(DB, SCHEMA);

    await expect
      .element(badge(SCHEMA))
      .toHaveTextContent(String(1 + COLUMN_COUNT));

    await pickDataAsset('table');
    const from = explore.searches.length;
    await expectExpanded('Databases', 'mysql');
    await expand('mysql', DB_SERVICE);
    await expand(DB_SERVICE, DB);
    await expand(DB, SCHEMA);

    await expect.element(badge(SCHEMA)).toHaveTextContent('1');

    // The schema level was counted with the filter, not filtered afterwards.
    const schemaLevel = explore.searches
      .slice(from)
      .find(
        (q) =>
          q.get('size') === '0' &&
          (q.get('query_filter') ?? '').includes(
            JSON.stringify({ term: { 'database.displayName': DB } })
          )
      );

    expect(schemaLevel?.get('query_filter')).toContain(
      JSON.stringify(typeTerm('table'))
    );
  });

  test('selecting a service adds browse chips and browsePath; removing the chip clears them', async () => {
    await open();
    await expectExpanded('Databases', 'mysql');
    await expand('mysql', DB_SERVICE);
    await userEvent.click(title(DB_SERVICE));

    await expect
      .element(page.getByTestId('browse-chip-serviceType'))
      .toBeVisible();
    await expect.poll(browsePath).toContain(DB_SERVICE);

    await userEvent.click(page.getByTestId('remove-browse-chip-serviceType'));

    await expect
      .element(page.getByTestId('browse-chip-serviceType'))
      .not.toBeInTheDocument();
    await expect.poll(browsePath).toBeNull();
  });

  test('the service type drill-down disables unrelated roots and Clear resets it', async () => {
    await open();
    await expectExpanded('Databases', 'mysql');
    await userEvent.click(title('mysql'));

    await expect
      .element(page.getByTestId('browse-chip-serviceType'))
      .toBeVisible();
    await expect.element(page.getByTestId('clear-all-chips')).toBeVisible();
    await expect
      .element(page.getByTestId('clear-filters'))
      .not.toBeInTheDocument();
    await expect
      .element(row('Dashboards'))
      .toHaveAttribute('aria-disabled', 'true');
    await expect
      .element(row('Databases'))
      .not.toHaveAttribute('aria-disabled', 'true');
    await expect.poll(browsePath).toContain('mysql');

    await userEvent.click(page.getByTestId('clear-all-chips'));

    await expect.poll(browsePath).toBeNull();
    expect(
      new URLSearchParams(currentUrl().split('?')[1]).get('quickFilter')
    ).toBeNull();
    await expect
      .element(page.getByTestId('browse-chip-serviceType'))
      .not.toBeInTheDocument();
    await expect
      .element(row('Dashboards'))
      .not.toHaveAttribute('aria-disabled', 'true');
  });

  test('drills the Dashboards hierarchy to the dashboard and charts leaves; searching a chart shows it on the Charts tab', async () => {
    worker.use(
      http.get('/api/v1/charts/name/:fqn', () => HttpResponse.json(CHART))
    );
    await open('/explore', {
      corpus: { chart: [CHART] },
      counts: { chart: 1 },
    });
    await expand('Dashboards', 'superset');
    await expand('superset', DASHBOARD_SERVICE);
    await expand(DASHBOARD_SERVICE, 'dashboard');

    await expect.element(badge('dashboard')).toHaveTextContent('1');
    await expect.element(title('chart')).toHaveTextContent('Charts');
    await expect.element(badge('chart')).toHaveTextContent('1');

    // The navbar's search box is outside the page; it lands on this URL.
    await cleanup();
    await openExplore(`/explore?search=${CHART.name}`);

    await expect
      .element(
        page
          .getByTestId('search-results')
          .getByTestId(`table-data-card_${CHART.fullyQualifiedName}`),
        { timeout: scaled(30_000) }
      )
      .toBeVisible();
    await expect
      .element(page.getByTestId('charts-tab'))
      .toHaveTextContent('Charts');
  });

  test('selecting a schema keeps the path expanded and the schema selected', async () => {
    await open();
    await drillToSchema();
    await userEvent.click(title(SCHEMA));

    await expect.poll(browsePath).toContain(SCHEMA);
    await expect.element(title(DB_SERVICE)).toBeVisible();
    await expect.element(title(DB)).toBeVisible();

    await expectSelected(SCHEMA);
  });

  test('removing browse chips keeps the remaining path expanded and selected', async () => {
    await open();
    await drillToSchema();
    await userEvent.click(title(SCHEMA));
    await expectSelected(SCHEMA);

    await userEvent.click(
      page.getByTestId('remove-browse-chip-databaseSchema.displayName')
    );

    await expect
      .element(page.getByTestId('browse-chip-database.displayName'))
      .toBeVisible();
    await expect.element(title(DB_SERVICE)).toBeVisible();

    await expectSelected(DB);

    await userEvent.click(
      page.getByTestId('remove-browse-chip-database.displayName')
    );

    await expect
      .element(page.getByTestId('browse-chip-service.displayName.keyword'))
      .toBeVisible();

    await expectSelected(DB_SERVICE);
  });

  test('removing the schema chip under an entity-type leaf keeps the database selected', async () => {
    await open();
    await drillToSchema();
    await userEvent.click(title('table'));
    await expectSelected('table');

    await userEvent.click(
      page.getByTestId('remove-browse-chip-databaseSchema.displayName')
    );

    await expect.element(typeChip('table')).toBeVisible();

    await expectSelected(DB);
  });

  test('reloading a browse deep link expands the tree to the browsed schema', async () => {
    await open();
    await drillToSchema();
    await userEvent.click(title(SCHEMA));
    await expectSelected(SCHEMA);

    await expect.poll(browsePath).toContain(SCHEMA);

    const url = currentUrl();
    await cleanup();

    await open(url);

    await expect.element(title(DB_SERVICE)).toBeVisible();

    await expectSelected(SCHEMA);
  });

  test('reloading a dashboard service browse link expands the Dashboards branch', async () => {
    await open();
    await expand('Dashboards', 'superset');
    await expand('superset', DASHBOARD_SERVICE);
    await userEvent.click(title(DASHBOARD_SERVICE));
    await expectSelected(DASHBOARD_SERVICE);

    await expect.poll(browsePath).toContain(DASHBOARD_SERVICE);

    const url = currentUrl();
    await cleanup();

    await open(url);

    await expect
      .element(row('Dashboards'))
      .toHaveAttribute('aria-expanded', 'true');

    await expectSelected(DASHBOARD_SERVICE);
  });

  test('selecting the Tables leaf selects the leaf, not its schema', async () => {
    await open();
    await drillToSchema();
    await userEvent.click(title('table'));

    await expectSelected('table');
    await expectSelected(SCHEMA, false);
  });

  test('clicking the Columns leaf checks the column Data Assets option and filters the results', async () => {
    const explore = await open();
    await drillToSchema();
    await userEvent.click(title('tableColumn'));

    await expect.element(typeChip('tablecolumn')).toBeVisible();

    await resultsFilterWith(explore, typeTerm('tablecolumn'));

    await expect
      .element(await dataAssetOption('tablecolumn'))
      .toHaveAttribute('aria-checked', 'true');
  });

  test.each([
    { leaf: 'Tags', key: 'tag' },
    { leaf: 'Glossaries', key: 'glossaryterm' },
  ])('the Governance $leaf leaf filters the results', async ({ leaf, key }) => {
    const explore = await open();
    await expand('Governance', leaf);
    await userEvent.click(title(leaf));

    await expect.element(typeChip(key)).toBeVisible();

    await resultsFilterWith(explore, typeTerm(key));
  });

  test('roots, Governance leaves and quick filters render; Governance leaves check their Data Assets option', async () => {
    await open();

    for (const root of [
      'Databases',
      'Dashboards',
      'Pipelines',
      'Topics',
      'ML Models',
      'Containers',
      'Search Indexes',
      'Governance',
    ]) {
      await expect.element(title(root)).toHaveTextContent(root);
    }

    await expand('Governance', 'Glossaries');

    await expect.element(title('Tags')).toHaveTextContent('Tags');
    await expect.element(title('Metrics')).toHaveTextContent('Metrics');

    for (const filter of ['Domains', 'Owners', 'Tag', 'Tier']) {
      await expect
        .element(page.getByTestId(`search-dropdown-${filter}`))
        .toHaveTextContent(filter);
    }

    // Filters past the bar's cap wait under "More filters".
    await userEvent.click(page.getByTestId('explore-more-filters'));
    for (const filter of ['Service', 'Service Type']) {
      await expect
        .element(page.getByRole('menuitem', { name: filter, exact: true }))
        .toBeVisible();
    }
    await userEvent.keyboard('{Escape}');

    await expect
      .element(page.getByTestId('explore-more-filters'))
      .toHaveAttribute('aria-expanded', 'false');

    for (const [leaf, key] of [
      ['Glossaries', 'glossaryterm'],
      ['Tags', 'tag'],
      ['Metrics', 'metric'],
    ]) {
      await userEvent.click(title(leaf));

      await expect.element(typeChip(key)).toBeVisible();
      await expect
        .element(await dataAssetOption(key))
        .toHaveAttribute('aria-checked', 'true');

      await closeMenu();
    }
  });
});
