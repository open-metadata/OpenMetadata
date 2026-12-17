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
 * The entity-specific checks of
 * playwright/e2e/Features/Permissions/EntityPermissions.spec.ts: a user whose
 * role allows, or denies, every entity operation opens the tabs and header
 * properties those operations guard. Real pages, real permission-driven
 * rendering; only the network is mocked.
 *
 * The step-by-step Table describe is playwright/e2e/Features/Permission.spec.ts:
 * a role that starts at ViewBasic and gains one permission at a time.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Query } from '../../../generated/entity/data/query';
import { Table } from '../../../generated/entity/data/table';
import { Operation } from '../../../generated/entity/policies/policy';
import { TestCase } from '../../../generated/tests/testCase';
import {
  EntityType,
  TestDefinition,
  TestPlatform,
} from '../../../generated/tests/testDefinition';
import { uid } from '../fixtures/entities';
import { serveEntity } from '../fixtures/entityPage';
import { LineageDoc, serveLineage } from '../fixtures/lineage';
import {
  ALLOWED_EVERY_OPERATION,
  DENIED_EVERY_OPERATION,
  Persona,
  servePersona,
} from '../fixtures/personas';
import { makeTable, TABLE_FQN } from '../fixtures/table';
import { EMPTY_LIST, worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  entityConfig,
  EntityLabel,
  mountEntityPage,
  openPicker,
  PageConfig,
} from './entityMatrix';
import { serviceConfigOf } from './serviceEntity.contract';

const USAGE: Table['usageSummary'] = {
  date: new Date('2026-11-30'),
  dailyStats: { count: 4 },
  weeklyStats: { count: 20, percentileRank: 75 },
};

const EFFECTS: Array<[string, Persona]> = [
  ['allowed', ALLOWED_EVERY_OPERATION],
  ['denied', DENIED_EVERY_OPERATION],
];

const withUsage = (config: PageConfig): PageConfig => ({
  ...config,
  make: () => ({ ...config.make(), usageSummary: USAGE }),
});

const placeholder = () => page.getByTestId('permission-error-placeholder');

const deniedMessage = (permission: string) =>
  `You don't have necessary permissions. Please check with the admin to get the ${permission} permission.`;

/**
 * What an open tab shows once it has loaded: the served query's card, or the
 * empty sample data. A loaded Queries tab with no query shows a Create Query
 * placeholder, so the allowed check waits for the content, not for silence.
 */
const OPEN_TAB_CONTENT: Record<string, string> = {
  sample_data: 'no-data-placeholder',
  table_queries: 'query-btn',
};

/** Opens `tab` and checks its content is closed with `permission`'s message, or open. */
const expectTab = async (tab: string, denied: boolean, permission: string) => {
  await userEvent.click(page.getByTestId(tab));

  if (denied) {
    await expect
      .element(placeholder())
      .toHaveTextContent(deniedMessage(permission));
  } else {
    await expect.element(page.getByTestId(OPEN_TAB_CONTENT[tab])).toBeVisible();
    await expect.element(placeholder()).not.toBeInTheDocument();
  }
};

const metadata = () => page.getByTestId('data-asset-header-metadata');
const usage = () => metadata().getByTestId('header-property-usage');

/** Expands the header's properties and checks the usage figure is shown, or not. */
const expectHeaderUsage = async (denied: boolean) => {
  await userEvent.click(metadata().getByTestId('header-properties-toggle'));

  if (denied) {
    await expect
      .element(metadata().getByTestId('header-properties-toggle'))
      .toHaveAttribute('aria-expanded', 'true');
    await expect.element(usage()).not.toBeInTheDocument();
  } else {
    await expect.element(usage()).toHaveTextContent('75th pctile');
  }
};

/**
 * A table shows its usage in the query usage strip, not as a header property
 * (ADR:2026-12-16-table-usage-is-a-header-strip-not-a-header-property).
 */
const expectTableUsageStrip = async (denied: boolean) => {
  const strip = page
    .getByTestId('data-assets-header')
    .getByTestId('table-usage-strip');

  if (denied) {
    await expect.element(page.getByTestId('data-assets-header')).toBeVisible();
    await expect.element(strip).not.toBeInTheDocument();
  } else {
    await expect
      .element(strip.getByTestId('usage-percentile'))
      .toHaveTextContent('75th percentile');
  }

  // Usage would sit behind Show more, so expand before checking it is gone.
  const toggle = metadata().getByTestId('header-properties-toggle');
  await userEvent.click(toggle);

  await expect.element(toggle).toHaveAttribute('aria-expanded', 'true');
  await expect.element(usage()).not.toBeInTheDocument();
};

const serveSampleData = (endpoint: string) =>
  worker.use(
    http.get(`/api/v1/${endpoint}/:id/sampleData`, () =>
      HttpResponse.json({
        ...makeTable(),
        sampleData: { columns: [], rows: [] },
      })
    )
  );

const serveProfiler = () => {
  const base = `/api/v1/tables/${TABLE_FQN}`;
  worker.use(
    http.get(`${base}/tableProfile`, () => HttpResponse.json(EMPTY_LIST)),
    http.get(`${base}/systemProfile`, () => HttpResponse.json(EMPTY_LIST)),
    http.get(`${base}/tableProfile/latest`, () =>
      HttpResponse.json(makeTable())
    ),
    http.get('/api/v1/dataQuality/testSuites/dataQualityReport', () =>
      HttpResponse.json({ data: [], metadata: { dimensions: [] } })
    )
  );
};

const QUERY: Query = {
  id: uid('a7000001', 1),
  name: 'pw_query',
  fullyQualifiedName: 'pw_query',
  query: 'select * from orders',
  checksum: 'pw_query',
  queryUsedIn: [{ id: makeTable().id, type: 'table' }],
  service: {
    id: uid('a7000008', 1),
    type: 'databaseService',
    name: 'sample_data',
  },
};

const TEST_CASE: TestCase = {
  id: uid('a7000002', 1),
  name: 'pw_row_count',
  fullyQualifiedName: `${TABLE_FQN}.pw_row_count`,
  entityLink: `<#E::table::${TABLE_FQN}>`,
  entityFQN: TABLE_FQN,
  testDefinition: {
    id: uid('a7000003', 1),
    type: 'testDefinition',
    name: 'tableRowCountToBeBetween',
    fullyQualifiedName: 'tableRowCountToBeBetween',
  },
  testSuite: {
    id: uid('a7000004', 1),
    type: 'testSuite',
    name: `${TABLE_FQN}.testSuite`,
    fullyQualifiedName: `${TABLE_FQN}.testSuite`,
  },
  parameterValues: [],
  deleted: false,
};

const TEST_DEFINITION: TestDefinition = {
  id: TEST_CASE.testDefinition.id,
  name: 'tableRowCountToBeBetween',
  fullyQualifiedName: 'tableRowCountToBeBetween',
  description: 'Row count between two values',
  entityType: EntityType.Table,
  testPlatforms: [TestPlatform.OpenMetadata],
  parameterDefinition: [],
};

/** The role the spec grows a step at a time; EditOwners stays denied. */
const viewBasicPlus = (
  operations: Operation[],
  allowedOn?: Persona['allowedOn']
): Persona => ({
  user: ALLOWED_EVERY_OPERATION.user,
  allowed: [Operation.ViewBasic, ...operations],
  allowedOn,
  denied: [Operation.EditOwners],
});

const SAMPLE_AND_QUERIES = [Operation.ViewSampleData, Operation.ViewQueries];
const WITH_TESTS = [...SAMPLE_AND_QUERIES, Operation.ViewTests];
const WITH_DISPLAY_NAME = [...WITH_TESTS, Operation.EditDisplayName];

/**
 * Serves the table's one query and one test case and records their writes.
 * Registered after the page mounts, so they win over the picker search.
 */
const serveQueryAndTestCase = () => {
  const writes = { queries: [] as unknown[], testCases: [] as unknown[] };
  worker.use(
    http.get('/api/v1/search/query', ({ request }) =>
      new URL(request.url).searchParams.get('index') === 'query'
        ? HttpResponse.json({
            hits: {
              total: { value: 1 },
              hits: [
                { _index: 'query_search_index', _id: QUERY.id, _source: QUERY },
              ],
            },
            aggregations: {},
          })
        : undefined
    ),
    http.patch('/api/v1/queries/:id', async ({ request }) => {
      writes.queries.push(await request.json());

      return HttpResponse.json(QUERY);
    }),
    http.get('/api/v1/dataQuality/testCases/search/list', () =>
      HttpResponse.json({ data: [TEST_CASE], paging: { total: 1 } })
    ),
    // The test case form loads its definition and the definitions and
    // dimensions it can switch to.
    http.get('/api/v1/dataQuality/testDefinitions/:id', () =>
      HttpResponse.json(TEST_DEFINITION)
    ),
    http.get('/api/v1/dataQuality/testDefinitions', () =>
      HttpResponse.json({ data: [TEST_DEFINITION], paging: { total: 1 } })
    ),
    http.get('/api/v1/dataQuality/dimensions', () =>
      HttpResponse.json(EMPTY_LIST)
    ),
    http.patch('/api/v1/dataQuality/testCases/:id', async ({ request }) => {
      writes.testCases.push(await request.json());

      return HttpResponse.json(TEST_CASE);
    })
  );

  return writes;
};

/** Opens the Lineage tab and checks the table's node offers no menu: EditLineage is never granted. */
const expectLineageWithoutMenu = async () => {
  const root = { ...entityConfig('Table').make(), type: 'table' } as LineageDoc;
  serveLineage({ root });
  await userEvent.click(page.getByTestId('lineage'));
  const node = page.getByTestId(`lineage-node-${root.fullyQualifiedName}`);

  await expect.element(node, { timeout: scaled(60_000) }).toBeVisible();
  await expect
    .element(node.getByTestId('lineage-node-menu'))
    .not.toBeInTheDocument();
};

/** The header edits the step-by-step role never gets stay closed. */
const expectHeaderEditsClosed = async () => {
  for (const control of [
    'add-domain',
    'edit-owner',
    'edit-description',
    'edit-tier',
  ]) {
    await expect.element(page.getByTestId(control)).not.toBeInTheDocument();
  }
};

/** Opens the profiler's Data Quality tab. */
const openDataQuality = async () => {
  await userEvent.click(page.getByTestId('profiler'));
  await userEvent.click(page.getByRole('tab', { name: 'Data Quality' }));
};

describe('Entity view permissions', suiteTimeout(90_000), () => {
  describe.each(EFFECTS)('a Table, every operation %s', (effect, persona) => {
    const denied = effect === 'denied';

    test(
      'queries, sample data, profiler tabs and the usage strip',
      async () => {
        serveSampleData('tables');
        serveProfiler();
        await mountEntityPage(withUsage(entityConfig('Table')), persona);
        serveQueryAndTestCase();

        await expectTab('table_queries', denied, 'View Queries');
        await expectTab('sample_data', denied, 'View Sample Data');

        await userEvent.click(page.getByTestId('profiler'));
        // Each tab, the permission that closes it, and what it shows when open.
        for (const [tab, permission, content] of [
          [
            'Table Profile',
            'View Data Observability',
            'table-profiler-chart-container',
          ],
          [
            'Column Profile',
            'ViewDataProfile',
            'column-profile-table-container',
          ],
          [
            'Data Quality',
            'View Data Observability',
            `action-dropdown-${TEST_CASE.name}`,
          ],
        ]) {
          await userEvent.click(page.getByRole('tab', { name: tab }));

          if (denied) {
            await expect
              .element(placeholder())
              .toHaveTextContent(deniedMessage(permission));
          } else {
            await expect.element(page.getByTestId(content)).toBeVisible();
            await expect.element(placeholder()).not.toBeInTheDocument();
          }
        }

        await expectTableUsageStrip(denied);
      },
      scaled(90_000)
    );
  });

  describe.each(['Topic', 'SearchIndex'] as EntityLabel[])('a %s', (label) => {
    test.each(EFFECTS)(
      'sample data, every operation %s',
      async (effect, persona) => {
        const config = entityConfig(label);
        serveSampleData(config.endpoint);
        await mountEntityPage(config, persona);

        await expectTab('sample_data', effect === 'denied', 'View Sample Data');
      },
      scaled(90_000)
    );
  });

  describe.each(['Dashboard', 'MlModel'] as EntityLabel[])('a %s', (label) => {
    test.each(EFFECTS)(
      'header usage, every operation %s',
      async (effect, persona) => {
        const denied = effect === 'denied';
        const { server } = await mountEntityPage(
          withUsage(entityConfig(label)),
          persona
        );

        await expectHeaderUsage(denied);

        if (!denied) {
          // A vote re-fetches the entity; the usage figure must survive it.
          await userEvent.click(page.getByTestId('up-vote-btn'));

          await expect.poll(() => server.votes.length).toBe(1);
          await expect.element(usage()).toHaveTextContent('75th pctile');
        }
      },
      scaled(90_000)
    );
  });

  describe('a Database', () => {
    test.each(EFFECTS)(
      'usage, every operation %s',
      async (effect, persona) => {
        await mountEntityPage(withUsage(serviceConfigOf('Database')), persona);
        const label = page.getByText('Usage', { exact: true });

        await expect
          .element(page.getByTestId('database-databaseSchemas'))
          .toBeVisible();

        await (effect === 'denied'
          ? expect.element(label).not.toBeInTheDocument()
          : expect.element(label).toBeVisible());
      },
      scaled(90_000)
    );
  });

  describe.each(['Pipeline', 'DashboardDataModel'] as EntityLabel[])(
    'a %s',
    (label) => {
      test.each(EFFECTS)(
        'lineage node menu, every operation %s',
        async (effect, persona) => {
          const config = entityConfig(label);
          const entity = config.make();
          const [, type] = config.url.split('/');
          const root = { ...entity, type } as LineageDoc;
          serveLineage({ root });
          const server = serveEntity(config.endpoint, entity);
          config.serveExtras(server);
          servePersona(persona, () => server.current());
          await renderApp(`${config.url}/lineage`, persona.user);
          const node = page.getByTestId(
            `lineage-node-${root.fullyQualifiedName}`
          );

          await expect.element(node, { timeout: scaled(60_000) }).toBeVisible();

          await (effect === 'denied'
            ? expect
                .element(node.getByTestId('lineage-node-menu'))
                .not.toBeInTheDocument()
            : expect
                .element(node.getByTestId('lineage-node-menu'))
                .toBeVisible());
        },
        scaled(90_000)
      );
    }
  );

  describe('a Table, permissions granted step by step', () => {
    test(
      'ViewBasic opens the page with every edit and guarded tab closed',
      async () => {
        serveProfiler();
        // The page renders its header only once permissions arrive, so these
        // absences reflect the ViewBasic answer, not a page still loading.
        await mountEntityPage(entityConfig('Table'), viewBasicPlus([]));

        await expectHeaderEditsClosed();
        for (const control of ['edit-displayName-button', 'manage-button']) {
          await expect
            .element(page.getByTestId(control))
            .not.toBeInTheDocument();
        }
        await expectTab('sample_data', true, 'View Sample Data');
        await expectTab('table_queries', true, 'View Queries');
        await expectTab('custom_properties', true, 'View Custom Properties');
        await openDataQuality();

        await expect
          .element(placeholder())
          .toHaveTextContent(deniedMessage('View Data Observability'));

        await expectLineageWithoutMenu();
      },
      scaled(90_000)
    );

    test(
      'ViewSampleData and ViewQueries open those tabs, Data Quality stays closed',
      async () => {
        serveSampleData('tables');
        serveProfiler();
        await mountEntityPage(
          entityConfig('Table'),
          viewBasicPlus(SAMPLE_AND_QUERIES)
        );
        serveQueryAndTestCase();

        await expectTab('sample_data', false, 'View Sample Data');
        await expectTab('table_queries', false, 'View Queries');
        await openDataQuality();

        await expect
          .element(placeholder())
          .toHaveTextContent(deniedMessage('View Data Observability'));

        await expectHeaderEditsClosed();
        await expectLineageWithoutMenu();
      },
      scaled(90_000)
    );

    test(
      'ViewTests opens Data Quality',
      async () => {
        serveProfiler();
        await mountEntityPage(entityConfig('Table'), viewBasicPlus(WITH_TESTS));
        serveQueryAndTestCase();
        await openDataQuality();

        await expect
          .element(page.getByTestId(`action-dropdown-${TEST_CASE.name}`))
          .toBeVisible();
        await expect.element(placeholder()).not.toBeInTheDocument();

        await expectHeaderEditsClosed();
        await expectLineageWithoutMenu();
      },
      scaled(90_000)
    );

    test(
      'EditDisplayName renames the table from the manage menu',
      async () => {
        const { server } = await mountEntityPage(
          entityConfig('Table'),
          viewBasicPlus(WITH_DISPLAY_NAME)
        );

        await expect.element(page.getByTestId('manage-button')).toBeVisible();
        expect(
          document.querySelectorAll('[data-testid="manage-button"]')
        ).toHaveLength(1);

        await expectHeaderEditsClosed();

        await openPicker(
          page.getByTestId('manage-button'),
          page.getByTestId('rename-button')
        );
        await userEvent.click(page.getByTestId('rename-button'));
        await userEvent.fill(page.getByCSS('#displayName'), 'Renamed orders');
        await userEvent.click(page.getByTestId('save-button'));

        await expect
          .element(page.getByTestId('entity-header-display-name'))
          .toHaveTextContent('Renamed orders');
        expect(server.patches).toHaveLength(1);
        expect(server.patches[0]).toContainEqual(
          expect.objectContaining({
            path: '/displayName',
            value: 'Renamed orders',
          })
        );

        await expectLineageWithoutMenu();
      },
      scaled(90_000)
    );

    test(
      'EditQueries, with EditAll on queries, saves an edited query',
      async () => {
        await mountEntityPage(
          entityConfig('Table'),
          viewBasicPlus([...WITH_DISPLAY_NAME, Operation.EditQueries], {
            query: [Operation.ViewAll, Operation.EditAll],
          })
        );
        const writes = serveQueryAndTestCase();
        await userEvent.click(page.getByTestId('table_queries'));
        await userEvent.click(page.getByTestId('query-btn'));
        await userEvent.click(page.getByRole('menuitem', { name: 'Edit' }));
        await userEvent.click(page.getByCSS('.cm-content'));
        await userEvent.keyboard(' -- updated');
        await userEvent.click(page.getByTestId('save-query-btn'));

        await expect.poll(() => writes.queries).toHaveLength(1);
        expect(JSON.stringify(writes.queries[0])).toContain('-- updated');
      },
      scaled(90_000)
    );

    test(
      'EditTests, with EditAll on test cases, saves an edited test case',
      async () => {
        serveProfiler();
        await mountEntityPage(
          entityConfig('Table'),
          viewBasicPlus(
            [...WITH_DISPLAY_NAME, Operation.EditQueries, Operation.EditTests],
            {
              query: [Operation.ViewAll, Operation.EditAll],
              testCase: [Operation.ViewAll, Operation.EditAll],
            }
          )
        );
        const writes = serveQueryAndTestCase();
        await openDataQuality();
        await userEvent.click(
          page.getByTestId(`action-dropdown-${TEST_CASE.name}`)
        );
        await userEvent.click(page.getByTestId(`edit-${TEST_CASE.name}`));
        await userEvent.fill(
          page.getByCSS('[id="root/displayName"]'),
          'Update_display_name'
        );
        await userEvent.click(page.getByTestId('create-btn'));

        await expect.poll(() => writes.testCases).toHaveLength(1);
        expect(writes.testCases[0]).toContainEqual(
          expect.objectContaining({
            path: '/displayName',
            value: 'Update_display_name',
          })
        );
      },
      scaled(90_000)
    );
  });
});
