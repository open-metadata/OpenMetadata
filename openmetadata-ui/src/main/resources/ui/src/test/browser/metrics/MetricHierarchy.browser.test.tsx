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
 * The metric hierarchy on the list page (tree, groups, card view, search,
 * status filter, columns, bulk controls, bulk delete) and on the metric page
 * (create root and child, tree navigation, definition edit, read-only
 * definition, child-delete warning). Replaces the UI tests of
 * playwright/e2e/Features/MetricHierarchy.spec.ts; its API checks moved to
 * MetricResourceIT.
 */
import { applyPatch, deepClone, Operation } from 'fast-json-patch';
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { CreateMetric } from '../../../generated/api/data/createMetric';
import {
  Kind,
  MetricGroup,
  MetricHierarchyItem,
} from '../../../generated/api/data/metricHierarchyItem';
import {
  EntityStatus,
  Language,
  Metric,
  MetricGranularity,
  MetricType,
  UnitOfMeasurement,
} from '../../../generated/entity/data/metric';
import { Operation as PolicyOperation } from '../../../generated/entity/policies/policy';
import { EntityReference } from '../../../generated/type/entityReference';
import { queryClient } from '../../../queryClient';
import {
  entityConfig,
  mountEntityPage,
  PageConfig,
  servePickers,
} from '../entity-matrix/entityMatrix';
import { makeMetric } from '../fixtures/dataAssets';
import { uid } from '../fixtures/entities';
import {
  ADMIN,
  DATA_CONSUMER,
  Persona,
  servePersona,
} from '../fixtures/personas';
import { serveSearch } from '../fixtures/search';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled } from '../timeouts';

const ref = (
  entity: { id: string; name: string; fullyQualifiedName?: string },
  type: string
): EntityReference => ({
  id: entity.id,
  name: entity.name,
  fullyQualifiedName: entity.fullyQualifiedName,
  type,
});

const metric = (i: number, name: string, extra: Partial<Metric> = {}) =>
  ({
    id: uid('0e7c0000', i),
    name,
    fullyQualifiedName: name,
    displayName: name,
    description: `Metric ${name}`,
    granularity: MetricGranularity.Day,
    metricType: MetricType.Count,
    unitOfMeasurement: UnitOfMeasurement.Count,
    metricExpression: { code: 'COUNT(*)', language: Language.SQL },
    entityStatus: EntityStatus.Approved,
    childrenCount: 0,
    ...extra,
  } satisfies Metric);

const GROUP: MetricGroup = {
  id: uid('0e7c0000', 100),
  name: 'pw_metric_group',
  fullyQualifiedName: 'pw_metric_group',
  displayName: 'pw_metric_group',
  metricCount: 1,
};

const ROOT = metric(1, 'pw_metric_root', {
  childrenCount: 1,
  metricGroup: ref(GROUP, 'metricGroup'),
});
const CHILD = metric(2, 'pw_metric_child', {
  parent: ref(ROOT, 'metric'),
  entityStatus: EntityStatus.Draft,
});
const OTHER = metric(3, 'pw_metric_other');
const METRICS = [ROOT, CHILD, OTHER];

const ITEMS: MetricHierarchyItem[] = [
  { kind: Kind.MetricGroup, group: GROUP },
  { kind: Kind.Metric, metric: OTHER },
];

const nameMatches = (m: Metric, q: string | null) =>
  !q || m.name.includes(q.replaceAll('*', ''));

/**
 * The list page: roots (and groups) from /metrics/hierarchy, a parent's
 * children from /metrics?parent=, a group's members from
 * /metricGroups/:id/metrics, and the search index for the status filter
 * and the search paths. A root stays when it or a descendant matches `q`.
 */
const serveMetricList = () => {
  const hierarchyQueries: string[] = [];
  const deletes: string[] = [];
  const searches = serveSearch({ metric: METRICS }, undefined, {
    applyQueryFilter: true,
  });
  const keeps = (m: Metric, q: string | null) =>
    nameMatches(m, q) ||
    METRICS.some((c) => c.parent?.id === m.id && nameMatches(c, q));

  worker.use(
    http.get('/api/v1/metrics/hierarchy', ({ request }) => {
      const q = new URL(request.url).searchParams.get('q');
      hierarchyQueries.push(q ?? '');
      const data = ITEMS.filter((item) =>
        item.group ? keeps(ROOT, q) : keeps(item.metric as Metric, q)
      );

      return HttpResponse.json({
        data,
        paging: { offset: 0, limit: 15, total: data.length },
      });
    }),
    http.get('/api/v1/metricGroups/:id/metrics', ({ request }) => {
      const q = new URL(request.url).searchParams.get('q');
      const data = keeps(ROOT, q) ? [ROOT] : [];

      return HttpResponse.json({ data, paging: { total: data.length } });
    }),
    http.get('/api/v1/metrics', ({ request }) => {
      const parent = new URL(request.url).searchParams.get('parent');
      const data = METRICS.filter(
        (m) => m.parent?.fullyQualifiedName === parent
      );

      return HttpResponse.json({ data, paging: { total: data.length } });
    }),
    http.get('/api/v1/metrics/observability/summary', () =>
      HttpResponse.json([])
    ),
    http.get('/api/v1/metrics/:id/observability', () => HttpResponse.json({})),
    http.delete('/api/v1/metrics/async/:id', ({ params, request }) => {
      deletes.push(`${params.id}${new URL(request.url).search}`);

      return HttpResponse.json({
        jobId: `delete-${params.id}`,
        message: 'Delete operation initiated',
      });
    })
  );

  return { hierarchyQueries, deletes, searches };
};

const grid = () => page.getByRole('grid', { name: 'Metrics' });
const rowOf = (m: Metric) =>
  grid().getByRole('row', { name: new RegExp(m.name) });
const exactText = (text: string) => page.getByText(text, { exact: true });

const openList = async () => {
  await renderApp('/metrics');

  await expect
    .element(page.getByTestId(`metric-group-${GROUP.name}`), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
};

const search = async (term: string, served: string[]) => {
  await userEvent.fill(
    page.getByTestId('metric-search').getByRole('textbox'),
    term
  );

  await expect.poll(() => served.includes(term)).toBe(true);
};

const fillAndCreate = async (name: string) => {
  await expect.element(page.getByTestId('add-metric-container')).toBeVisible();

  await userEvent.fill(page.getByTestId('name'), name);
  await userEvent.fill(
    page.getByTestId('metric-code').getByRole('textbox'),
    'COUNT(*)'
  );
  await userEvent.click(page.getByTestId('create-button'));
};

const select = (m: Metric) =>
  userEvent.click(rowOf(m).getByCSS('label[slot="selection"]'));

describe('Metric hierarchy on the list page', () => {
  beforeEach(() => {
    queryClient.clear();
  });

  test(
    'lists roots and groups, reveals children on expand, selects without navigating',
    async () => {
      const { hierarchyQueries } = serveMetricList();
      await openList();

      expect(hierarchyQueries[0]).toBe('');
      await expect.element(exactText(ROOT.name)).toBeVisible();
      await expect.element(exactText(OTHER.name)).toBeVisible();
      // A variant stays collapsed until its parent is expanded.
      await expect.element(exactText(CHILD.name)).not.toBeInTheDocument();

      await select(ROOT);

      await expect.element(page.getByTestId('bulk-edit-metric')).toBeVisible();
      await expect
        .element(page.getByTestId('bulk-delete-metric'))
        .toBeVisible();
      await expect
        .element(page.getByTestId('__location'))
        .toHaveTextContent('/metrics');

      await userEvent.click(page.getByTestId('clear-metric-selection'));

      await expect
        .element(page.getByTestId('bulk-delete-metric'))
        .not.toBeInTheDocument();
      await expect.element(page.getByTestId('metric-search')).toBeVisible();

      await userEvent.click(page.getByTestId(`expand-${ROOT.id}`));

      await expect.element(exactText(CHILD.name)).toBeVisible();
      await expect
        .element(rowOf(ROOT).getByRole('link', { name: ROOT.name }))
        .toHaveAttribute('href', `/metric/${ROOT.name}`);
    },
    scaled(90_000)
  );

  test(
    'switches to cards and back, collapses a group, searches, filters by status and hides a column',
    async () => {
      const { hierarchyQueries, searches } = serveMetricList();
      await openList();

      await userEvent.click(page.getByTestId('metric-card-view-button'));

      await expect.element(page.getByTestId('metric-card-view')).toBeVisible();
      await expect
        .element(page.getByTestId(`metric-group-card-${GROUP.name}`))
        .toBeVisible();

      await userEvent.click(page.getByTestId(`metric-group-${GROUP.name}`));

      await expect.element(exactText(ROOT.name)).not.toBeInTheDocument();

      await userEvent.click(page.getByTestId(`metric-group-${GROUP.name}`));

      await expect.element(exactText(ROOT.name)).toBeVisible();

      await userEvent.click(page.getByTestId('metric-table-view-button'));

      await expect.element(grid()).toBeVisible();

      await search(CHILD.name, hierarchyQueries);

      // The root stays because its child matches; the other root goes, and
      // the page expands the root so the matched child shows.
      await expect.element(exactText(OTHER.name)).not.toBeInTheDocument();
      await expect.element(exactText(ROOT.name)).toBeVisible();
      await expect.element(exactText(CHILD.name)).toBeVisible();

      await search(ROOT.name, hierarchyQueries);
      await userEvent.click(page.getByRole('button', { name: 'Status' }));
      await userEvent.click(
        page.getByRole('menuitemradio', { name: 'Approved' })
      );

      await expect
        .poll(() =>
          searches.some((params) =>
            (params.get('query_filter') ?? '').includes(EntityStatus.Approved)
          )
        )
        .toBe(true);
      await expect
        .element(rowOf(ROOT).getByTestId('metric-status-pill'))
        .toHaveTextContent('Approved');

      const description = grid().getByRole('columnheader', {
        name: 'Description',
      });

      await expect.element(description).toBeVisible();

      await userEvent.click(page.getByTestId('column-dropdown'));
      await userEvent.click(page.getByTestId('column-menu-item-description'));

      await expect.element(description).not.toBeInTheDocument();
      await expect
        .element(rowOf(ROOT).getByTestId('metric-status-pill'))
        .toBeVisible();
    },
    scaled(90_000)
  );

  test(
    'bulk delete asks first, then starts a recursive async delete per selected metric',
    async () => {
      const { deletes } = serveMetricList();
      await openList();

      await select(OTHER);
      await userEvent.click(page.getByTestId('bulk-delete-metric'));
      const dialog = page.getByRole('dialog', { name: 'Delete Metrics' });

      await expect.element(dialog).toBeVisible();
      expect(deletes).toEqual([]);

      await userEvent.click(dialog.getByTestId('confirm-button'));

      await expect.poll(() => deletes).toEqual([`${OTHER.id}?recursive=true`]);
      await expect.element(dialog).not.toBeInTheDocument();
    },
    scaled(90_000)
  );
});

const VIEW_ONLY: Persona = {
  user: DATA_CONSUMER.user,
  allowed: [PolicyOperation.ViewAll],
};

const METRIC_PAGE: PageConfig = {
  ...entityConfig('Metric'),
  make: () => ({
    ...makeMetric(),
    metricType: MetricType.Count,
    unitOfMeasurement: UnitOfMeasurement.Count,
  }),
};

describe('Metric hierarchy on the metric page', () => {
  beforeEach(() => {
    queryClient.clear();
  });

  test(
    'shows the definition to a read-only user without an edit control',
    async () => {
      await mountEntityPage(METRIC_PAGE, VIEW_ONLY);
      const card = page.getByTestId('metric-definition-card');

      await expect.element(card).toBeVisible();
      await expect
        .element(card.getByTestId('metric-definition-unit'))
        .toHaveTextContent('Count');
      await expect
        .element(card.getByTestId('metric-definition-edit'))
        .not.toBeInTheDocument();
    },
    scaled(90_000)
  );

  test(
    'warns that deleting a metric deletes its child metrics too',
    async () => {
      const { server } = await mountEntityPage(METRIC_PAGE, ADMIN);
      const name = server.current().name;

      await userEvent.click(page.getByTestId('manage-button'));
      await userEvent.click(
        page
          .getByTestId('manage-dropdown-list-container')
          .getByTestId('delete-button')
      );
      const modal = page.getByTestId('delete-modal');

      await expect
        .element(modal)
        .toHaveTextContent(
          `Any child metrics under "${name}" will be soft deleted as well.`
        );
      await expect
        .element(modal)
        .toHaveTextContent(
          `Any child metrics under "${name}" will be permanently deleted as well.`
        );
    },
    scaled(90_000)
  );

  test(
    'creates a root, adds a child from its tree, walks the tree and edits the definition',
    async () => {
      const created: CreateMetric[] = [];
      const patches: Operation[][] = [];
      const store = new Map<string, Metric>();
      const byId = (id: unknown) =>
        [...store.values()].find((m) => m.id === id);
      serveMetricList();
      servePickers();
      servePersona(ADMIN);
      worker.use(
        http.get(
          '/api/v1/governance/intakeForms/entityType/metric',
          () => new HttpResponse(null, { status: 404 })
        ),
        http.get('/api/v1/metadata/types/name/metric/customProperties', () =>
          HttpResponse.json([])
        ),
        http.post('/api/v1/metrics', async ({ request }) => {
          const body = (await request.json()) as CreateMetric;
          created.push(body);
          const parent = body.parent ? store.get(body.parent) : undefined;
          const made = metric(10 + created.length, body.name, {
            metricExpression: body.metricExpression,
            parent: parent && ref(parent, 'metric'),
          });
          store.set(made.name, made);

          return HttpResponse.json(made, { status: 201 });
        }),
        http.get('/api/v1/metrics/name/:fqn', ({ params }) => {
          const found = store.get(String(params.fqn));

          return found
            ? HttpResponse.json(found)
            : HttpResponse.json({ code: 404 }, { status: 404 });
        }),
        http.patch('/api/v1/metrics/:id', async ({ params, request }) => {
          const ops = (await request.json()) as Operation[];
          patches.push(ops);
          const next = applyPatch(deepClone(byId(params.id)), ops)
            .newDocument as Metric;
          store.set(next.name, next);

          return HttpResponse.json(next);
        }),
        http.get('/api/v1/metrics/:id/assets', () =>
          HttpResponse.json({ data: [], paging: { total: 0 } })
        ),
        // MetricRepository.getHierarchyContext: the chain above and the
        // children below the metric.
        http.get('/api/v1/metrics/:id/hierarchy', ({ params }) => {
          const current = byId(params.id) as Metric;
          const children = [...store.values()].filter(
            (m) => m.parent?.id === current.id
          );

          return HttpResponse.json({
            current,
            ancestors: current.parent ? [byId(current.parent.id)] : [],
            children,
            siblings: [],
            childrenPaging: { total: children.length },
            siblingPaging: { total: 0 },
          });
        })
      );

      await openList();
      await userEvent.click(page.getByTestId('create-metric'));
      await fillAndCreate('pw_ui_root');

      await expect.poll(() => created.length).toBe(1);
      expect(created[0]).toMatchObject({
        name: 'pw_ui_root',
        metricExpression: { code: 'COUNT(*)' },
      });
      expect(created[0].parent).toBeUndefined();
      await expect
        .element(page.getByTestId('metric-tree-current'), {
          timeout: scaled(60_000),
        })
        .toHaveTextContent('pw_ui_root');
      await expect
        .element(page.getByTestId('metric-definition-unit'))
        .toBeVisible();

      await userEvent.click(page.getByTestId('add-child-metric'));

      await expect
        .element(page.getByTestId('parent-metric-inherited'))
        .toHaveTextContent('pw_ui_root');

      await fillAndCreate('pw_ui_child');

      await expect.poll(() => created.length).toBe(2);
      expect(created[1]).toMatchObject({
        name: 'pw_ui_child',
        parent: 'pw_ui_root',
      });

      const root = store.get('pw_ui_root') as Metric;
      const child = store.get('pw_ui_child') as Metric;
      const ancestor = page.getByTestId(`metric-tree-ancestor-${root.id}`);

      await expect.element(ancestor).toHaveTextContent('pw_ui_root');

      await userEvent.click(ancestor);

      await expect
        .element(page.getByTestId('__location'))
        .toHaveTextContent('/metric/pw_ui_root');
      await expect
        .element(page.getByTestId(`metric-tree-child-${child.id}`))
        .toHaveTextContent('pw_ui_child');

      await userEvent.click(page.getByTestId('metric-definition-edit'));
      await userEvent.fill(
        page
          .getByTestId('metric-definition-edit-dialog')
          .getByRole('textbox', { name: 'Code' }),
        'COUNT(DISTINCT order_id)'
      );
      await userEvent.click(page.getByTestId('metric-definition-save'));

      await expect
        .poll(() => patches.flat())
        .toContainEqual(
          expect.objectContaining({
            path: '/metricExpression/code',
            value: 'COUNT(DISTINCT order_id)',
          })
        );
      await expect
        .element(page.getByTestId('metric-expression-code'))
        .toHaveTextContent('COUNT(DISTINCT order_id)');
    },
    scaled(120_000)
  );
});
