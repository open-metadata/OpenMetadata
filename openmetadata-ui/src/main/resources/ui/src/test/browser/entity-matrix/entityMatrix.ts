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
 * What the entity-matrix contracts (one per persona, ported from
 * playwright/e2e/Pages/EntityData<Persona>.spec.ts) share: the 15 entity types
 * the specs iterate, how each one's page is served, and the user-level steps
 * (pick owners, toggle tags, edit a description, vote, follow) with the
 * assertions on what the page sent and what it shows after the round trip.
 */
import { escapeRegExp } from 'lodash';
import { http, HttpResponse } from 'msw';
import { expect } from 'vitest';
import { Locator, locators, page, userEvent } from 'vitest/browser';
import { APIEndpoint } from '../../../generated/entity/data/apiEndpoint';
import { Mlmodel } from '../../../generated/entity/data/mlmodel';
import { Pipeline } from '../../../generated/entity/data/pipeline';
import { SearchIndex } from '../../../generated/entity/data/searchIndex';
import {
  Column,
  EntityReference,
  TagLabel,
} from '../../../generated/entity/data/table';
import {
  Field as TopicField,
  Topic,
} from '../../../generated/entity/data/topic';
import { AssetCertification } from '../../../generated/type/assetCertification';
import { AnnouncementServer } from '../fixtures/announcements';
import {
  makeApiEndpoint,
  makeChart,
  makeContainer,
  makeDashboard,
  makeDashboardDataModel,
  makeDirectory,
  makeFile,
  makeMetric,
  makeMlModel,
  makePipeline,
  makeSearchIndex,
  makeSpreadsheet,
  makeStoredProcedure,
  makeTopic,
  makeWorksheet,
  UNTOUCHED,
} from '../fixtures/dataAssets';
import { DATA_PRODUCTS, DOMAINS, serveDomains } from '../fixtures/domains';
import {
  EntityServer,
  SEEDED_ENTITY_RULES,
  ServedEntityRule,
  serveEntity,
  serveEntityRules,
} from '../fixtures/entityPage';
import { GLOSSARY_TERMS, serveGlossary } from '../fixtures/glossary';
import { Persona, servePersona } from '../fixtures/personas';
import { SearchCorpus, serveSearch } from '../fixtures/search';
import {
  ALL_COLUMNS,
  ColumnLike,
  makeTable,
  serveColumns,
  TABLE_FQN,
} from '../fixtures/table';
import {
  CERTIFICATIONS,
  CLASSIFICATION_TAGS,
  PERSONAL_DATA_PERSONAL,
  PII_NONE,
  serveCertifications,
  serveTiers,
} from '../fixtures/tags';
import { EMPTY_LIST, worker } from '../msw';
import { renderApp, RenderAppOptions } from '../renderWithApp';
import { scaled } from '../timeouts';

declare module 'vitest/browser' {
  interface LocatorSelectors {
    getByCSS(css: string): Locator;
  }
}

locators.extend({
  getByCSS(css: string) {
    return `css=${css}`;
  },
});

const person = (n: number) => ({
  id: `0a8f0c1e-0000-4000-8000-0000000001${String(n).padStart(2, '0')}`,
  name: `pw_owner_${n}`,
  displayName: `PW Owner ${n}`,
  fullyQualifiedName: `pw_owner_${n}`,
  entityType: 'user',
  type: 'user',
  deleted: false,
});

export const USERS = [person(1), person(2), person(3)];

const team = (n: number) => ({
  id: `0a8f0c1e-0000-4000-8000-0000000002${String(n).padStart(2, '0')}`,
  name: `pw_team_${n}`,
  displayName: `PW Team ${n}`,
  fullyQualifiedName: `pw_team_${n}`,
  entityType: 'team',
  type: 'team',
  teamType: 'Group',
  deleted: false,
});

export const TEAMS = [team(1), team(2)];

/** The fields every steward edit touches; each generated entity type has them. */
export interface EntityLike {
  id: string;
  name: string;
  description?: string;
  displayName?: string;
  tags?: TagLabel[];
  owners?: EntityReference[];
  domains?: EntityReference[];
  dataProducts?: EntityReference[];
  certification?: AssetCertification;
  deleted?: boolean;
  // Where each type keeps the children its page lists.
  columns?: Column[];
  messageSchema?: Topic['messageSchema'];
  requestSchema?: APIEndpoint['requestSchema'];
  tasks?: Pipeline['tasks'];
  mlFeatures?: Mlmodel['mlFeatures'];
  fields?: SearchIndex['fields'];
}

/** A child row (column, field, task, feature) as the server holds it. */
interface Child {
  name: string;
  description?: string;
  displayName?: string;
  tags?: TagLabel[];
}

export interface ChildServer {
  current: () => Child;
  /** Every write that changed a child, wherever the page sent it. */
  writes: () => unknown[];
  /** Each `GET /columns/name/{fqn}`; only table-like children are read that way. */
  reads?: () => string[];
  /** Each server-side column search (table-like children). */
  searches?: () => URLSearchParams[];
}

export type EntityLabel =
  | 'ApiEndpoint'
  | 'Table'
  | 'StoredProcedure'
  | 'Dashboard'
  | 'Pipeline'
  | 'Topic'
  | 'MlModel'
  | 'Container'
  | 'SearchIndex'
  | 'DashboardDataModel'
  | 'Metric'
  | 'Directory'
  | 'File'
  | 'Spreadsheet'
  | 'Worksheet'
  | 'Chart';

/** How one details page is served: its URL, API endpoint and fixture. */
export interface PageConfig {
  url: string;
  endpoint: string;
  make: () => EntityLike;
  /** Mocks the page's other calls; returns the first child's store if it has children. */
  serveExtras: (server: EntityServer<EntityLike>) => ChildServer | void;
  /** What the user does once the page is up to reach the widgets (e.g. open a tab). */
  afterMount?: () => Promise<void>;
}

export interface EntityConfig extends PageConfig {
  label: EntityLabel;
  /** Mirrors the Playwright class's `childrenTabId`; absent = no child tests. */
  children?: {
    tabId: string;
    /** The first child's row key: `data-row-key` (`data-testid` for MlModel), as in the spec. */
    rowId: string;
    rowSelector?: 'data-row-key' | 'data-testid';
    /** Children carry an editable display name (Table, DashboardDataModel). */
    displayName?: boolean;
  };
}

/** A child that lives inside the entity, so the page edits it with a PATCH on the entity. */
const childOf = (
  server: EntityServer<EntityLike>,
  read: (entity: EntityLike) => Child | undefined
): ChildServer => ({
  current: () => read(server.current()) ?? { name: '' },
  writes: () => server.patches,
});

/** A table-like child the page edits through `PUT /columns/name/{fqn}`. */
const columnOf = (parent: string, columns: Column[]): ChildServer => {
  const store = serveColumns(parent, columns);

  return {
    current: () => store.current()[0],
    writes: () => store.updates,
    reads: () => store.reads,
    searches: () => store.searches,
  };
};

/** Where an entity keeps the columns its page lists. */
interface HeldColumns<C extends ColumnLike> {
  read: (entity: EntityLike) => C[];
  write: (entity: EntityLike, columns: C[]) => EntityLike;
}

const DATA_MODEL_COLUMNS: HeldColumns<Column> = {
  read: (entity) => entity.columns ?? [],
  write: (entity, columns) => ({ ...entity, columns }),
};

/** A topic's schema fields, which the page lists and edits like columns. */
const TOPIC_FIELDS: HeldColumns<TopicField> = {
  read: (entity) => entity.messageSchema?.schemaFields ?? [],
  write: (entity, schemaFields) => ({
    ...entity,
    messageSchema: { ...entity.messageSchema, schemaFields },
  }),
};

/**
 * Columns held inside the entity (a data model's columns, a topic's schema
 * fields): the page lists them through `/<parent>/name/{fqn}/columns`, edits a
 * row with `PUT /columns/name/{fqn}` and the detail panel with a PATCH on the
 * entity, and both land in the same columns, as on the server.
 */
const entityColumnsOf = <C extends ColumnLike & Child>(
  parent: string,
  server: EntityServer<EntityLike>,
  held: HeldColumns<C>
): ChildServer => {
  const columns = () => held.read(server.current());
  const store = serveColumns(parent, [], {
    read: columns,
    write: (next) => server.replace(held.write(server.current(), next)),
  });

  return {
    current: () => columns()[0],
    writes: () => [...store.updates, ...server.patches],
    reads: () => store.reads,
    searches: () => store.searches,
  };
};

const at = (route: string, fqn?: string) =>
  `/${route}/${encodeURIComponent(fqn ?? '')}`;

// The flows edit the first column only; a short schema keeps every re-render
// of the columns table cheap (120 columns made each Table test ~2x slower).
const SHORT_COLUMNS = ALL_COLUMNS.slice(0, 15);

const ENTITIES: EntityConfig[] = [
  {
    label: 'ApiEndpoint',
    url: at('apiEndpoint', makeApiEndpoint().fullyQualifiedName),
    endpoint: 'apiEndpoints',
    make: makeApiEndpoint,
    serveExtras: (server) =>
      childOf(server, (e) => e.requestSchema?.schemaFields?.[0]),
    children: {
      tabId: 'schema',
      rowId:
        makeApiEndpoint().requestSchema?.schemaFields?.[0].fullyQualifiedName ??
        '',
    },
  },
  {
    label: 'Table',
    url: at('table', TABLE_FQN),
    endpoint: 'tables',
    make: () => makeTable(UNTOUCHED),
    serveExtras: () => {
      worker.use(
        http.get('/api/v1/queries', () => HttpResponse.json(EMPTY_LIST))
      );

      return columnOf('tables', SHORT_COLUMNS);
    },
    children: {
      tabId: 'schema',
      rowId: SHORT_COLUMNS[0].fullyQualifiedName ?? '',
      displayName: true,
    },
  },
  {
    label: 'StoredProcedure',
    url: at('storedProcedure', makeStoredProcedure().fullyQualifiedName),
    endpoint: 'storedProcedures',
    make: makeStoredProcedure,
    serveExtras: () => undefined,
  },
  {
    label: 'Dashboard',
    url: at('dashboard', makeDashboard().fullyQualifiedName),
    endpoint: 'dashboards',
    make: makeDashboard,
    serveExtras: () => undefined,
  },
  {
    label: 'Pipeline',
    url: at('pipeline', makePipeline().fullyQualifiedName),
    endpoint: 'pipelines',
    make: makePipeline,
    serveExtras: (server) => childOf(server, (e) => e.tasks?.[0]),
    children: { tabId: 'tasks', rowId: makePipeline().tasks?.[0].name ?? '' },
  },
  {
    label: 'Topic',
    url: at('topic', makeTopic().fullyQualifiedName),
    endpoint: 'topics',
    make: makeTopic,
    serveExtras: (server) => entityColumnsOf('topics', server, TOPIC_FIELDS),
    children: {
      tabId: 'schema',
      rowId:
        makeTopic().messageSchema?.schemaFields?.[0].fullyQualifiedName ?? '',
    },
  },
  {
    label: 'MlModel',
    url: at('mlmodel', makeMlModel().fullyQualifiedName),
    endpoint: 'mlmodels',
    make: makeMlModel,
    serveExtras: (server) =>
      childOf(server, (e) => {
        const feature = e.mlFeatures?.[0];

        return feature && { ...feature, name: feature.name ?? '' };
      }),
    children: {
      tabId: 'features',
      rowId: `feature-card-${makeMlModel().mlFeatures?.[0].name}`,
      rowSelector: 'data-testid',
    },
  },
  {
    label: 'Container',
    url: at('container', makeContainer().fullyQualifiedName),
    endpoint: 'containers',
    make: makeContainer,
    serveExtras: () => {
      worker.use(
        http.get('/api/v1/containers/name/:fqn/children', () =>
          HttpResponse.json(EMPTY_LIST)
        ),
        http.get('/api/v1/containers/name/:fqn/ancestors', () =>
          HttpResponse.json([])
        )
      );
    },
  },
  {
    label: 'SearchIndex',
    url: at('searchIndex', makeSearchIndex().fullyQualifiedName),
    endpoint: 'searchIndexes',
    make: makeSearchIndex,
    serveExtras: (server) => childOf(server, (e) => e.fields?.[0]),
    children: {
      tabId: 'fields',
      rowId: makeSearchIndex().fields[0].fullyQualifiedName ?? '',
    },
  },
  {
    label: 'DashboardDataModel',
    url: at('dashboardDataModel', makeDashboardDataModel().fullyQualifiedName),
    endpoint: 'dashboard/datamodels',
    make: makeDashboardDataModel,
    serveExtras: (server) =>
      entityColumnsOf('dashboard/datamodels', server, DATA_MODEL_COLUMNS),
    children: {
      tabId: 'model',
      rowId: makeDashboardDataModel().columns[0].fullyQualifiedName ?? '',
      displayName: true,
    },
  },
  {
    label: 'Metric',
    url: at('metric', makeMetric().fullyQualifiedName),
    endpoint: 'metrics',
    make: makeMetric,
    serveExtras: (server) => {
      worker.use(
        http.get('/api/v1/metrics/:id/assets', () =>
          HttpResponse.json(EMPTY_LIST)
        ),
        http.get('/api/v1/metrics/:id/hierarchy', () =>
          HttpResponse.json({
            current: server.current(),
            ancestors: [],
            children: [],
            siblings: [],
            childrenPaging: { total: 0 },
            siblingPaging: { total: 0 },
          })
        )
      );
    },
  },
  {
    label: 'Directory',
    url: at('directory', makeDirectory().fullyQualifiedName),
    endpoint: 'drives/directories',
    make: makeDirectory,
    serveExtras: () => undefined,
  },
  {
    label: 'File',
    url: at('file', makeFile().fullyQualifiedName),
    endpoint: 'drives/files',
    make: makeFile,
    serveExtras: () => undefined,
  },
  {
    label: 'Spreadsheet',
    url: at('spreadsheet', makeSpreadsheet().fullyQualifiedName),
    endpoint: 'drives/spreadsheets',
    make: makeSpreadsheet,
    serveExtras: () => undefined,
  },
  {
    label: 'Worksheet',
    url: at('worksheet', makeWorksheet().fullyQualifiedName),
    endpoint: 'drives/worksheets',
    make: makeWorksheet,
    serveExtras: () => undefined,
  },
  {
    label: 'Chart',
    url: at('chart', makeChart().fullyQualifiedName),
    endpoint: 'charts',
    make: makeChart,
    serveExtras: () => undefined,
  },
];

/** Every entity type the matrix serves. */
export const ENTITY_LABELS = ENTITIES.map((entity) => entity.label);

export const header = () => page.getByTestId('data-assets-header');
export const usersPanel = () => page.getByTestId('owner-select-users-panel');

/**
 * Clicks `trigger` and waits for its `ready` element (a picker, a selected
 * tab); clicks again only if it still has not shown after a grace period. A
 * panel or header that re-renders under the click drops it, so nothing opens (the
 * Playwright helpers re-click for the same reason). Re-clicking sooner would
 * close a picker that is merely slow to open.
 */
export const openPicker = async (trigger: Locator, ready: Locator) => {
  // Plain polling, not expect.element in a try/catch: a failed browser
  // assertion fails the test even when the error is caught.
  for (let attempt = 1; attempt <= 4; attempt++) {
    if (!ready.query()) {
      await userEvent.click(trigger, { timeout: 5_000 }).catch(() => {
        // Detached by a re-render; the next attempt clicks it again.
      });
    }
    const deadline = Date.now() + 3_000;
    while (Date.now() < deadline) {
      if (ready.query()) {
        return;
      }
      await new Promise((resolve) => setTimeout(resolve, 100));
    }
  }

  throw new Error('Nothing opened after 4 clicks on the trigger');
};

/**
 * Picks `option` in the select inside `field` (a test id) the way a keyboard
 * user does: a focused select chooses the option whose name is typed. Its
 * popover is not used because a drawer or dialog re-lays out while it opens,
 * which detaches the option under a pointer click; that is also why this is
 * not queryBuilder's pointer-driven `pickSelect`.
 */
export const pickSelectOption = async (field: string, option: string) => {
  const trigger = page.getByTestId(field).getByRole('button');

  await expect.element(trigger).toBeVisible();

  const name = escapeRegExp(option);
  const exactly = new RegExp(`^\\s*${name}\\s*$`);
  (trigger.element() as HTMLElement).focus();
  await userEvent.keyboard(option);

  await expect
    .poll(() => trigger.element().textContent ?? '')
    .toMatch(new RegExp(`^\\s*${name}`));

  // Typeahead lands on the first option that starts with the typed text,
  // which can be a longer name ("Summary" for "Sum"); only then is the option
  // picked from the open list instead.
  if (!exactly.test(trigger.element().textContent ?? '')) {
    const exact = page.getByRole('option', { name: option, exact: true });
    await openPicker(trigger, exact);
    await userEvent.click(exact);
  }

  // Exact, so picking "Day" cannot pass on "Days".
  await expect.element(trigger).toHaveTextContent(exactly);
};

export const openOwnerPicker = async (
  tab: 'Users' | 'Teams',
  trigger = 'edit-owner'
) => {
  await userEvent.click(page.getByTestId(trigger));
  await userEvent.click(
    page.getByTestId('select-owner-tabs').getByRole('tab', { name: tab })
  );
};

/** Every search the mounted page sent; see `mountEntityPage`. */
let searches: URLSearchParams[] = [];

/** The searches the mounted page has sent so far. */
export const sentSearches = () => searches;

/**
 * Polls until a search sent after `from` matches `index` and contains `term`.
 * The pickers debounce their search, so allow for a slow runner rather than
 * expect.poll's 1 s default; a search that never fires still fails.
 */
export const searchLanded = (from: number, index: string, term: string) =>
  expect
    .poll(
      () =>
        searches
          .slice(from)
          .some(
            (q) =>
              q.get('index') === index &&
              (q.get('q') ?? '').toLowerCase().includes(term.toLowerCase())
          ),
      { timeout: 10_000 }
    )
    .toBe(true);

/**
 * Replaces the owners with `users` through the picker `trigger` opens, as a
 * user would; with `clear: false`, adds them to the owners already picked.
 */
export const setUserOwners = async (
  users: typeof USERS,
  clear = true,
  trigger?: string
) => {
  await openOwnerPicker('Users', trigger);
  if (clear) {
    await userEvent.click(usersPanel().getByTestId('clear-all-button'));
  }
  for (const user of users) {
    await userEvent.fill(
      page.getByTestId('owner-select-users-search-bar'),
      user.displayName
    );

    // The option may already be listed; wait for the debounced search too, so
    // it cannot fire after the test and land unmocked in the next one.
    await expect
      .poll(
        () => searches.some((q) => q.get('q')?.includes(user.displayName)),
        { timeout: 10_000 }
      )
      .toBe(true);

    await userEvent.click(
      page.getByTestId('owner-option').filter({ hasText: user.displayName })
    );
  }
  await userEvent.click(usersPanel().getByTestId('selectable-list-update-btn'));
};

export const expectOwners = async (
  server: Pick<EntityServer<EntityLike>, 'current'>,
  users: { id: string; displayName: string }[]
) => {
  const want = users.map((u) => u.id).sort();

  await expect
    .poll(() => (server.current().owners ?? []).map((o) => o.id).sort())
    .toEqual(want);

  for (const user of users) {
    await expect.element(header().getByTestId(user.displayName)).toBeVisible();
  }
};

/** Sets two user owners, replaces them with a third, then removes all. */
export const addReplaceRemoveUserOwners = async (
  server: EntityServer<EntityLike>
) => {
  await setUserOwners([USERS[0], USERS[2]]);
  await expectOwners(server, [USERS[0], USERS[2]]);

  await setUserOwners([USERS[1]]);
  await expectOwners(server, [USERS[1]]);

  await expect
    .element(header().getByTestId(USERS[0].displayName))
    .not.toBeInTheDocument();

  await openOwnerPicker('Users');
  await userEvent.click(usersPanel().getByTestId('clear-all-button'));
  await userEvent.click(usersPanel().getByTestId('selectable-list-update-btn'));
  await expectOwners(server, []);

  await expect
    .element(header().getByTestId(USERS[1].displayName))
    .not.toBeInTheDocument();
  expect(server.patches).toHaveLength(3);
};

/** Sets one team owner, replaces it with another, then removes it. */
export const addReplaceRemoveTeamOwner = async (
  server: EntityServer<EntityLike>
) => {
  for (const owner of TEAMS) {
    await openOwnerPicker('Teams');
    const from = searches.length;
    await userEvent.fill(
      page.getByTestId('owner-select-teams-search-bar'),
      owner.displayName
    );
    // The option may already be listed; wait for the debounced search too, so
    // it cannot fire after the test and land unmocked in the next one.
    await searchLanded(from, 'team', owner.displayName);
    await userEvent.click(
      page.getByTestId('owner-option').filter({ hasText: owner.displayName })
    );
    await expectOwners(server, [owner]);
  }

  await expect
    .element(header().getByTestId(TEAMS[0].displayName))
    .not.toBeInTheDocument();

  await userEvent.click(page.getByTestId('edit-owner'));
  await userEvent.click(page.getByTestId('remove-owner'));
  await expectOwners(server, []);

  await expect
    .element(header().getByTestId(TEAMS[1].displayName))
    .not.toBeInTheDocument();
  expect(server.patches).toHaveLength(3);
};

/** Renames the entity's display name from the manage menu; the name stays locked. */
export const updateDisplayName = async (server: EntityServer<EntityLike>) => {
  const displayName = `Cypress ${server.current().name} updated`;

  await userEvent.click(page.getByTestId('manage-button'));
  await userEvent.click(page.getByTestId('rename-button'));

  await expect
    .element(page.getByRole('textbox', { name: /^Name/ }))
    .toBeDisabled();

  await userEvent.fill(
    page.getByRole('textbox', { name: /Display Name/ }),
    displayName
  );
  await userEvent.click(page.getByTestId('save-button'));

  await expect
    .element(page.getByTestId('entity-header-display-name'))
    .toHaveTextContent(displayName);
  expect(server.patches).toEqual([
    [{ op: 'add', path: '/displayName', value: displayName }],
  ]);
};

export const DESCRIPTION =
  'Lorem ipsum dolor sit amet, consectetur adipiscing elit. Phasellus varius quam eu mi ullamcorper, in porttitor magna mollis.';

/**
 * Replaces the block editor's text. Clears it through the editor's own
 * select-all first: `fill` sets the DOM selection, which ProseMirror can read
 * a beat late, and the text is then appended to what was there.
 */
export const replaceEditorText = async (editor: Locator, text: string) => {
  await userEvent.click(editor);
  await userEvent.keyboard('{ControlOrMeta>}a{/ControlOrMeta}{Backspace}');

  await expect.poll(() => editor.element().textContent).toBe('');

  await userEvent.fill(editor, text);

  await expect.poll(() => editor.element().textContent).toBe(text);
};

/** Opens the rich-text editor from `trigger`, replaces its text and saves. */
export const saveDescription = async (trigger: Locator, text: string) => {
  // The block editor has no role or test id of its own; find it by class.
  const editor = page.getByCSS('.om-block-editor[contenteditable="true"]');
  await openPicker(trigger, editor);
  await userEvent.click(editor);
  await userEvent.keyboard('{ControlOrMeta>}a{/ControlOrMeta}{Backspace}');
  if (text) {
    await userEvent.fill(editor, text);
  }
  await userEvent.click(page.getByTestId('save'));
};

type Scope = ReturnType<typeof page.getByTestId>;

const isSelected = (option: Locator) => {
  const element = option.query();

  return element
    ? element.getAttribute('aria-checked') === 'true' ||
        element.getAttribute('data-selected') === 'true'
    : undefined;
};

/**
 * Clicks `option` until the DOM shows it `selected`. A picker re-renders its
 * options when a search lands, and a click inside that re-render is lost; the
 * page would then save without it. Reading the option's own state (tree
 * `data-selected`, menu `aria-checked`) makes each pick confirm itself.
 */
export const setSelected = (option: Locator, selected: boolean) =>
  expect
    .poll(
      async () => {
        if (isSelected(option) === !selected) {
          await userEvent.click(option, { timeout: 2_000 }).catch(() => {
            // Detached by a re-render; the next poll reads it again.
          });
        }

        return isSelected(option);
      },
      { timeout: 10_000, interval: 300 }
    )
    .toBe(selected);

/** Searches the open classification tag picker for `fqn` and sets its node. */
export const setTagInPicker = async (fqn: string, select?: boolean) => {
  const from = searches.length;
  await userEvent.fill(
    page.getByTestId('classification-tag-picker-search'),
    fqn
  );
  // Let this search land before picking: its results re-render the tree.
  await searchLanded(from, 'tag', fqn.split('.').pop() ?? fqn);

  for (const other of CLASSIFICATION_TAGS) {
    if (other.fullyQualifiedName !== fqn) {
      await expect
        .element(page.getByTestId(`tree-node-${other.fullyQualifiedName}`))
        .not.toBeInTheDocument();
    }
  }
  const node = page.getByTestId(`tree-node-${fqn}`);

  await expect.element(node).toBeVisible();

  await setSelected(node, select ?? !isSelected(node));
};

/**
 * Sets each `[fqn, selected]` in the classification tag picker `trigger`
 * opens, then applies them in one save.
 */
export const pickTags = async (
  trigger: Locator,
  picks: [fqn: string, select?: boolean][]
) => {
  await openPicker(
    trigger,
    page.getByTestId('classification-tag-picker-search')
  );
  for (const [fqn, select] of picks) {
    await setTagInPicker(fqn, select);
  }
  await userEvent.click(page.getByTestId('update-btn'));

  await expect.element(page.getByTestId('update-btn')).not.toBeInTheDocument();
};

/**
 * Toggles `fqn` in the classification tag picker `trigger` opens, and applies.
 * Pass `select` when the caller knows the outcome it wants; reading it from the
 * tree races the tree's hydration of the current selection.
 */
export const pickTag = (trigger: Locator, fqn: string, select?: boolean) =>
  pickTags(trigger, [[fqn, select]]);

/** Toggles one classification tag through the picker opened from `scope` and applies. */
export const toggleTag = (scope: Scope, fqn: string, select?: boolean) => {
  const container = scope.getByTestId('tags-container');

  return pickTag(
    container
      .getByTestId('add-tag')
      .or(container.getByTestId('edit-button'))
      .first(),
    fqn,
    select
  );
};

/**
 * Adds tag1, adds tag2, removes tag2, removes tag1 — the spec's add/update/remove —
 * asserting after each write what the server holds (`labels()`) and what `scope` shows.
 */
export const addUpdateRemoveTags = async (
  scope: () => Scope,
  labels: () => string[]
) => {
  const [tag1, tag2] = [
    PERSONAL_DATA_PERSONAL.fullyQualifiedName ?? '',
    PII_NONE.fullyQualifiedName ?? '',
  ];
  const steps: [string, string[]][] = [
    [tag1, [tag1]],
    [tag2, [tag1, tag2]],
    [tag2, [tag1]],
    [tag1, []],
  ];

  for (const [toggled, want] of steps) {
    await toggleTag(scope(), toggled, want.includes(toggled));

    await expect.poll(() => labels().sort()).toEqual([...want].sort());

    for (const fqn of [tag1, tag2]) {
      const chip = scope()
        .getByTestId('tags-container')
        .getByTestId(`tag-${fqn}`);
      await (want.includes(fqn)
        ? expect.element(chip).toBeVisible()
        : expect.element(chip).not.toBeInTheDocument());
    }
  }

  await expect
    .element(scope().getByTestId('tags-container').getByTestId('add-tag'))
    .toBeVisible();
};

/**
 * Toggles `term` in the glossary term picker `trigger` opens, and applies.
 * Like `pickTag`: wait for the picker's own search, and pass `select` when the
 * wanted outcome is known.
 */
export const pickGlossaryTerm = async (
  trigger: Locator,
  term: (typeof GLOSSARY_TERMS)[number],
  select?: boolean
) => {
  await openPicker(trigger, page.getByPlaceholder('Search Glossary Terms'));
  await userEvent.fill(
    page.getByPlaceholder('Search Glossary Terms'),
    term.displayName ?? ''
  );
  // Let this search land before picking: its results re-render the tree, and
  // the other terms leave it once it has (serveGlossary answers this search,
  // so it never reaches the `searches` log).
  for (const other of GLOSSARY_TERMS) {
    if (other.fullyQualifiedName !== term.fullyQualifiedName) {
      await expect
        .element(page.getByTestId(`tree-node-${other.fullyQualifiedName}`))
        .not.toBeInTheDocument();
    }
  }
  const node = page.getByTestId(`tree-node-${term.fullyQualifiedName}`);

  await expect.element(node).toBeVisible();

  await setSelected(node, select ?? !isSelected(node));
  await userEvent.click(page.getByTestId('update-btn'));

  await expect.element(page.getByTestId('update-btn')).not.toBeInTheDocument();
};

/** Toggles one glossary term through the picker opened from `scope` and applies. */
const toggleGlossaryTerm = (
  scope: Scope,
  term: (typeof GLOSSARY_TERMS)[number],
  select?: boolean
) => {
  const container = scope.getByTestId('glossary-container');

  return pickGlossaryTerm(
    container
      .getByTestId('add-tag')
      .or(container.getByTestId('edit-button'))
      .first(),
    term,
    select
  );
};

/** Adds term1, adds term2, removes both — the spec's add/update/remove. */
export const addUpdateRemoveGlossaryTerms = async (
  scope: () => Scope,
  labels: () => string[]
) => {
  const [term1, term2] = GLOSSARY_TERMS;
  const fqn = (t: typeof term1) => t.fullyQualifiedName ?? '';
  const steps: [typeof term1, string[]][] = [
    [term1, [fqn(term1)]],
    [term2, [fqn(term1), fqn(term2)]],
    [term1, [fqn(term2)]],
    [term2, []],
  ];

  for (const [toggled, want] of steps) {
    await toggleGlossaryTerm(scope(), toggled, want.includes(fqn(toggled)));

    await expect.poll(() => labels().sort()).toEqual([...want].sort());

    for (const t of GLOSSARY_TERMS) {
      const chip = scope()
        .getByTestId('glossary-container')
        .getByTestId(`tag-${fqn(t)}`);
      await (want.includes(fqn(t))
        ? expect.element(chip).toBeVisible()
        : expect.element(chip).not.toBeInTheDocument());
    }
  }

  await expect
    .element(scope().getByTestId('glossary-container').getByTestId('add-tag'))
    .toBeVisible();
};

export const tagFqns = (entity: { tags?: TagLabel[] }) =>
  (entity.tags ?? []).map((t) => t.tagFQN);

export const entityConfig = (label: EntityLabel) => {
  const config = ENTITIES.find((entity) => entity.label === label);

  if (!config) {
    throw new Error(`No entity config for ${label}`);
  }

  return config;
};

export interface EntityPage {
  server: EntityServer<EntityLike>;
  /** The first child's store, for types with children. */
  child: ChildServer | void;
  /** Unmounts and mounts the page again, as a browser reload would. */
  reload: () => Promise<void>;
}

/**
 * Serves what the owner, tag, tier, certification, glossary, domain and data
 * product pickers read, plus `corpus` (e.g. the page's own search results),
 * and records every search for the picker steps above to wait on. The entity
 * rules are the seeded ones unless `rules` says otherwise.
 */
export const servePickers = (
  corpus: SearchCorpus = {},
  rules: ServedEntityRule[] = SEEDED_ENTITY_RULES
) => {
  serveEntityRules(rules);
  serveTiers();
  searches = serveSearch({
    user: USERS,
    team: TEAMS,
    tag: CLASSIFICATION_TAGS,
    dataProduct: DATA_PRODUCTS,
    ...corpus,
  });
  serveCertifications(searches);
  serveGlossary();
  serveDomains();

  return searches;
};

/**
 * Serves `config`'s entity and everything its page calls, with permissions
 * answered for `persona`, then opens the page signed in as that persona.
 * `rules` replaces the seeded entity rules.
 */
export const mountEntityPage = async (
  config: PageConfig,
  persona: Persona,
  options?: RenderAppOptions,
  rules?: ServedEntityRule[]
): Promise<EntityPage> => {
  servePickers({}, rules);
  const server = serveEntity(config.endpoint, config.make(), {
    ...persona.user,
    type: 'user',
  });
  servePersona(persona, () => server.current());
  const child = config.serveExtras(server);
  const open = async () => {
    const screen = await renderApp(config.url, persona.user, options);

    // A worker's first mount also loads the page's lazy route chunks.
    await expect.element(header(), { timeout: scaled(60_000) }).toBeVisible();

    await config.afterMount?.();

    return screen;
  };
  let screen = await open();

  return {
    server,
    child,
    reload: async () => {
      await screen.unmount();
      screen = await open();
    },
  };
};

const fqns = (refs: EntityReference[] = []) =>
  refs.map((ref) => ref.fullyQualifiedName);

const shownTreeNodes = () =>
  page
    .getByCSS('[data-testid^="tree-node-"]')
    .elements()
    .map((node) => node.getAttribute('data-testid'));

/** Picks (or, if picked, un-picks) `domain` in the single-select domain picker. */
export const toggleDomain = async (domain: (typeof DOMAINS)[number]) => {
  const target = `tree-node-${domain.fullyQualifiedName}`;
  await userEvent.click(page.getByTestId('add-domain'));
  await userEvent.fill(
    page.getByTestId('domain-selectable-tree-search'),
    domain.name
  );
  // The search runs 300 ms after typing and then replaces the tree with its
  // hits. The target is in the unfiltered tree too, so a click before the hits
  // land can hit a node that is about to be replaced, and is lost. Wait until
  // the tree shows only the hit. Allow for a slow runner rather than
  // expect.poll's 1 s default: the hit lands after the debounce and the search.
  await expect.poll(shownTreeNodes, { timeout: 10_000 }).toEqual([target]);
  await userEvent.click(page.getByTestId(target));

  await expect
    .element(page.getByTestId('domain-selectable-tree-search'))
    .not.toBeInTheDocument();
};

const dataProductsPanel = () => page.getByTestId('KnowledgePanel.DataProducts');

/**
 * Toggles `products` in the data product picker (each confirmed in the menu)
 * and saves, waiting for the PATCH.
 */
export const toggleDataProducts = async (
  server: EntityServer<EntityLike>,
  products: typeof DATA_PRODUCTS
) => {
  const held = fqns(server.current().dataProducts);
  const patches = server.patches.length;
  const container = dataProductsPanel().getByTestId('data-products-container');
  await userEvent.click(
    container
      .getByTestId('add-data-product')
      .or(container.getByTestId('edit-button'))
      .first()
  );
  const picker = page.getByTestId('drop-down-menu');
  for (const product of products) {
    const from = searches.length;
    await userEvent.fill(
      picker.getByTestId('search-input'),
      product.displayName ?? ''
    );
    await searchLanded(from, 'dataProduct', product.displayName ?? '');

    const option = picker.getByTestId(product.fullyQualifiedName ?? '');

    await expect.element(option).toBeVisible();

    await setSelected(option, !held.includes(product.fullyQualifiedName));
  }
  await userEvent.click(picker.getByTestId('update-btn'));

  await expect.element(picker).not.toBeInTheDocument();
  await expect.poll(() => server.patches.length).toBe(patches + 1);
};

/**
 * The spec's domain flow: per domain, set it, add data products of that
 * domain, remove them, then clear the domain — asserting after each write what
 * the server holds and what the page shows. With the seeded "Data Product
 * Domain Validation" rule on, the data product search is narrowed to the
 * entity's domain.
 */
export const domainWithDataProducts = async (
  server: EntityServer<EntityLike>
) => {
  const dataProducts = () => fqns(server.current().dataProducts);
  const expectDataProducts = async (want: typeof DATA_PRODUCTS) => {
    await expect
      .poll(dataProducts)
      .toEqual(want.map((p) => p.fullyQualifiedName));

    for (const product of DATA_PRODUCTS) {
      const chip = dataProductsPanel().getByTestId(
        `data-product-${product.fullyQualifiedName}`
      );
      await (want.includes(product)
        ? expect.element(chip).toBeVisible()
        : expect.element(chip).not.toBeInTheDocument());
    }
  };
  const plan: [(typeof DOMAINS)[number], (typeof DATA_PRODUCTS)[]][] = [
    [DOMAINS[0], [[DATA_PRODUCTS[0]], [DATA_PRODUCTS[1]]]],
    [DOMAINS[1], [[DATA_PRODUCTS[2]]]],
  ];

  for (const [domain, additions] of plan) {
    await toggleDomain(domain);

    await expect
      .poll(() => fqns(server.current().domains))
      .toEqual([domain.fullyQualifiedName]);
    await expect
      .element(page.getByTestId(`domain-tag-${domain.fullyQualifiedName}`))
      .toHaveTextContent(domain.displayName ?? '');

    searches.splice(0);
    const added: typeof DATA_PRODUCTS = [];
    for (const products of additions) {
      await toggleDataProducts(server, products);
      added.push(...products);
      await expectDataProducts(added);
    }
    const narrowed = searches.filter((q) => q.get('index') === 'dataProduct');

    expect(narrowed.length).toBeGreaterThan(0);

    for (const query of narrowed) {
      expect(query.get('query_filter')).toContain(domain.fullyQualifiedName);
    }

    for (const product of [...added]) {
      await toggleDataProducts(server, [product]);
      added.splice(added.indexOf(product), 1);
      await expectDataProducts(added);
    }

    await toggleDomain(domain);

    await expect.poll(() => fqns(server.current().domains)).toEqual([]);
    await expect
      .element(page.getByTestId('add-domain'))
      .toHaveTextContent('Add');
  }
};

const DAY = 86_400_000;

/** Picks `date` in the core DatePicker opened by `trigger`, paging months to it. */
export const pickDate = async (trigger: Locator, date: Date) => {
  await userEvent.click(trigger);
  const calendar = page
    .getByRole('dialog')
    .filter({ has: page.getByRole('grid') });
  const heading = calendar.getByRole('heading');
  const target = date.getFullYear() * 12 + date.getMonth();
  const monthOf = (text: string) => {
    const shown = new Date(`1 ${text}`);

    return shown.getFullYear() * 12 + shown.getMonth();
  };

  await expect.element(heading).toBeVisible();

  while (monthOf(heading.element().textContent ?? '') !== target) {
    const shown = heading.element().textContent ?? '';
    const slot = monthOf(shown) < target ? 'next' : 'previous';
    await userEvent.click(calendar.getByCSS(`button[slot="${slot}"]`));

    await expect.element(heading).not.toHaveTextContent(shown);
  }
  await userEvent.click(
    calendar.getByRole('gridcell').getByRole('button', {
      name: new RegExp(`(^|\\D)${date.getDate()}(\\D|$)`),
      disabled: false,
    })
  );
  // The announcement form's range picker confirms; a property's date does not.
  const apply = calendar.getByRole('button', { name: 'Apply' });
  if (apply.query()) {
    await userEvent.click(apply);
  }

  await expect.element(calendar).not.toBeInTheDocument();
};

const openAnnouncements = async () => {
  await userEvent.click(page.getByTestId('manage-button'));
  await userEvent.click(page.getByTestId('announcement-button'));

  await expect.element(page.getByTestId('announcement-drawer')).toBeVisible();
};

const closeAnnouncements = async () => {
  await userEvent.click(
    page
      .getByTestId('announcement-drawer')
      .getByRole('button', { name: 'Close' })
  );

  await expect
    .element(page.getByTestId('announcement-drawer'))
    .not.toBeInTheDocument();
};

const NO_ANNOUNCEMENTS =
  'No Announcements, Click on add announcement to add one.';

/** Adds an announcement running from `fromDay` to `toDay` days out. */
const addAnnouncement = async (
  title: string,
  description: string,
  [fromDay, toDay]: [number, number]
) => {
  await openAnnouncements();

  // Both flows start from none; once listed, the drawer has settled.
  await expect
    .element(page.getByTestId('announcement-error'))
    .toHaveTextContent(NO_ANNOUNCEMENTS);

  const dialog = page.getByTestId('add-announcement-dialog');

  // The drawer may still be sliding in; a click mid-animation can miss.
  await expect
    .poll(
      async () => {
        if (!dialog.query()) {
          await userEvent.click(page.getByTestId('add-announcement'));
        }

        return dialog.query() !== null;
      },
      { timeout: 10_000 }
    )
    .toBe(true);

  await userEvent.fill(dialog.getByCSS('#title'), title);
  await pickDate(
    dialog.getByTestId('startTime').getByRole('button'),
    new Date(Date.now() + fromDay * DAY)
  );
  await pickDate(
    dialog.getByTestId('endTime').getByRole('button'),
    new Date(Date.now() + toDay * DAY)
  );
  await userEvent.fill(dialog.getByCSS('#description'), description);
  await userEvent.click(dialog.getByCSS('#announcement-submit'));

  await expect.element(dialog).not.toBeInTheDocument();
};

/** The created announcement is about the open entity and runs over the picked days. */
const expectCreated = (
  announcements: AnnouncementServer,
  fqn: string,
  title: string,
  [fromDay, toDay]: [number, number]
) => {
  const [created] = announcements.created;
  const day = (millis: number) => new Date(millis).toDateString();

  expect(announcements.created).toHaveLength(1);
  expect(created.displayName).toBe(title);
  expect(created.entityLink).toContain(`::${fqn}>`);
  expect([day(created.startTime), day(created.endTime)]).toEqual([
    day(Date.now() + fromDay * DAY),
    day(Date.now() + toDay * DAY),
  ]);
};

/**
 * Picks `action` from the card's menu until `opened` shows. A late list
 * refetch re-renders the card and can close the menu under the click (the
 * Playwright helper retries for the same reason).
 */
const pickCardAction = async (card: Locator, action: string, opened: Locator) =>
  expect
    .poll(
      async () => {
        if (!opened.query()) {
          const item = page.getByTestId(action);
          await userEvent
            .click(
              item.query() ? item : card.getByTestId('announcement-actions'),
              {
                timeout: 2_000,
              }
            )
            .catch(() => undefined);
        }

        return opened.query() !== null;
      },
      { timeout: 20_000, interval: 200 }
    )
    .toBe(true);

/**
 * The spec's active announcement: create one running from today, see it on
 * the entity header after a reload, edit it in the drawer, then delete it.
 */
export const announcementLifecycle = async (
  entity: EntityPage,
  announcements: AnnouncementServer
) => {
  const fqn = String(
    (entity.server.current() as { fullyQualifiedName?: string })
      .fullyQualifiedName
  );
  const card = () =>
    page.getByTestId('announcement-drawer').getByTestId('announcement-card');

  await addAnnouncement(
    'Playwright Test Announcement',
    'Playwright Test Announcement Description',
    [0, 5]
  );
  expectCreated(announcements, fqn, 'Playwright Test Announcement', [0, 5]);
  const [{ id }] = announcements.current();
  await closeAnnouncements();
  await entity.reload();

  const banner = page.getByTestId('entity-header-announcements');

  await expect
    .element(banner)
    .toHaveTextContent(/Playwright Test Announcement/);
  await expect
    .element(banner)
    .toHaveTextContent(/Playwright Test Announcement Description/);

  await openAnnouncements();
  const edit = page.getByTestId('edit-announcement-dialog');
  await pickCardAction(card(), 'announcement-edit-action', edit);
  await userEvent.fill(
    edit.getByCSS('#title'),
    'Edited Playwright Test Announcement'
  );
  await userEvent.fill(
    edit.getByCSS('#description'),
    'Updated Playwright Test Announcement Description'
  );
  await userEvent.click(edit.getByTestId('announcement-submit'));

  await expect.element(edit).not.toBeInTheDocument();
  await expect
    .element(card())
    .toHaveTextContent(/Edited Playwright Test Announcement/);
  await expect
    .element(card())
    .toHaveTextContent(/Updated Playwright Test Announcement Description/);
  expect(announcements.patches).toHaveLength(1);

  const confirm = page.getByTestId('announcement-delete-confirm');
  await pickCardAction(card(), 'announcement-delete-action', confirm);

  await expect
    .element(confirm)
    .toHaveTextContent(
      'Are you sure you want to permanently delete this message?'
    );

  await userEvent.click(confirm.getByTestId('save-button'));

  await expect
    .element(page.getByTestId('announcement-error'))
    .toHaveTextContent(NO_ANNOUNCEMENTS);
  expect(announcements.deletes).toEqual([`${id}?hardDelete=true`]);

  await closeAnnouncements();
};

/** A scheduled (not yet active) announcement is listed under the Scheduled tab only. */
export const scheduledAnnouncement = async (
  entity: EntityPage,
  announcements: AnnouncementServer
) => {
  const fqn = String(
    (entity.server.current() as { fullyQualifiedName?: string })
      .fullyQualifiedName
  );
  const title = 'Inactive Playwright announcement';

  await addAnnouncement(
    title,
    'Inactive Playwright announcement description',
    [6, 11]
  );
  expectCreated(announcements, fqn, title, [6, 11]);

  const drawer = page.getByTestId('announcement-drawer');
  await userEvent.click(drawer.getByTestId('announcement-status-Scheduled'));

  await expect
    .element(drawer.getByTestId('announcement-card').filter({ hasText: title }))
    .toBeVisible();

  await userEvent.click(drawer.getByTestId('announcement-status-Active'));

  await expect
    .element(page.getByTestId('announcement-error'))
    .toBeInTheDocument();

  await closeAnnouncements();

  await expect
    .element(page.getByTestId('entity-header-announcements'))
    .not.toBeInTheDocument();
};

/** Sets the Gold certification, replaces it with Silver, then clears it. */
export const setReplaceClearCertification = async (
  server: EntityServer<EntityLike>
) => {
  const certified = () => server.current().certification?.tagLabel.tagFQN;
  const picker = () => page.getByTestId('drop-down-menu');

  for (const certification of [CERTIFICATIONS[2], CERTIFICATIONS[1]]) {
    await userEvent.click(page.getByTestId('edit-certification'));
    await userEvent.fill(
      picker().getByTestId('search-input'),
      certification.name
    );

    // Wait for the debounced search so it cannot land in the next test.
    await expect
      .poll(() =>
        searches.some((q) => q.get('q')?.includes(certification.name))
      )
      .toBe(true);

    await userEvent.click(
      picker().getByTestId(certification.fullyQualifiedName ?? '')
    );

    await expect.poll(certified).toBe(certification.fullyQualifiedName);
    await expect
      .element(page.getByTestId('certification-label'))
      .toHaveTextContent(certification.displayName ?? '');
  }

  await userEvent.click(page.getByTestId('edit-certification'));
  await userEvent.click(picker().getByTestId('clear-filter-btn'));

  await expect.poll(certified).toBeUndefined();
  await expect
    .element(page.getByTestId('edit-certification'))
    .toHaveTextContent('Add');
  await expect
    .element(page.getByTestId('certification-value'))
    .not.toBeInTheDocument();
  expect(server.patches).toHaveLength(3);
};

/** Sets `tiers[0]`, replaces it with `tiers[1]`, then clears the tier. */
export const setReplaceClearTier = async (
  server: EntityServer<EntityLike>,
  tiers: [string, string]
) => {
  for (const tier of tiers) {
    await userEvent.click(page.getByTestId('edit-tier'));
    await userEvent.click(
      page.getByTestId('drop-down-menu').getByTestId(`Tier.${tier}`)
    );

    await expect
      .poll(() => tagFqns(server.current()))
      .toEqual([`Tier.${tier}`]);
    await expect.element(page.getByTestId('Tier')).toHaveTextContent(tier);
  }

  await userEvent.click(page.getByTestId('edit-tier'));
  await userEvent.click(
    page.getByTestId('drop-down-menu').getByTestId('clear-filter-btn')
  );

  await expect.poll(() => tagFqns(server.current())).toEqual([]);
  await expect.element(page.getByTestId('edit-tier')).toHaveTextContent('Add');
  await expect.element(page.getByTestId('Tier')).not.toBeInTheDocument();
  expect(server.patches).toHaveLength(3);
};

export const updateDescription = async (server: EntityServer<EntityLike>) => {
  await saveDescription(page.getByTestId('edit-description'), DESCRIPTION);

  await expect
    .poll(() => server.current().description)
    .toBe(`<p>${DESCRIPTION}</p>`);
  await expect
    .element(
      page.getByTestId('asset-description-container').getByRole('paragraph')
    )
    .toHaveTextContent(DESCRIPTION);
  expect(server.patches).toEqual([
    [{ op: 'add', path: '/description', value: `<p>${DESCRIPTION}</p>` }],
  ]);
};

export const upVoteThenDownVote = async (server: EntityServer<EntityLike>) => {
  await userEvent.click(page.getByTestId('up-vote-btn'));

  await expect
    .element(page.getByTestId('up-vote-count'))
    .toHaveTextContent('1');

  await userEvent.click(page.getByTestId('down-vote-btn'));

  await expect
    .element(page.getByTestId('down-vote-count'))
    .toHaveTextContent('1');
  await expect
    .element(page.getByTestId('up-vote-count'))
    .toHaveTextContent('0');

  expect(server.votes).toEqual([
    { updatedVoteType: 'votedUp' },
    { updatedVoteType: 'votedDown' },
  ]);
};

export const followThenUnfollow = async (
  server: EntityServer<EntityLike>,
  userId: string
) => {
  const follow = page.getByTestId('entity-follow-button');

  await userEvent.click(follow);

  await expect.poll(() => server.followed).toEqual([userId]);
  await expect.element(follow).toHaveTextContent('Unfollow');

  await userEvent.click(follow);

  await expect.poll(() => server.unfollowed).toEqual([userId]);
  await expect.element(follow).toHaveTextContent(/^Follow/);
};

/** Where a page goes after a hard delete, and what that page loads. */
export interface DeleteTarget {
  path: string;
  serve: () => void;
}

const manageMenu = () => page.getByTestId('manage-dropdown-list-container');

const openDeleteModal = async () => {
  await userEvent.click(page.getByTestId('manage-button'));
  await userEvent.click(manageMenu().getByTestId('delete-button'));

  await expect.element(page.getByTestId('delete-modal')).toBeVisible();
};

/**
 * Soft deletes the entity and, after a reload, finds it marked deleted with
 * only restore and delete left in the manage menu (plus `whileDeleted`'s own
 * checks); restores it; then hard deletes it and lands on `target`. Asserted
 * up to the DELETE the page sends: that the server removes the entity (and
 * cascades) is the server's job.
 */
export const softDeleteRestoreHardDelete = async (
  entity: EntityPage,
  target: DeleteTarget,
  whileDeleted: () => Promise<void> = async () => undefined
) => {
  const { server } = entity;

  await openDeleteModal();
  await userEvent.click(page.getByTestId('confirm-button'));

  await expect
    .poll(() => server.deletes)
    .toEqual(['?hardDelete=false&recursive=true']);

  await entity.reload();

  await expect
    .element(page.getByTestId('deleted-badge'))
    .toHaveTextContent('Deleted');

  await whileDeleted();
  await userEvent.click(page.getByTestId('manage-button'));

  await expect
    .element(manageMenu().getByTestId('announcement-button'))
    .not.toBeInTheDocument();
  await expect
    .element(manageMenu().getByTestId('rename-button'))
    .not.toBeInTheDocument();
  await expect.element(manageMenu().getByTestId('delete-button')).toBeVisible();

  await userEvent.click(manageMenu().getByTestId('restore-button'));
  await userEvent.click(page.getByRole('button', { name: 'Restore' }));

  await expect.poll(() => server.current().deleted).toBe(false);
  await expect
    .element(page.getByTestId('deleted-badge'))
    .not.toBeInTheDocument();

  target.serve();
  await openDeleteModal();
  await userEvent.click(page.getByTestId('hard-delete'));
  await userEvent.click(page.getByTestId('confirm-button'));

  await expect
    .poll(() => server.deletes)
    .toEqual([
      '?hardDelete=false&recursive=true',
      '?hardDelete=true&recursive=true',
    ]);
  await expect
    .element(page.getByTestId('__location'))
    .toHaveTextContent(target.path);
};

/** The first child's row on the children tab, keyed as the spec keys it. */
export const childRow = (config: EntityConfig) => {
  const { rowId = '', rowSelector = 'data-row-key' } = config.children ?? {};

  return () => page.getByCSS(`[${rowSelector}="${rowId}"]`);
};

export const openChildrenTab = async (config: EntityConfig) => {
  await userEvent.click(page.getByTestId(config.children?.tabId ?? ''));

  await expect.element(childRow(config)()).toBeVisible();
};

/** Adds, updates, then clears the child's description from its row. */
export const addUpdateRemoveChildDescription = async (
  row: () => Scope,
  child: ChildServer
) => {
  for (const text of [DESCRIPTION, `${DESCRIPTION} updated`, '']) {
    await saveDescription(
      row().getByTestId('description').first().getByTestId('edit-button'),
      text
    );

    await expect.element(page.getByTestId('editor')).not.toBeInTheDocument();

    await expect
      // A cleared description is "" after a PATCH, absent after a column PUT.
      .poll(() => child.current().description ?? '')
      .toBe(text ? `<p>${text}</p>` : '');

    await (text
      ? expect
          .element(row().getByTestId('viewer-container').getByRole('paragraph'))
          .toHaveTextContent(text)
      : expect
          .element(row().getByTestId('description'))
          .toHaveTextContent('No Description'));
  }

  expect(child.writes()).toHaveLength(3);
};
