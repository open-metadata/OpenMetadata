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
 * The entity types whose schema nests columns (struct/record fields), each
 * served with the same three-level tree, ported from
 * playwright/e2e/Flow/NestedChildrenUpdates.spec.ts and
 * Features/NestedColumnsExpandCollapse.spec.ts:
 *
 *   NAME                 (top level)
 *   user_id
 *   details              (level 0)
 *     NAME               (level 1)
 *       first_name
 *       NAME             (level 2)
 *
 * The repeated NAME is the spec's duplicate-name case: expanding and
 * collapsing must never duplicate a row. A nested row is edited either with a
 * PATCH on the entity or with `PUT /columns/name/{fqn}` on the nested FQN,
 * as the server takes it (ColumnRepository finds the column at any depth).
 */
import { Operation } from 'fast-json-patch';
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { UpdateColumn } from '../../../generated/api/data/updateColumn';
import {
  entityConfig,
  EntityLabel,
  EntityLike,
  EntityPage,
  mountEntityPage,
  PageConfig,
  pickTag,
  saveDescription,
} from '../entity-matrix/entityMatrix';
import { EntityServer } from '../fixtures/entityPage';
import { ADMIN } from '../fixtures/personas';
import { pageOf } from '../fixtures/table';
import { PII_NONE } from '../fixtures/tags';
import { worker } from '../msw';
import { scaled, suiteTimeout } from '../timeouts';

export const NAME = 'pw_dup_name';

export const row = (key: string) => page.getByCSS(`[data-row-key="${key}"]`);

/** Opens `parent` with its expand icon and waits for `child`'s row. */
export const expand = async (parent: string, child: string) => {
  await userEvent.click(row(parent).getByTestId('expand-icon'));

  await expect.element(row(child)).toBeVisible();
};

/** Opens the tree down to `depth` (1: level 1 shown, 2: level 2 shown). */
/** What expanding needs to know: each level's row, and what is open already. */
type Tree = Pick<NestedPage, 'levels'> & { type: { opens?: 1 | 2 } };

export const openTo = async (nested: Tree, depth: 1 | 2) => {
  const { level0, level1, level2 } = nested.levels;
  const steps: [string, string][] = [
    [level0.key, level1.key],
    [level1.key, level2.key],
  ];
  for (const [parent, child] of steps.slice(nested.type.opens ?? 0, depth)) {
    await expand(parent, child);
  }
};

export interface NestedNode {
  name: string;
  dataType: string;
  fullyQualifiedName: string;
  description?: string;
  displayName?: string;
  tags: { tagFQN: string }[];
  children?: NestedNode[];
}

/** The entity-matrix pages (url, endpoint, extras) whose schema nests. */
export type NestedLabel = Extract<
  EntityLabel,
  | 'ApiEndpoint'
  | 'Container'
  | 'DashboardDataModel'
  | 'File'
  | 'SearchIndex'
  | 'Table'
  | 'Topic'
  | 'Worksheet'
>;

/** Where an entity type holds its nested children, as a JSON pointer. */
interface Held {
  pointer: string;
  read: (entity: EntityLike) => NestedNode[];
}

const at = (pointer: string): Held => ({
  pointer,
  read: (entity) =>
    pointer
      .split('/')
      .slice(1)
      .reduce<unknown>(
        (node, key) => (node as Record<string, unknown> | undefined)?.[key],
        entity
      ) as NestedNode[],
});

interface NestedType {
  label: NestedLabel;
  held: Held;
  struct: string;
  leaf: string;
  /** Endpoint the page lists the children from, if not from the entity. */
  columnsParent?: string;
  /** Test id of the tab holding the schema, when it is not the first tab. */
  tab?: string;
  /** Row names carry an editable display name (spec's supportDisplayNameUpdate). */
  displayName?: boolean;
  /** How deep the page opens the tree by itself once mounted (absent: closed). */
  opens?: 1 | 2;
}

export const NESTED_TYPES: Record<NestedLabel, NestedType> = {
  ApiEndpoint: {
    label: 'ApiEndpoint',
    held: at('/requestSchema/schemaFields'),
    struct: 'RECORD',
    leaf: 'STRING',
  },
  Container: {
    label: 'Container',
    held: at('/dataModel/columns'),
    struct: 'STRUCT',
    leaf: 'VARCHAR',
    tab: 'schema',
  },
  DashboardDataModel: {
    label: 'DashboardDataModel',
    held: at('/columns'),
    struct: 'STRUCT',
    leaf: 'VARCHAR',
    columnsParent: 'dashboard/datamodels',
    displayName: true,
  },
  File: {
    label: 'File',
    held: at('/columns'),
    struct: 'STRUCT',
    leaf: 'VARCHAR',
    tab: 'schema',
  },
  SearchIndex: {
    label: 'SearchIndex',
    held: at('/fields'),
    struct: 'NESTED',
    leaf: 'TEXT',
  },
  Table: {
    label: 'Table',
    held: at('/columns'),
    struct: 'STRUCT',
    leaf: 'VARCHAR',
    columnsParent: 'tables',
    displayName: true,
    opens: 1,
  },
  Topic: {
    label: 'Topic',
    held: at('/messageSchema/schemaFields'),
    struct: 'RECORD',
    leaf: 'STRING',
    columnsParent: 'topics',
    opens: 2,
  },
  Worksheet: {
    label: 'Worksheet',
    held: at('/columns'),
    struct: 'STRUCT',
    leaf: 'VARCHAR',
  },
};

const node = (
  parent: string,
  name: string,
  dataType: string,
  children?: NestedNode[]
): NestedNode => ({
  name,
  dataType,
  fullyQualifiedName: `${parent}.${name}`,
  tags: [],
  ...(children ? { children } : {}),
});

/** The three-level tree under `fqn`, with the duplicate name at each level. */
const tree = (fqn: string, struct: string, leaf: string): NestedNode[] => {
  const details = `${fqn}.details`;
  const level1 = `${details}.${NAME}`;

  return [
    node(fqn, NAME, leaf),
    node(fqn, 'user_id', leaf),
    node(fqn, 'details', struct, [
      node(details, NAME, struct, [
        node(level1, 'first_name', leaf),
        node(level1, NAME, leaf),
      ]),
    ]),
  ];
};

/** JSON-pointer insert of `value` at `pointer` (creating parents). */
const withAt = (entity: EntityLike, pointer: string, value: unknown) => {
  const keys = pointer.split('/').slice(1);
  const copy = structuredClone(entity) as unknown as Record<string, unknown>;
  let cursor = copy;
  keys.slice(0, -1).forEach((key) => {
    cursor[key] = { ...(cursor[key] as object) };
    cursor = cursor[key] as Record<string, unknown>;
  });
  cursor[keys[keys.length - 1]] = value;

  return copy as unknown as EntityLike;
};

/** Each nested level's row key (FQN) and JSON pointer in the entity. */
export const levels = (type: NestedType, fqn: string) => {
  const level0 = `${fqn}.details`;
  const level1 = `${level0}.${NAME}`;
  const p0 = `${type.held.pointer}/2`;

  return {
    level0: { key: level0, pointer: p0 },
    level1: { key: level1, pointer: `${p0}/children/0` },
    level2: {
      key: `${level1}.${NAME}`,
      pointer: `${p0}/children/0/children/1`,
    },
  };
};

const flatten = (nodes: NestedNode[]): NestedNode[] =>
  nodes.flatMap((n) => [n, ...flatten(n.children ?? [])]);

const blankToUndefined = (value?: string) =>
  value === undefined || value.trim() ? value : undefined;

/** ColumnRepository.updateColumn on a column at any depth. */
const updateNested = (
  nodes: NestedNode[],
  fqn: string,
  body: UpdateColumn
): NestedNode[] =>
  nodes.map((n) => {
    if (n.fullyQualifiedName !== fqn) {
      return n.children
        ? { ...n, children: updateNested(n.children, fqn, body) }
        : n;
    }
    const updated = { ...n };
    if (body.displayName !== undefined) {
      updated.displayName = blankToUndefined(body.displayName);
    }
    if (body.description !== undefined) {
      updated.description = blankToUndefined(body.description);
    }
    if (body.tags !== undefined) {
      updated.tags = body.tags;
    }

    return updated;
  });

export interface NestedPage extends EntityPage {
  type: NestedType;
  levels: ReturnType<typeof levels>;
  /** The nested node as the server holds it now. */
  nodeAt: (key: string) => NestedNode | undefined;
  /** Each `PUT /columns/name/{fqn}` the page sent. */
  puts: { fqn: string; body: UpdateColumn }[];
  patches: Operation[][];
}

/**
 * Mounts `label`'s details page as the admin, its schema holding the nested
 * tree, with the children served and written the way the server does.
 */
export const nestedEntity = (label: NestedLabel) => {
  const type = NESTED_TYPES[label];
  const entity = entityConfig(label).make() as EntityLike & {
    fullyQualifiedName: string;
  };

  return withAt(
    entity,
    type.held.pointer,
    tree(entity.fullyQualifiedName, type.struct, type.leaf)
  ) as EntityLike & { fullyQualifiedName: string };
};

export interface MountOptions {
  /** Appended to the page URL, e.g. a tab or version route. */
  path?: string;
  /** How deep that view opens the tree by itself, if not as the schema tab. */
  opens?: 0 | 1 | 2;
  /** Serves the view's own extra reads. */
  serve?: (server: EntityServer<EntityLike>) => void;
}

export const mountNested = async (
  label: NestedLabel,
  { path = '', opens, serve }: MountOptions = {}
): Promise<NestedPage> => {
  const type = { ...NESTED_TYPES[label], ...(path ? { tab: undefined } : {}) };
  if (opens !== undefined) {
    type.opens = opens || undefined;
  }
  const base = entityConfig(label);
  const fqn = nestedEntity(label).fullyQualifiedName;
  const puts: NestedPage['puts'] = [];

  const config: PageConfig = {
    url: `${base.url}${path}`,
    endpoint: base.endpoint,
    make: () => nestedEntity(label),
    serveExtras: (server) => {
      base.serveExtras(server);
      serve?.(server);
      const read = () => type.held.read(server.current());
      const write = (nodes: NestedNode[]) =>
        server.replace(withAt(server.current(), type.held.pointer, nodes));
      const listed = ({ request }: { request: Request }) => {
        const params = new URL(request.url).searchParams;

        return HttpResponse.json(
          pageOf(read(), {
            offset: Number(params.get('offset') ?? 0),
            limit: Number(params.get('limit') ?? 50),
          })
        );
      };

      worker.use(
        ...(type.columnsParent
          ? [
              http.get(
                `/api/v1/${type.columnsParent}/name/:fqn/columns`,
                listed
              ),
              http.get(
                `/api/v1/${type.columnsParent}/name/:fqn/columns/search`,
                listed
              ),
            ]
          : []),
        http.get('/api/v1/columns/name/:fqn', ({ params }) => {
          const column = flatten(read()).find(
            (c) => c.fullyQualifiedName === params.fqn
          );

          return column
            ? HttpResponse.json(column)
            : HttpResponse.json({ code: 404 }, { status: 404 });
        }),
        http.put('/api/v1/columns/name/:fqn', async ({ request, params }) => {
          const target = String(params.fqn);
          const body = (await request.json()) as UpdateColumn;
          puts.push({ fqn: target, body });
          write(updateNested(read(), target, body));

          return HttpResponse.json(
            flatten(read()).find((c) => c.fullyQualifiedName === target)
          );
        })
      );
    },
    afterMount: async () => {
      if (type.tab) {
        await userEvent.click(page.getByTestId(type.tab));
      }

      // Wait out the page's own expansion (Table opens the first level,
      // a small Topic schema every level), so a later expand click can only
      // open a row, never close one the page just opened.
      const { level0, level1, level2 } = levels(type, fqn);
      const shown = [level0, level1, level2][type.opens ?? 0].key;

      // A tab's first open in a worker loads its lazy chunk (the profiler's
      // is large), so give it a cold load's room.
      await expect
        .element(row(shown), { timeout: scaled(60_000) })
        .toBeVisible();
    },
  };

  const mounted = await mountEntityPage(config, ADMIN);

  return {
    ...mounted,
    type,
    levels: levels(type, fqn),
    nodeAt: (key) =>
      flatten(type.held.read(mounted.server.current())).find(
        (c) => c.fullyQualifiedName === key
      ),
    puts,
    patches: mounted.server.patches,
  };
};

type Level = 'level1' | 'level2';

/**
 * The write the page sent for one edit of `level`: a PATCH on the entity
 * touching only that node, or a `PUT /columns/name/{fqn}` on its FQN.
 */
const expectSent = (
  nested: NestedPage,
  level: Level,
  field: keyof UpdateColumn,
  value: unknown,
  alsoSent: UpdateColumn = {}
) => {
  const { key, pointer } = nested.levels[level];
  const [put] = nested.puts.slice(-1);
  const [patch] = nested.patches.slice(-1);

  if (nested.type.columnsParent && nested.type.label !== 'Topic') {
    expect(nested.patches).toEqual([]);
    expect(put).toEqual({ fqn: key, body: { [field]: value, ...alsoSent } });

    return;
  }
  expect(nested.puts).toEqual([]);
  expect(patch.length).toBeGreaterThan(0);
  for (const op of patch) {
    expect(op.path.startsWith(`${pointer}/${field}`)).toBe(true);
  }
};

const writes = (nested: NestedPage) =>
  nested.puts.length + nested.patches.length;

export const updateNestedDescription = async (
  nested: NestedPage,
  level: Level,
  text: string
) => {
  const { key } = nested.levels[level];

  await saveDescription(
    row(key).getByTestId('description').first().getByTestId('edit-button'),
    text
  );

  await expect.element(page.getByTestId('editor')).not.toBeInTheDocument();
  await expect
    .poll(() => nested.nodeAt(key)?.description)
    .toBe(`<p>${text}</p>`);
  await expect
    .element(row(key).getByTestId('description'))
    .toHaveTextContent(text);

  expect(writes(nested)).toBe(1);
  expectSent(nested, level, 'description', `<p>${text}</p>`);
};

export const addRemoveNestedTag = async (nested: NestedPage, level: Level) => {
  const { key } = nested.levels[level];
  const fqn = PII_NONE.fullyQualifiedName ?? '';
  const container = () => row(key).getByTestId('tags-container');
  const chip = () => container().getByTestId(`tag-${fqn}`);

  await pickTag(container().getByTestId('add-tag'), fqn, true);

  await expect
    .poll(() => nested.nodeAt(key)?.tags.map((t) => t.tagFQN))
    .toEqual([fqn]);
  await expect.element(chip()).toBeVisible();
  expect(writes(nested)).toBe(1);
  expectSent(nested, level, 'tags', nested.nodeAt(key)?.tags);

  await pickTag(container().getByTestId('edit-button').first(), fqn, false);

  await expect.poll(() => nested.nodeAt(key)?.tags).toEqual([]);
  await expect.element(chip()).not.toBeInTheDocument();
  expect(writes(nested)).toBe(2);
  expectSent(nested, level, 'tags', []);
};

export const updateNestedDisplayName = async (
  nested: NestedPage,
  level: Level,
  displayName: string
) => {
  const { key } = nested.levels[level];

  // A pointer click can land on the name cell while the rows still reflow
  // (the spec dispatches the click for the same reason), which opens the
  // column panel instead; the button's own click handler runs wherever it is.
  (
    row(key).getByTestId('edit-displayName-button').element() as HTMLElement
  ).click();

  await expect.element(page.getByCSS('#name')).toBeDisabled();
  await expect.element(page.getByCSS('#displayName')).toHaveValue('');

  await userEvent.fill(page.getByCSS('#displayName'), displayName);
  await userEvent.click(page.getByTestId('save-button'));

  await expect
    .element(row(key).getByTestId('column-display-name'))
    .toHaveTextContent(displayName);
  expect(nested.nodeAt(key)?.displayName).toBe(displayName);
  expect(writes(nested)).toBe(1);
  // The table's rename dialog also edits the column constraint; a column
  // with none is saved with the constraint removed.
  expectSent(
    nested,
    level,
    'displayName',
    displayName,
    nested.type.label === 'Table' ? { removeConstraint: true } : {}
  );
};

/** The rows named NAME: the top-level one plus one per open nested level. */
const shownNames = () =>
  page.getByCSS(`[data-row-key$=".${NAME}"]`).elements().length;

/**
 * Expands and collapses the nested rows: each row shows once, and the
 * duplicate name shows once per open level.
 */
export const expandCollapseWithoutDuplicates = async (nested: Tree) => {
  const { level0, level1, level2 } = nested.levels;
  const once = async (key: string) => {
    await expect.element(row(key)).toBeVisible();
    expect(row(key).elements()).toHaveLength(1);
  };
  const toggle = (key: string) =>
    userEvent.click(row(key).getByTestId('expand-icon'));

  await openTo(nested, 2);
  await once(level1.key);
  await once(level2.key);
  await expect.poll(shownNames).toBe(3);

  await toggle(level1.key);

  await expect.element(row(level2.key)).not.toBeInTheDocument();
  await expect.poll(shownNames).toBe(2);

  await expand(level1.key, level2.key);
  await once(level1.key);
  await once(level2.key);
  await expect.poll(shownNames).toBe(3);

  await toggle(level0.key);

  await expect.element(row(level1.key)).not.toBeInTheDocument();
  await expect.poll(shownNames).toBe(1);

  await expand(level0.key, level1.key);
  await once(level1.key);
};

/**
 * NestedChildrenUpdates.spec.ts for one entity type: description, tags and
 * (where rows have one) display name of a level-1 and a level-2 nested child,
 * shown without a reload.
 */
export const describeNestedChildrenUpdates = (label: NestedLabel) =>
  describe(`${label} nested children`, suiteTimeout(150_000), () => {
    for (const level of ['level1', 'level2'] as const) {
      describe(level, () => {
        test('description updates in place', async () => {
          const nested = await mountNested(label);
          await openTo(nested, level === 'level1' ? 1 : 2);

          await updateNestedDescription(
            nested,
            level,
            `Updated ${level} description`
          );
        });

        test('tags add and remove in place', async () => {
          const nested = await mountNested(label);
          await openTo(nested, 2);

          await addRemoveNestedTag(nested, level);
        });

        if (NESTED_TYPES[label].displayName) {
          test('display name updates in place', async () => {
            const nested = await mountNested(label);
            await openTo(nested, 2);

            await updateNestedDisplayName(nested, level, `Full ${level} name`);
          });
        }
      });
    }

    test('expanding and collapsing nested rows never duplicates one', async () => {
      await expandCollapseWithoutDuplicates(await mountNested(label));
    });
  });
