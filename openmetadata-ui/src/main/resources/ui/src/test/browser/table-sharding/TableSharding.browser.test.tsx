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
 * BigQuery sharded tables in the UI, from
 * playwright/e2e/Pages/TableSharding.spec.ts: the metadata agent's "Group
 * Sharded Tables" switch is saved and read back; a sharded family's page shows
 * its representative shard; Explore offers the family for an older physical
 * shard name; the profiler keeps each point's physical source; an ordinary
 * table has no sharding widget. How the server stores the descriptor and
 * finds families is TableShardingIT's.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import { CreateIngestionPipeline } from '../../../generated/api/services/ingestionPipelines/createIngestionPipeline';
import {
  ColumnProfile,
  Table,
  TableProfile,
  TableType,
} from '../../../generated/entity/data/table';
import {
  ConfigType,
  DatabaseService,
  DatabaseServiceType,
} from '../../../generated/entity/services/databaseService';
import { IngestionPipeline } from '../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { openExplore, serveExplore } from '../advanced-search/queryBuilder';
import {
  entityConfig,
  EntityLike,
  mountEntityPage,
  PageConfig,
  servePickers,
} from '../entity-matrix/entityMatrix';
import { many, uid } from '../fixtures/entities';
import { serveEntity } from '../fixtures/entityPage';
import { ADMIN, servePersona } from '../fixtures/personas';
import { makeDatabaseService } from '../fixtures/services';
import {
  makeColumn,
  makeTable,
  serveColumns,
  TABLE_FQN,
} from '../fixtures/table';
import { EMPTY_LIST, worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const SCHEMA_FQN = TABLE_FQN.replace(/\.orders$/, '');
const [SERVICE, DATABASE, SCHEMA] = SCHEMA_FQN.split('.');
const FAMILY_FQN = `${SCHEMA_FQN}.events_yyyymmdd`;
const PHYSICAL = `${DATABASE}.${SCHEMA}.`;

const ID_COLUMN = { ...makeColumn(0), name: 'id' };

const FAMILY: Table = makeTable({
  id: '8f6b4c2e-1d1a-4c55-9a43-2f4f0f2d9b22',
  name: 'events_yyyymmdd',
  fullyQualifiedName: FAMILY_FQN,
  tableType: TableType.Sharded,
  columns: [{ ...ID_COLUMN, fullyQualifiedName: `${FAMILY_FQN}.id` }],
  tableSharding: {
    prefix: 'events_',
    suffixFormat: 'YYYYMMDD',
    shardCount: 2,
    firstShardDate: new Date('2026-01-01'),
    lastShardDate: new Date('2026-01-02'),
    representative: {
      databaseName: DATABASE,
      schemaName: SCHEMA,
      tableName: 'events_20260102',
      shardDate: new Date('2026-01-02'),
    },
  } as Table['tableSharding'],
});

const BIGQUERY: DatabaseService = {
  ...makeDatabaseService(),
  name: 'pw_bigquery_service',
  fullyQualifiedName: 'pw_bigquery_service',
  serviceType: DatabaseServiceType.BigQuery,
  connection: {
    config: {
      type: ConfigType.BigQuery,
      credentials: { gcpConfig: {} },
    },
  } as DatabaseService['connection'],
};

const TABLE_CONFIG = entityConfig('Table');

/** The family's page; its columns tab and profiler list its own `id` column. */
const familyPage = (config: Partial<PageConfig> = {}): PageConfig => ({
  ...TABLE_CONFIG,
  url: `/table/${encodeURIComponent(FAMILY_FQN)}`,
  make: () => FAMILY,
  serveExtras: (server) => {
    const child = TABLE_CONFIG.serveExtras(server);
    serveColumns('tables', FAMILY.columns);

    return child;
  },
  ...config,
});

const widget = () => page.getByTestId('table-sharding');

describe('BigQuery sharded tables', suiteTimeout(150_000), () => {
  describe('the metadata agent saves "Group Sharded Tables"', () => {
    /** Serves the BigQuery service and records each create; an edit reads back what was created. */
    const serveForm = () => {
      const created: CreateIngestionPipeline[] = [];
      worker.use(
        http.get('/api/v1/services/databaseServices/name/:fqn', () =>
          HttpResponse.json(BIGQUERY)
        ),
        http.post(
          '/api/v1/services/ingestionPipelines',
          async ({ request }) => {
            const body = (await request.json()) as CreateIngestionPipeline;
            created.push(body);

            return HttpResponse.json({
              ...body,
              id: '3d4b5c6e-0000-4000-8000-0000000000b1',
              fullyQualifiedName: `${BIGQUERY.name}.${body.name}`,
            });
          }
        ),
        http.post('/api/v1/services/ingestionPipelines/deploy/:id', () =>
          HttpResponse.json({ code: 200 })
        ),
        http.get('/api/v1/services/ingestionPipelines/name/:fqn', () =>
          HttpResponse.json({
            ...created[0],
            id: '3d4b5c6e-0000-4000-8000-0000000000b1',
            fullyQualifiedName: `${BIGQUERY.name}.${created[0]?.name}`,
            service: { id: BIGQUERY.id, type: 'databaseService' },
          } as IngestionPipeline)
        )
      );

      return created;
    };

    const grouping = () =>
      page.getByRole('switch', { name: 'Group Sharded Tables' });

    const openScope = async () => {
      const scope = page.getByRole('button', { name: /Scope & Behaviour/ });

      await expect.element(scope, { timeout: scaled(60_000) }).toBeVisible();

      await userEvent.click(scope);
    };

    test.each([true, false])(
      'enabled=%s is sent on create and shown on edit',
      async (enabled) => {
        const created = serveForm();
        await renderApp(
          `/service/databaseServices/${BIGQUERY.name}/add-ingestion/metadata`
        );
        await openScope();

        await expect.element(grouping()).toBeChecked();
        await expect
          .element(
            page.getByRole('combobox', {
              name: 'Exclude Patterns',
              exact: true,
            })
          )
          .not.toBeInTheDocument();

        if (!enabled) {
          await userEvent.click(
            page.getByText('Group Sharded Tables', { exact: true })
          );

          await expect.element(grouping()).not.toBeChecked();
        }

        await userEvent.click(page.getByTestId('next-button'));
        await userEvent.click(page.getByTestId('schedular-on-demand'));
        await userEvent.click(page.getByTestId('next-button'));

        await expect.poll(() => created).toHaveLength(1);

        expect(
          (created[0].sourceConfig.config as { shardedTables?: unknown })
            .shardedTables
        ).toEqual({ enabled });

        // Unmount the create page so only the edit page's tree is live.
        await cleanup();
        await renderApp(
          `/service/databaseServices/${
            BIGQUERY.name
          }/edit-ingestion/${encodeURIComponent(
            `${BIGQUERY.name}.${created[0].name}`
          )}/metadata`
        );
        await openScope();

        await (enabled
          ? expect.element(grouping()).toBeChecked()
          : expect.element(grouping()).not.toBeChecked());
      },
      scaled(150_000)
    );
  });

  test(
    'a family shows its representative shard',
    async () => {
      await mountEntityPage(familyPage(), ADMIN);

      await expect.element(widget()).toBeVisible();
      await expect
        .element(widget().getByRole('link', { name: 'events_20260102' }))
        .toHaveAttribute('href', expect.stringMatching(/&t=events_20260102&/));
    },
    scaled(90_000)
  );

  test(
    'an ordinary table has no sharding widget',
    async () => {
      await mountEntityPage(entityConfig('Table'), ADMIN);

      await expect
        .element(page.getByTestId('data-assets-header'))
        .toHaveTextContent(makeTable().name);
      await expect.element(widget()).not.toBeInTheDocument();
    },
    scaled(90_000)
  );

  test(
    'Explore offers the family for an older physical name, on any results page',
    async () => {
      // Enough tables matching the physical name for a second results page.
      serveExplore({
        corpus: {
          table: many(15, (i) =>
            makeTable({
              id: uid('5c6d7e8f', i),
              name: `events_20260101_part_${i}`,
              fullyQualifiedName: `${SCHEMA_FQN}.events_20260101_part_${i}`,
            })
          ),
        },
      });
      // After Explore's handlers, so the family's page and lookup win.
      const config = familyPage();
      servePickers();
      const server = serveEntity<EntityLike>('tables', FAMILY as EntityLike);
      servePersona(ADMIN, () => server.current());
      config.serveExtras(server);
      const familySearches: string[] = [];
      worker.use(
        http.get('/api/v1/search/query', ({ request }) => {
          const filter =
            new URL(request.url).searchParams.get('query_filter') ?? '';
          if (!filter.includes('"tableType":"Sharded"')) {
            return undefined;
          }
          familySearches.push(filter);

          return HttpResponse.json({
            hits: {
              total: { value: 1 },
              hits: [
                {
                  _index: 'table_search_index',
                  _id: FAMILY.id,
                  _source: FAMILY,
                },
              ],
            },
            aggregations: {},
          });
        })
      );
      const physical = FAMILY_FQN.replace('events_yyyymmdd', 'events_20260101');
      await openExplore(
        `/explore/tables?search=${encodeURIComponent(physical)}&page=2`
      );

      await expect.poll(() => familySearches.length).toBeGreaterThan(0);

      const suggestions = page.getByRole('region', {
        name: 'Matching sharded families',
      });

      await expect
        .element(suggestions, { timeout: scaled(30_000) })
        .toBeVisible();
      await expect.element(suggestions).toBeInViewport();
      expect(JSON.parse(familySearches[0]).query.bool.must).toEqual(
        expect.arrayContaining([
          { term: { 'name.keyword': 'events_yyyymmdd' } },
          { term: { 'service.name': SERVICE } },
          { term: { 'database.name': DATABASE } },
          { term: { 'databaseSchema.name': SCHEMA } },
        ])
      );

      await userEvent.click(
        suggestions.getByRole('link', { name: FAMILY_FQN })
      );

      await expect.element(widget(), { timeout: scaled(30_000) }).toBeVisible();
    },
    scaled(120_000)
  );

  describe('the profiler keeps each point’s physical source', () => {
    const now = Date.UTC(2026, 0, 3);
    const at = (index: number) => now - (3 - index) * 60 * 60 * 1000;
    const sourceOf = (tableName?: string) =>
      tableName
        ? { databaseName: DATABASE, schemaName: SCHEMA, tableName }
        : undefined;
    const SHARDS = [undefined, 'events_20260101', 'events_20260102'];

    const TABLE_PROFILES: TableProfile[] = SHARDS.map((tableName, index) => ({
      timestamp: at(index),
      rowCount: index + 1,
      columnCount: 1,
      executionSource: sourceOf(tableName),
    }));
    const COLUMN_PROFILES: ColumnProfile[] = SHARDS.map((tableName, index) => ({
      name: 'id',
      timestamp: at(index),
      valuesCount: index + 1,
      nullCount: 0,
      uniqueCount: index + 1,
      executionSource: sourceOf(tableName),
    }));

    const serveProfiles = () => {
      const base = `/api/v1/tables/${FAMILY_FQN}`;
      const latest = TABLE_PROFILES[2];
      worker.use(
        http.get(`${base}/tableProfile`, () =>
          HttpResponse.json({
            data: [...TABLE_PROFILES].reverse(),
            paging: { total: TABLE_PROFILES.length },
          })
        ),
        http.get(`${base}/systemProfile`, () => HttpResponse.json(EMPTY_LIST)),
        http.get(`${base}/tableProfile/latest`, () =>
          HttpResponse.json({
            ...FAMILY,
            profile: latest,
            columns: FAMILY.columns.map((column) => ({
              ...column,
              profile: COLUMN_PROFILES[2],
            })),
          })
        ),
        http.get('/api/v1/tables/:fqn/columnProfile', () =>
          HttpResponse.json({
            data: [...COLUMN_PROFILES].reverse(),
            paging: { total: COLUMN_PROFILES.length },
          })
        ),
        http.get('/api/v1/dataQuality/testSuites/dataQualityReport', () =>
          HttpResponse.json({ data: [], metadata: { dimensions: [] } })
        )
      );
    };

    const hoverMiddle = async (chartId: string) => {
      const chart = page.getByCSS(`#${chartId} svg`);

      await expect.element(chart, { timeout: scaled(30_000) }).toBeVisible();

      const { width, height } = chart.element().getBoundingClientRect();
      await userEvent.hover(chart, {
        position: { x: width / 2, y: height / 2 },
      });

      return { chart, height };
    };

    test(
      'the table profile shows the latest and each older point’s source',
      async () => {
        serveProfiles();
        await mountEntityPage(
          familyPage({
            url: `/table/${encodeURIComponent(
              FAMILY_FQN
            )}/profiler/table-profile`,
          }),
          ADMIN
        );

        await expect
          .element(page.getByTestId('latest-profile-execution-source'), {
            timeout: scaled(30_000),
          })
          .toHaveTextContent(`${PHYSICAL}events_20260102`);
        await expect
          .element(page.getByTestId('operation-metrics'))
          .not.toBeInTheDocument();
        await expect
          .element(
            page.getByText(
              'System metrics are not supported for sharded tables.'
            )
          )
          .not.toBeInTheDocument();

        const { chart, height } = await hoverMiddle('rowCount_graph');

        await expect
          .element(page.getByTestId('historical-profile-execution-source'))
          .toHaveTextContent(
            `Measured physical table${PHYSICAL}events_20260101`
          );

        await userEvent.hover(chart, { position: { x: 60, y: height / 2 } });

        await expect
          .element(page.getByTestId('historical-profile-execution-source'))
          .toHaveTextContent('Physical execution scope unavailable.');
      },
      scaled(120_000)
    );

    test(
      'a column profile shows the latest and an older point’s source',
      async () => {
        serveProfiles();
        await mountEntityPage(
          familyPage({
            url: `/table/${encodeURIComponent(
              FAMILY_FQN
            )}/profiler/column-profile`,
          }),
          ADMIN
        );
        await userEvent.click(
          page.getByRole('link', { name: 'id', exact: true })
        );

        await expect
          .element(page.getByTestId('latest-profile-execution-source'), {
            timeout: scaled(30_000),
          })
          .toHaveTextContent(`${PHYSICAL}events_20260102`);

        await hoverMiddle('count_graph');

        await expect
          .element(page.getByTestId('historical-profile-execution-source'))
          .toHaveTextContent(`${PHYSICAL}events_20260101`);
      },
      scaled(120_000)
    );
  });
});
