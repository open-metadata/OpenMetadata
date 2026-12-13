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
 * The Explore right panel (EntitySummaryPanel) for each data asset type the
 * spec iterates, ported from playwright/e2e/Pages/ExplorePageRightPanel.spec.ts:
 * which tabs the panel shows and what each holds, editing and clearing the
 * overview from the panel, the schema tab's search, and what a Data Steward
 * and a Data Consumer may edit there. Real Explore page, real panel; only the
 * network is mocked. Each edit asserts the PATCH the panel sent and what it
 * shows after the round trip.
 *
 * One `ExploreRightPanel.<Type>.browser.test.tsx` per entity type calls
 * `describeExploreRightPanel`, so Vitest runs the types in parallel.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Column, DataType } from '../../../generated/entity/data/table';
import { EntityReference } from '../../../generated/type/entityReference';
import { queryClient } from '../../../queryClient';
import {
  EntityLike,
  pickGlossaryTerm,
  pickTag,
  saveDescription,
  servePickers,
  setUserOwners,
  tagFqns,
  toggleDomain,
  USERS,
} from '../entity-matrix/entityMatrix';
import { customProperty, serveEntityType } from '../fixtures/customProperties';
import {
  makeContainer,
  makeDashboard,
  makeDashboardDataModel,
  makeKnowledgePage,
  makeMlModel,
  makePipeline,
  makeSearchIndex,
  makeTopic,
  UNTOUCHED,
} from '../fixtures/dataAssets';
import { DOMAINS } from '../fixtures/domains';
import { EntityServer, serveEntity } from '../fixtures/entityPage';
import { GLOSSARY_TERMS } from '../fixtures/glossary';
import {
  ADMIN,
  DATA_CONSUMER,
  DATA_STEWARD,
  Persona,
  servePersona,
} from '../fixtures/personas';
import { makeDatabase, makeDatabaseSchema } from '../fixtures/services';
import { ALL_COLUMNS, makeTable, serveColumns } from '../fixtures/table';
import { PERSONAL_DATA_PERSONAL, PII_NONE } from '../fixtures/tags';
import { EMPTY_LIST, worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

export type PanelEntity = EntityLike & {
  fullyQualifiedName?: string;
  dataModel?: { columns?: unknown[] };
};

export const OVERVIEW = 'overview-tab';
export const SCHEMA = 'schema-tab';
export const LINEAGE = 'lineage-tab';
export const DATA_QUALITY = 'data-quality-tab';
export const CUSTOM_PROPERTIES = 'custom-properties-tab';
const ALL_TABS = [OVERVIEW, SCHEMA, LINEAGE, DATA_QUALITY, CUSTOM_PROPERTIES];

export interface PanelConfig {
  /** The asset's search index alias, and the `entityType` its hits carry. */
  entityType: string;
  /** Its Explore tab. */
  tab: string;
  endpoint: string;
  make: () => PanelEntity;
  /** The panel's tabs (EntityRightPanelVerticalNav), by test id, in order. */
  tabs: string[];
  /** The overview's sections, by class; absent = every one of OVERVIEW_SECTIONS. */
  sections?: string[];
  /** Two of the schema tab's field cards: the one searched for, and another. */
  fields?: [string, string];
  /** Serves the schema tab's own reads; returns the server-side column searches. */
  serveSchema?: (entity: PanelEntity) => URLSearchParams[] | void;
}

const ref = (
  id: string,
  type: string,
  fullyQualifiedName: string
): EntityReference => ({
  id,
  type,
  name: fullyQualifiedName.split('.').pop(),
  fullyQualifiedName,
});

const TABLE_COLUMNS = ALL_COLUMNS.slice(0, 2);

const fieldColumn = (parent: string, name: string): Column => ({
  name,
  dataType: DataType.String,
  fullyQualifiedName: `${parent}.${name}`,
  tags: [],
});

const DATABASE = makeDatabase();
const SCHEMA_ENTITY = makeDatabaseSchema();
const CONTAINER = makeContainer();

/** The tables a database schema's panel lists (`GET /tables?databaseSchema=`). */
const SCHEMA_TABLES = ['pw_customers', 'pw_orders'].map((name, i) =>
  makeTable({
    id: `9d4e5f60-0000-4000-8000-00000000000${i + 1}`,
    name,
    fullyQualifiedName: `${SCHEMA_ENTITY.fullyQualifiedName}.${name}`,
    columns: [],
  })
);

export const PANEL_ENTITIES = {
  Table: {
    entityType: 'table',
    tab: 'tables',
    endpoint: 'tables',
    make: () => makeTable({ ...UNTOUCHED, columns: TABLE_COLUMNS }),
    tabs: [OVERVIEW, SCHEMA, LINEAGE, DATA_QUALITY, CUSTOM_PROPERTIES],
    fields: [TABLE_COLUMNS[0].name, TABLE_COLUMNS[1].name],
    serveSchema: () => serveColumns('tables', TABLE_COLUMNS).searches,
  },
  Dashboard: {
    entityType: 'dashboard',
    tab: 'dashboards',
    endpoint: 'dashboards',
    make: () => ({
      ...makeDashboard(),
      charts: ['pw_revenue_chart', 'pw_orders_chart'].map((name, i) =>
        ref(
          `9d4e5f60-0000-4000-8000-00000000001${i}`,
          'chart',
          `pw_dashboard_service.${name}`
        )
      ),
    }),
    tabs: [OVERVIEW, SCHEMA, LINEAGE, CUSTOM_PROPERTIES],
    fields: ['pw_revenue_chart', 'pw_orders_chart'],
  },
  Pipeline: {
    entityType: 'pipeline',
    tab: 'pipelines',
    endpoint: 'pipelines',
    make: makePipeline,
    tabs: [OVERVIEW, SCHEMA, LINEAGE, CUSTOM_PROPERTIES],
    fields: ['pw_task_2', 'pw_task'],
  },
  Topic: {
    entityType: 'topic',
    tab: 'topics',
    endpoint: 'topics',
    make: makeTopic,
    tabs: [OVERVIEW, SCHEMA, LINEAGE, CUSTOM_PROPERTIES],
    fields: ['order_id', 'customer_id'],
  },
  Database: {
    entityType: 'database',
    tab: 'database',
    endpoint: 'databases',
    make: () => ({
      ...DATABASE,
      ...UNTOUCHED,
      databaseSchemas: ['pw_sales', 'pw_marketing'].map((name, i) =>
        ref(
          `9d4e5f60-0000-4000-8000-00000000002${i}`,
          'databaseSchema',
          `${DATABASE.fullyQualifiedName}.${name}`
        )
      ),
    }),
    tabs: [OVERVIEW, SCHEMA, CUSTOM_PROPERTIES],
    fields: ['pw_sales', 'pw_marketing'],
  },
  DatabaseSchema: {
    entityType: 'databaseSchema',
    tab: 'databaseSchema',
    endpoint: 'databaseSchemas',
    make: () => ({ ...SCHEMA_ENTITY, ...UNTOUCHED }),
    tabs: [OVERVIEW, SCHEMA, CUSTOM_PROPERTIES],
    fields: ['pw_customers', 'pw_orders'],
    serveSchema: () => {
      worker.use(
        http.get('/api/v1/tables', ({ request }) =>
          new URL(request.url).searchParams.get('databaseSchema') ===
          SCHEMA_ENTITY.fullyQualifiedName
            ? HttpResponse.json({
                data: SCHEMA_TABLES,
                paging: { total: SCHEMA_TABLES.length },
              })
            : HttpResponse.json(EMPTY_LIST)
        )
      );
    },
  },
  DashboardDataModel: {
    entityType: 'dashboardDataModel',
    tab: 'dashboardDataModel',
    endpoint: 'dashboard/datamodels',
    make: makeDashboardDataModel,
    tabs: [OVERVIEW, SCHEMA, LINEAGE, CUSTOM_PROPERTIES],
    fields: ['order_id', 'customer_id'],
    serveSchema: (entity) =>
      serveColumns('dashboard/datamodels', entity.columns ?? []).searches,
  },
  MlModel: {
    entityType: 'mlmodel',
    tab: 'mlmodels',
    endpoint: 'mlmodels',
    make: makeMlModel,
    tabs: [OVERVIEW, LINEAGE, CUSTOM_PROPERTIES],
  },
  Container: {
    entityType: 'container',
    tab: 'containers',
    endpoint: 'containers',
    // Explore's hits leave the data model out; the panel fetches it.
    make: () => ({
      ...CONTAINER,
      dataModel: {
        isPartitioned: false,
        columns: ['order_id', 'customer_id'].map((name) =>
          fieldColumn(CONTAINER.fullyQualifiedName ?? '', name)
        ),
      },
    }),
    tabs: [OVERVIEW, SCHEMA, LINEAGE, CUSTOM_PROPERTIES],
    fields: ['order_id', 'customer_id'],
  },
  SearchIndex: {
    entityType: 'searchIndex',
    tab: 'searchIndexes',
    endpoint: 'searchIndexes',
    make: makeSearchIndex,
    tabs: [OVERVIEW, SCHEMA, LINEAGE, CUSTOM_PROPERTIES],
    fields: ['order_id', 'customer_id'],
  },
  // DataAssetSummaryPanelV1's knowledge page layout has no tier, domain or
  // data product section.
  KnowledgeCenter: {
    entityType: 'page',
    tab: 'knowledgePages',
    endpoint: 'contextCenter/pages',
    make: makeKnowledgePage,
    tabs: [OVERVIEW],
    sections: [
      'description-section',
      'tags-section',
      'owners-section',
      'glossary-terms-section',
    ],
  },
} satisfies Record<string, PanelConfig>;

export type PanelLabel = keyof typeof PANEL_ENTITIES;

/** The one custom property the panel's Custom Properties tab lists. */
const CUSTOM_PROPERTY = customProperty('string', 'cp-string');

export const panel = () => page.getByTestId('entity-summary-panel-container');
export const section = (name: string) => panel().getByCSS(`.${name}`);

/** A node of a lineage response, as the search index stores it. */
export interface LineageNodeDoc {
  id: string;
  name: string;
  displayName?: string;
  fullyQualifiedName?: string;
  entityType: string;
}

const lineageNode = (doc: LineageNodeDoc, nodeDepth: number) => [
  doc.fullyQualifiedName,
  { entity: { type: doc.entityType, ...doc }, nodeDepth, paging: {} },
];

const lineageEdge = (from: LineageNodeDoc, to: LineageNodeDoc) => [
  `${from.fullyQualifiedName}-->${to.fullyQualifiedName}`,
  {
    fromEntity: {
      id: from.id,
      type: from.entityType,
      fullyQualifiedName: from.fullyQualifiedName,
    },
    toEntity: {
      id: to.id,
      type: to.entityType,
      fullyQualifiedName: to.fullyQualifiedName,
    },
  },
];

const depthInfo = (count: number) => (count ? [{ depth: 1, count }] : []);

/**
 * The panel's lineage reads: `getLineage` (one hop each way, as
 * LineageResource answers it, nodes keyed by FQN and edges by
 * `from-->to`) and the overview's `getPaginationInfo`. Returns each
 * `getLineage` query.
 */
export const serveLineageTab = (
  root: LineageNodeDoc,
  {
    upstream = [],
    downstream = [],
  }: { upstream?: LineageNodeDoc[]; downstream?: LineageNodeDoc[] } = {}
) => {
  const requests: URLSearchParams[] = [];

  worker.use(
    http.get('/api/v1/lineage/getLineage', ({ request }) => {
      requests.push(new URL(request.url).searchParams);

      return HttpResponse.json({
        nodes: Object.fromEntries([
          lineageNode(root, 0),
          ...upstream.map((doc) => lineageNode(doc, -1)),
          ...downstream.map((doc) => lineageNode(doc, 1)),
        ]),
        upstreamEdges: Object.fromEntries(
          upstream.map((doc) => lineageEdge(doc, root))
        ),
        downstreamEdges: Object.fromEntries(
          downstream.map((doc) => lineageEdge(root, doc))
        ),
      });
    }),
    http.get('/api/v1/lineage/getPaginationInfo', () =>
      HttpResponse.json({
        upstreamDepthInfo: depthInfo(upstream.length),
        downstreamDepthInfo: depthInfo(downstream.length),
        maxUpstreamDepth: upstream.length ? 1 : 0,
        maxDownstreamDepth: downstream.length ? 1 : 0,
        totalUpstreamEntities: upstream.length,
        totalDownstreamEntities: downstream.length,
      })
    )
  );

  return requests;
};

/** Explore's hit for `entity`: the search index leaves a container's data model out. */
const hitOf = (config: PanelConfig, entity: PanelEntity) => {
  const { dataModel: _dataModel, ...hit } = entity;

  return { ...hit, entityType: config.entityType } as PanelEntity &
    LineageNodeDoc;
};

export interface OpenPanel {
  server: EntityServer<PanelEntity>;
  /** Every search the page sent (Explore's own and the pickers'). */
  searches: URLSearchParams[];
  /** Each server-side column search the schema tab sent (Table, DashboardDataModel). */
  columnSearches: URLSearchParams[];
  /** Each `getLineage` query the lineage tab sent. */
  lineage: URLSearchParams[];
  /** Unmounts and opens Explore and the panel again, as a reload would. */
  reopen: () => Promise<void>;
}

/**
 * The app's shared query client caches entity permissions for minutes, across
 * the tests of a file; forget them so this test's persona answers its own.
 */
export const forgetPermissions = () => queryClient.clear();

/** Clicks the hit for `fqn` and waits for the panel to show it. */
export const selectHit = async (fqn: string, name: string) => {
  const card = page.getByTestId(`table-data-card_${fqn}`);

  await expect.element(card, { timeout: scaled(60_000) }).toBeVisible();

  await userEvent.click(card);

  await expect
    .element(panel().getByTestId('entity-link'))
    .toHaveTextContent(name);
};

/**
 * Serves `entity` as Explore's only hit and everything the panel reads, with
 * permissions answered for `persona`, then opens the asset's Explore tab
 * signed in as that persona and selects the hit.
 */
export const openPanel = async (
  config: PanelConfig,
  persona: Persona = ADMIN,
  entity: PanelEntity = config.make(),
  lineage: Parameters<typeof serveLineageTab>[1] = {}
): Promise<OpenPanel> => {
  forgetPermissions();
  const hit = hitOf(config, entity);
  const searches = servePickers({
    [config.entityType]: [hit],
    // Explore searches `dataAsset` before it settles on the tab's index.
    dataAsset: [hit],
  });
  const server = serveEntity<PanelEntity>(config.endpoint, entity, {
    ...persona.user,
    type: 'user',
  });
  servePersona(persona, () => server.current());
  const columnSearches = config.serveSchema?.(entity) ?? [];
  serveEntityType(config.entityType, [CUSTOM_PROPERTY]);
  const lineageRequests = serveLineageTab(hit, lineage);
  worker.use(
    // The overview's and the data quality tab's incidents: none.
    http.get('/api/v1/dataQuality/testCases/testCaseIncidentStatus', () =>
      HttpResponse.json(EMPTY_LIST)
    )
  );
  const open = async () => {
    const screen = await renderApp(`/explore/${config.tab}`, persona.user);
    await selectHit(entity.fullyQualifiedName ?? '', entity.name);

    return screen;
  };
  let screen = await open();

  return {
    server,
    searches,
    columnSearches,
    lineage: lineageRequests,
    reopen: async () => {
      await screen.unmount();
      screen = await open();
    },
  };
};

/** Selects a panel tab; a click a re-render drops is made again. */
export const openTab = async (testId: string) => {
  const tab = panel().getByTestId(testId);

  await expect
    .poll(
      async () => {
        if (tab.element().getAttribute('aria-selected') !== 'true') {
          await userEvent.click(tab).catch(() => undefined);
        }

        return tab.element().getAttribute('aria-selected');
      },
      { timeout: scaled(10_000), interval: 300 }
    )
    .toBe('true');
};

const DESCRIPTION = 'Explore right panel description';

/** Saves `text` (or clears it with '') from the overview's description. */
export const editDescription = async (
  server: EntityServer<PanelEntity>,
  text: string
) => {
  const before = server.current().description;
  const writes = server.patches.length;
  await saveDescription(panel().getByTestId('edit-description'), text);

  await expect.poll(() => server.patches.length).toBe(writes + 1);

  const value = text ? `<p>${text}</p>` : '';

  expect(server.patches.at(-1)).toEqual([
    { op: before ? 'replace' : 'add', path: '/description', value },
  ]);
  expect(server.current().description).toBe(value);

  await (text
    ? expect.element(section('description-section')).toHaveTextContent(text)
    : expect
        .element(section('description-section'))
        .toHaveTextContent('No description added'));
};

const TIER = 'Tier.Tier1';

/** Picks `tier` from the overview, or clears it when `tier` is undefined. */
export const editTier = async (
  server: EntityServer<PanelEntity>,
  tier?: string
) => {
  await userEvent.click(panel().getByTestId('edit-icon-tier'));
  const menu = page.getByTestId('drop-down-menu');
  await userEvent.click(menu.getByTestId(tier ?? 'clear-filter-btn'));

  await expect
    .poll(() => tagFqns(server.current()).filter((t) => t.startsWith('Tier.')))
    .toEqual(tier ? [tier] : []);
  await (tier
    ? expect
        .element(panel().getByTestId('Tier'))
        .toHaveTextContent(tier.split('.')[1])
    : expect
        .element(section('tier-section'))
        .toHaveTextContent('No Tier assigned'));
};

export const tagChip = (fqn: string) =>
  panel().getByTestId('tags-section-container').getByTestId(`tag-${fqn}`);

/** Toggles a classification tag from the overview to `select`. */
export const editTag = async (
  server: EntityServer<PanelEntity>,
  fqn: string,
  select: boolean
) => {
  await pickTag(panel().getByTestId('edit-icon-tags'), fqn, select);

  await expect.poll(() => tagFqns(server.current()).includes(fqn)).toBe(select);
  await (select
    ? expect.element(tagChip(fqn)).toBeVisible()
    : expect.element(tagChip(fqn)).not.toBeInTheDocument());
};

/** Toggles a glossary term from the overview to `select`. */
export const editGlossaryTerm = async (
  server: EntityServer<PanelEntity>,
  term: (typeof GLOSSARY_TERMS)[number],
  select: boolean
) => {
  const fqn = term.fullyQualifiedName ?? '';
  await pickGlossaryTerm(
    panel().getByTestId('edit-glossary-terms'),
    term,
    select
  );
  const chip = panel()
    .getByTestId('glossary-container')
    .getByTestId(`tag-${fqn}`);

  await expect.poll(() => tagFqns(server.current()).includes(fqn)).toBe(select);
  await (select
    ? expect.element(chip).toBeVisible()
    : expect.element(chip).not.toBeInTheDocument());
};

/** Replaces the owners from the overview with `users` (none clears them). */
export const editOwners = async (
  server: EntityServer<PanelEntity>,
  users: typeof USERS
) => {
  await setUserOwners(users, true, 'edit-owners');

  await expect
    .poll(() => (server.current().owners ?? []).map((o) => o.id))
    .toEqual(users.map((u) => u.id));

  for (const user of USERS) {
    const chip = section('owners-section').getByTestId(user.displayName);
    await (users.includes(user)
      ? expect.element(chip).toBeVisible()
      : expect.element(chip).not.toBeInTheDocument());
  }
};

/** Sets (or, when set, clears) `domain` from the overview. */
export const editDomain = async (
  server: EntityServer<PanelEntity>,
  domain: (typeof DOMAINS)[number],
  set: boolean
) => {
  await toggleDomain(domain);

  await expect
    .poll(() =>
      (server.current().domains ?? []).map((d) => d.fullyQualifiedName)
    )
    .toEqual(set ? [domain.fullyQualifiedName] : []);
  await (set
    ? expect
        .element(section('domains-section'))
        .toHaveTextContent(domain.displayName ?? '')
    : expect
        .element(section('domains-section'))
        .toHaveTextContent('No Domains assigned'));
};

/** The overview's edit controls a persona may not see. */
const EDIT_CONTROLS = {
  description: 'edit-description',
  owners: 'edit-owners',
  tags: 'edit-icon-tags',
  glossaryTerms: 'edit-glossary-terms',
  tier: 'edit-icon-tier',
  domains: 'add-domain',
  dataProducts: 'edit-data-products',
} as const;

/** Each control in `shown` is visible and every other one is absent. */
export const expectEditControls = async (
  shown: (keyof typeof EDIT_CONTROLS)[]
) => {
  // Wait for the permission-driven render before checking what is absent.
  await expect
    .element(panel().getByTestId(EDIT_CONTROLS[shown[0]]))
    .toBeVisible();

  for (const [name, testId] of Object.entries(EDIT_CONTROLS)) {
    const control = panel().getByTestId(testId);
    await (shown.includes(name as keyof typeof EDIT_CONTROLS)
      ? expect.element(control).toBeVisible()
      : expect.element(control).not.toBeInTheDocument());
  }
};

type TabCheck = (config: PanelConfig, opened: OpenPanel) => Promise<void>;

export const OVERVIEW_SECTIONS = [
  'description-section',
  'tags-section',
  'tier-section',
  'owners-section',
  'domains-section',
  'glossary-terms-section',
];

/** What each tab holds once selected. */
const TAB_CHECKS: Record<string, TabCheck> = {
  [OVERVIEW]: async (config) => {
    const shown = config.sections ?? OVERVIEW_SECTIONS;
    for (const name of OVERVIEW_SECTIONS) {
      await (shown.includes(name)
        ? expect.element(section(name)).toBeVisible()
        : expect.element(section(name)).not.toBeInTheDocument());
    }
  },
  [SCHEMA]: async (config) => {
    await expect.element(panel().getByTestId('searchbar')).toBeVisible();
    for (const field of config.fields ?? []) {
      await expect
        .element(panel().getByTestId(`field-card-${field}`))
        .toBeVisible();
    }
  },
  // The upstream/downstream switch, and the `getLineage` request behind it.
  [LINEAGE]: async (config, opened) => {
    const content = section('lineage-tab-content');
    for (const direction of ['downstream', 'upstream', 'downstream']) {
      await userEvent.click(content.getByTestId(`${direction}-button-text`));

      await expect
        .element(content.getByTestId(`${direction}-button-active`))
        .toBeVisible();
    }
    // The lineage request is recorded when MSW answers it; wait for it rather
    // than read an empty list.
    await expect.poll(() => opened.lineage.length).toBeGreaterThan(0);
    const [request] = opened.lineage;

    expect(request.get('fqn')).toBe(config.make().fullyQualifiedName);
    expect(request.get('type')).toBe(config.entityType);
  },
  [DATA_QUALITY]: async () => {
    const container = section('data-quality-tab-container');
    await expect
      .element(container.getByRole('tab', { name: /incident/i }))
      .toBeVisible();
    await expect
      .element(container.getByTestId('no-data-placeholder').first())
      .toBeVisible();

    expect(container.getByCSS('.test-case-card').elements()).toHaveLength(0);
  },
  [CUSTOM_PROPERTIES]: async () => {
    await expect
      .element(
        section('custom-properties-section-container')
          .getByTestId(`custom-property-${CUSTOM_PROPERTY.name}-row`)
          .getByTestId('property-name')
      )
      .toHaveTextContent(CUSTOM_PROPERTY.name);
  },
};

/**
 * Shows exactly the type's tabs, then opens each and checks what it holds, as
 * the spec's "view all tabs" and tab-content checks do.
 */
export const visitTabs = async (config: PanelConfig, opened: OpenPanel) => {
  for (const tab of ALL_TABS) {
    await (config.tabs.includes(tab)
      ? expect.element(panel().getByTestId(tab)).toBeVisible()
      : expect.element(panel().getByTestId(tab)).not.toBeInTheDocument());
  }

  for (const tab of config.tabs) {
    await openTab(tab);
    await TAB_CHECKS[tab](config, opened);
  }
};

const fieldCard = (name: string) => panel().getByTestId(`field-card-${name}`);

/**
 * The schema tab's search: a field's name keeps only that field, clearing
 * brings every field back, and a name nothing has shows the empty state.
 * Table and data model columns are searched on the server (`q`).
 */
const searchSchema = async (config: PanelConfig, opened: OpenPanel) => {
  const [searched, other] = config.fields ?? ['', ''];
  const search = panel().getByTestId('searchbar');
  await openTab(SCHEMA);

  await expect.element(fieldCard(other)).toBeVisible();

  await userEvent.fill(search, searched);

  await expect.element(fieldCard(other)).not.toBeInTheDocument();
  await expect.element(fieldCard(searched)).toBeVisible();

  await userEvent.clear(search);

  await expect.element(fieldCard(other)).toBeVisible();
  await expect.element(fieldCard(searched)).toBeVisible();

  await userEvent.fill(search, 'zzz_no_match_xyz');

  await expect.element(fieldCard(searched)).not.toBeInTheDocument();
  await expect
    .element(panel().getByTestId('no-data-placeholder'))
    .toBeVisible();

  if (['table', 'dashboardDataModel'].includes(config.entityType)) {
    expect(opened.columnSearches.map((q) => q.get('q'))).toEqual([
      searched,
      'zzz_no_match_xyz',
    ]);
  }
};

/** The persona edits the overview's description, tags, glossary term and tier. */
const editAsPersona = async (server: EntityServer<PanelEntity>) => {
  await editDescription(server, DESCRIPTION);
  await editTag(server, PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '', true);
  await editGlossaryTerm(server, GLOSSARY_TERMS[0], true);
  await editTier(server, TIER);
};

/** An asset already in a domain, so the data product control would show for an admin. */
const inDomain = (config: PanelConfig): PanelEntity => ({
  ...config.make(),
  domains: [
    ref(
      DOMAINS[0].id,
      'domain',
      DOMAINS[0].fullyQualifiedName ?? DOMAINS[0].name
    ),
  ],
});

export const describeExploreRightPanel = (label: PanelLabel) => {
  const config: PanelConfig = PANEL_ENTITIES[label];

  describe(`${label} in the Explore right panel`, suiteTimeout(150_000), () => {
    test('shows its tabs and what each one holds', async () => {
      const opened = await openPanel(config);

      await visitTabs(config, opened);
    });

    test('edits, then removes, description, tags, tier, glossary term, owner and domain from the overview', async () => {
      const opened = await openPanel(config);
      const { server } = opened;
      const [tag1, tag2] = [
        PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '',
        PII_NONE.fullyQualifiedName ?? '',
      ];

      await editDescription(server, DESCRIPTION);
      await editTag(server, tag1, true);
      await editTag(server, tag2, true);

      await expect.element(tagChip(tag1)).toBeVisible();

      await editTier(server, TIER);
      await editGlossaryTerm(server, GLOSSARY_TERMS[0], true);
      await editOwners(server, [USERS[0]]);
      await editDomain(server, DOMAINS[0], true);

      // With a domain set, an admin may add data products.
      await expect
        .element(panel().getByTestId('edit-data-products'))
        .toBeVisible();

      await editTag(server, tag2, false);
      await editTag(server, tag1, false);
      await editTier(server);
      await editGlossaryTerm(server, GLOSSARY_TERMS[0], false);
      await editDomain(server, DOMAINS[0], false);
      await editOwners(server, []);
      await editDescription(server, '');

      // Reopened, the panel shows what the server holds: nothing.
      await opened.reopen();

      await expect
        .element(section('tags-section'))
        .toHaveTextContent('No Tags assigned');
      await expect
        .element(section('tier-section'))
        .toHaveTextContent('No Tier assigned');
      await expect
        .element(section('glossary-terms-section'))
        .toHaveTextContent('No Glossary Terms assigned');
      await expect
        .element(section('domains-section'))
        .toHaveTextContent('No Domains assigned');
      await expect
        .element(section('owners-section').getByTestId(USERS[0].displayName))
        .not.toBeInTheDocument();
      await expect
        .element(section('description-section'))
        .toHaveTextContent('No description added');
      expect(server.current()).toMatchObject({
        description: '',
        tags: [],
        owners: [],
        domains: [],
      });
    });

    if (config.fields) {
      test('schema tab: a search keeps the matching field, clearing restores every field, no match shows the empty state', async () => {
        const opened = await openPanel(config);

        await searchSchema(config, opened);
      });
    }

    test('Data Steward edits description, owners, tags, glossary terms and tier, but not domains or data products, and opens every tab', async () => {
      const opened = await openPanel(config, DATA_STEWARD, inDomain(config));
      const { server } = opened;

      await expectEditControls([
        'description',
        'owners',
        'tags',
        'glossaryTerms',
        'tier',
      ]);

      await editAsPersona(server);
      await editOwners(server, [USERS[0]]);

      await visitTabs(config, opened);
    });

    test('Data Consumer, on an ownerless asset, edits description, tags, glossary terms and tier, gets the owner control, not domains or data products, and opens every tab', async () => {
      const opened = await openPanel(config, DATA_CONSUMER, inDomain(config));

      // noOwner() grants EditOwners on an ownerless asset.
      await expectEditControls([
        'description',
        'owners',
        'tags',
        'glossaryTerms',
        'tier',
      ]);

      await editAsPersona(opened.server);

      await visitTabs(config, opened);
    });
  });
};
