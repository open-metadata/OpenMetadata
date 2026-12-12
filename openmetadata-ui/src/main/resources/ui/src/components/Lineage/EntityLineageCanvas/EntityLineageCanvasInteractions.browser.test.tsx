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
 * Interacting with the lineage canvas on an entity's Lineage tab: the layer
 * menu, the edge drawer and its SQL function, column tracing, node
 * breadcrumbs, the node menu, deleting nodes and edges with the menu or the
 * Delete key, the read-only canvas, and cycles. Replaces the browser half of
 * LineageInteraction.spec.ts; EntityLineageCanvas.browser.test.tsx has the
 * rest of the canvas.
 */
import { describe, expect, test } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import { queryClient } from '../../../queryClient';
import {
  edgeBetween,
  LineageDoc,
  lineageTable,
  LINEAGE_ROOT,
  serveLineage,
  ServeLineageSpec,
} from '../../../test/browser/fixtures/lineage';
import { serveSearch } from '../../../test/browser/fixtures/paging';
import {
  DATA_CONSUMER,
  servePersona,
} from '../../../test/browser/fixtures/personas';
import { renderApp } from '../../../test/browser/renderWithApp';
import { scaled } from '../../../test/browser/timeouts';

const SCHEMA_FQN = LINEAGE_ROOT.databaseSchema?.fullyQualifiedName ?? '';

const columnsOf = (tableFqn: string, ...names: string[]) =>
  names.map((name) => ({ name, fullyQualifiedName: `${tableFqn}.${name}` }));

const tableWithColumns = (n: number, name: string, columns: string[]) =>
  lineageTable(n, name, {
    columns: columnsOf(`${SCHEMA_FQN}.${name}`, ...columns),
  });

const ROOT: LineageDoc = {
  id: LINEAGE_ROOT.id,
  type: 'table',
  name: LINEAGE_ROOT.name,
  fullyQualifiedName: LINEAGE_ROOT.fullyQualifiedName ?? '',
  columns: columnsOf(LINEAGE_ROOT.fullyQualifiedName ?? '', 'order_id'),
};
const ROOT_COLUMN = ROOT.columns?.[0].fullyQualifiedName ?? '';

const lineageUrl = `/table/${encodeURIComponent(
  ROOT.fullyQualifiedName
)}/lineage`;

const node = (doc: LineageDoc) =>
  page.getByTestId(`lineage-node-${doc.fullyQualifiedName}`);
const edge = (from: LineageDoc, to: LineageDoc) =>
  page.getByTestId(`edge-${from.fullyQualifiedName}-${to.fullyQualifiedName}`);
const columnEdge = (from: string, to: string) =>
  page.getByTestId(`column-edge-${from}-${to}`);
const column = (fqn: string) => page.getByTestId(`column-${fqn}`);
const drawer = () => page.getByTestId('lineage-entity-panel');

const TRACED = 'custom-node-header-column-tracing';

const openCanvas = async (spec: ServeLineageSpec) => {
  const calls = serveLineage({ root: ROOT, ...spec });
  await renderApp(lineageUrl);

  await expect.element(node(ROOT), { timeout: scaled(60_000) }).toBeVisible();

  return calls;
};

/**
 * Selects an edge through its midpoint marker, a focusable "Edge" button, the
 * way a keyboard user does. A pointer click lands on React Flow's pane, which
 * hit-tests it against a layout still animating its fit to view.
 */
const openEdge = async (marker: Locator) => {
  await expect.element(marker).toBeInTheDocument();

  (marker.element() as HTMLButtonElement).focus();
  await userEvent.keyboard('{Enter}');
};

const turnOnColumnLayer = async () => {
  await userEvent.click(page.getByTestId('lineage-layer-btn'));
  await userEvent.click(page.getByTestId('lineage-layer-column-btn'));
  await userEvent.keyboard('{Escape}');
};

// React Flow's pane sits under the nodes; a pointer click at its centre would
// land on one of them.
const clickPane = () =>
  (document.querySelector('.react-flow__pane') as HTMLElement).click();

const closeDrawer = async () => {
  await userEvent.click(drawer().getByTestId('drawer-close-icon'));

  await expect.element(drawer()).not.toBeInTheDocument();
};

const openNodeMenu = async (doc: LineageDoc) => {
  await userEvent.click(node(doc).getByTestId('lineage-node-menu'));
};

const TARGET = lineageTable(51, 'orders_target');

describe('Lineage canvas interactions', () => {
  test(
    'the column layer stays selected when the layer menu opens again',
    async () => {
      await openCanvas({});
      const columnLayer = page.getByTestId('lineage-layer-column-btn');

      await turnOnColumnLayer();

      await expect.element(columnLayer).not.toBeInTheDocument();

      await userEvent.click(page.getByTestId('lineage-layer-btn'));

      await expect.element(columnLayer).toHaveAttribute('data-selected');
    },
    scaled(90_000)
  );

  test(
    'clicking an edge opens its drawer with the edge actions',
    async () => {
      await openCanvas({ downstream: [{ doc: TARGET, depth: 1 }] });

      await openEdge(edge(ROOT, TARGET));

      await expect
        .element(drawer().getByTestId('edge-header-title'))
        .toHaveTextContent('Edge Information');

      await userEvent.click(drawer().getByTestId('edge-drawer-menu'));

      await expect
        .element(page.getByRole('menuitem', { name: 'Edit Pipeline' }))
        .toBeVisible();
      await expect
        .element(page.getByRole('menuitem', { name: 'Delete' }))
        .toBeVisible();
    },
    scaled(90_000)
  );

  test(
    'editing the SQL function of a column edge saves it on the edge',
    async () => {
      const target = tableWithColumns(52, 'orders_fn', ['id']);
      const toColumn = target.columns?.[0].fullyQualifiedName ?? '';
      const calls = await openCanvas({
        downstream: [{ doc: target, depth: 1 }],
        edges: [
          edgeBetween(ROOT, target, {
            columns: [{ fromColumns: [ROOT_COLUMN], toColumn }],
          }),
        ],
      });
      await turnOnColumnLayer();

      await openEdge(columnEdge(ROOT_COLUMN, toColumn));
      // A column edge's drawer shows only its SQL function section.
      const section = drawer();

      await expect
        .element(section.getByTestId('sql-function'))
        .toHaveTextContent('--');

      await userEvent.click(section.getByTestId('edit-button'));
      await userEvent.fill(page.getByTestId('sql-function-input'), 'count');
      await userEvent.click(page.getByTestId('save'));

      await expect
        .element(section.getByTestId('sql-function'))
        .toHaveTextContent('count');
      expect(calls.puts).toHaveLength(1);
      expect(calls.puts[0].edge).toMatchObject({
        fromEntity: { id: ROOT.id, type: 'table' },
        toEntity: { id: target.id, type: 'table' },
        lineageDetails: {
          columnsLineage: [
            { fromColumns: [ROOT_COLUMN], toColumn, function: 'count' },
          ],
        },
      });
    },
    scaled(90_000)
  );

  // UP -> root -> LEFT, and root -> RIGHT, joined column to column.
  describe('column tracing', () => {
    const UP = tableWithColumns(53, 'orders_up', ['src_id']);
    const LEFT = tableWithColumns(54, 'orders_left', ['left_id']);
    const RIGHT = tableWithColumns(55, 'orders_right', ['right_id']);
    const colOf = (doc: LineageDoc) =>
      doc.columns?.[0].fullyQualifiedName ?? '';
    const columnLink = (from: LineageDoc, to: LineageDoc, fromCol: string) =>
      edgeBetween(from, to, {
        columns: [{ fromColumns: [fromCol], toColumn: colOf(to) }],
      });

    const openTracingCanvas = async () => {
      await openCanvas({
        upstream: [{ doc: UP, depth: 1 }],
        downstream: [
          { doc: LEFT, depth: 1 },
          { doc: RIGHT, depth: 1 },
        ],
        edges: [
          edgeBetween(UP, ROOT, {
            columns: [{ fromColumns: [colOf(UP)], toColumn: ROOT_COLUMN }],
          }),
          columnLink(ROOT, LEFT, ROOT_COLUMN),
          columnLink(ROOT, RIGHT, ROOT_COLUMN),
        ],
      });
      await turnOnColumnLayer();

      await expect.element(column(colOf(UP))).toBeVisible();
    };

    test(
      'selecting a column traces its path and the edges on it',
      async () => {
        await openTracingCanvas();

        await userEvent.click(column(colOf(UP)));

        await expect.element(column(colOf(UP))).toHaveClass(TRACED);
        await expect.element(column(ROOT_COLUMN)).toHaveClass(TRACED);
        await expect
          .element(columnEdge(colOf(UP), ROOT_COLUMN))
          .toHaveAttribute('data-edge-state', 'traced');
      },
      scaled(90_000)
    );

    test(
      'selecting a column does not trace a branch it does not feed',
      async () => {
        await openTracingCanvas();

        await userEvent.click(column(colOf(LEFT)));

        await expect.element(column(colOf(LEFT))).toHaveClass(TRACED);
        await expect.element(column(ROOT_COLUMN)).toHaveClass(TRACED);
        await expect.element(column(colOf(RIGHT))).not.toHaveClass(TRACED);
      },
      scaled(90_000)
    );

    test(
      'clicking the pane clears the traced path',
      async () => {
        await openTracingCanvas();

        await userEvent.click(column(colOf(LEFT)));

        await expect.element(column(ROOT_COLUMN)).toHaveClass(TRACED);

        clickPane();

        await expect.element(column(colOf(LEFT))).not.toHaveClass(TRACED);
        await expect.element(column(ROOT_COLUMN)).not.toHaveClass(TRACED);
      },
      scaled(90_000)
    );
  });

  test(
    'a node shows its service, database and schema as a breadcrumb',
    async () => {
      const target = lineageTable(56, 'orders_crumbs', {
        database: { name: 'pw_db', displayName: 'pw_db' },
        databaseSchema: { name: 'pw_schema', displayName: 'pw_schema' },
      });
      await openCanvas({ downstream: [{ doc: target, depth: 1 }] });
      const crumbs = node(target).getByTestId('lineage-breadcrumbs');

      await expect.element(crumbs).toBeVisible();

      // autoCollapse may fold the middle crumbs into "...": what shows is
      // still the path in order.
      const shown = [
        ...crumbs.element().querySelectorAll('.lineage-breadcrumb-item'),
      ].map((item) => item.textContent?.trim());
      const path = ['pw_mysql', 'pw_db', 'pw_schema'];

      expect(shown.length).toBeGreaterThan(0);
      expect(shown).toEqual(path.filter((part) => shown.includes(part)));
    },
    scaled(90_000)
  );

  test(
    'adding an upstream asset from the node menu saves the edge into this node and draws it',
    async () => {
      const calls = await openCanvas({
        // Not connected yet, so the canvas does not draw it.
        upstream: [{ doc: TARGET, depth: 1 }],
        edges: [],
      });
      serveSearch('table', [{ ...TARGET, entityType: 'table' }]);

      await openNodeMenu(ROOT);
      await userEvent.click(
        page.getByRole('menuitem', { name: 'Edit Upstream' })
      );
      const popover = page.getByTestId('add-lineage-popover');

      await expect.element(popover).toBeVisible();
      await expect.element(drawer()).not.toBeInTheDocument();

      await userEvent.click(popover.getByTestId('add-lineage-type-select'));
      await userEvent.click(
        page.getByRole('menuitemradio', { name: /Tables/ })
      );
      await userEvent.fill(
        popover.getByTestId('add-lineage-entity-input').getByRole('combobox'),
        TARGET.name
      );
      await userEvent.click(
        page.getByTestId(`option-${TARGET.fullyQualifiedName}`)
      );
      await userEvent.click(popover.getByTestId('add-lineage-submit'));

      await expect.element(node(TARGET)).toBeVisible();
      await expect.element(edge(TARGET, ROOT)).toBeInTheDocument();
      expect(calls.puts).toHaveLength(1);
      expect(calls.puts[0].edge).toMatchObject({
        fromEntity: { id: TARGET.id, type: 'table' },
        toEntity: { id: ROOT.id, type: 'table' },
      });
    },
    scaled(90_000)
  );

  test(
    'deleting a node from its menu asks first; cancel keeps it, confirm removes its edge',
    async () => {
      const calls = await openCanvas({
        downstream: [{ doc: TARGET, depth: 1 }],
      });
      const modal = page.getByTestId('delete-node-confirmation-modal');

      await openNodeMenu(TARGET);
      await userEvent.click(page.getByRole('menuitem', { name: 'Delete' }));

      await expect.element(modal).toBeVisible();

      await userEvent.click(modal.getByTestId('cancel-button'));

      await expect.element(modal).not.toBeInTheDocument();
      await expect.element(node(TARGET)).toBeVisible();
      expect(calls.deletes).toEqual([]);

      await openNodeMenu(TARGET);
      await userEvent.click(page.getByRole('menuitem', { name: 'Delete' }));
      await userEvent.click(modal.getByTestId('confirm-button'));

      await expect.element(node(TARGET)).not.toBeInTheDocument();
      expect(calls.deletes).toEqual([
        `/api/v1/lineage/table/${ROOT.id}/table/${TARGET.id}`,
      ]);
    },
    scaled(90_000)
  );

  test(
    'pressing Delete on a selected edge asks to confirm deleting it',
    async () => {
      const calls = await openCanvas({
        downstream: [{ doc: TARGET, depth: 1 }],
      });

      await openEdge(edge(ROOT, TARGET));
      await closeDrawer();
      await userEvent.keyboard('{Delete}');

      await expect
        .element(page.getByTestId('delete-edge-confirmation-modal'))
        .toBeVisible();
      expect(calls.deletes).toEqual([]);
    },
    scaled(90_000)
  );

  test(
    'pressing Delete on a selected node asks first, and cancel keeps it',
    async () => {
      const calls = await openCanvas({
        downstream: [{ doc: TARGET, depth: 1 }],
      });
      const modal = page.getByTestId('delete-node-confirmation-modal');

      await userEvent.click(
        node(TARGET)
          .getByTestId('entity-header-display-name')
          .getByRole('button')
      );

      await expect.element(drawer()).toBeVisible();

      await closeDrawer();
      await userEvent.keyboard('{Delete}');

      await expect.element(modal).toBeVisible();

      await userEvent.click(modal.getByTestId('cancel-button'));

      await expect.element(modal).not.toBeInTheDocument();
      await expect.element(node(TARGET)).toBeVisible();
      expect(calls.deletes).toEqual([]);
    },
    scaled(90_000)
  );

  test(
    'a user without EditLineage gets no node menu',
    async () => {
      // Permissions are cached on the app's query client across tests.
      queryClient.clear();
      servePersona(DATA_CONSUMER);
      serveLineage({
        root: ROOT,
        downstream: [{ doc: TARGET, depth: 1 }],
      });
      await renderApp(lineageUrl, DATA_CONSUMER.user);

      await expect
        .element(node(TARGET), { timeout: scaled(60_000) })
        .toBeVisible();
      await expect.element(node(ROOT)).toBeVisible();
      expect(
        document.querySelectorAll('[data-testid="lineage-node-menu"]')
      ).toHaveLength(0);

      queryClient.clear();
    },
    scaled(90_000)
  );

  test(
    'a lineage cycle draws each of its nodes and edges once',
    async () => {
      const topic: LineageDoc = {
        id: '00000000-0000-4000-8000-000000000157',
        type: 'topic',
        name: 'order_events',
        fullyQualifiedName: 'pw_kafka.order_events',
      };
      const dashboard: LineageDoc = {
        id: '00000000-0000-4000-8000-000000000158',
        type: 'dashboard',
        name: 'orders_dashboard',
        fullyQualifiedName: 'pw_superset.orders_dashboard',
      };
      const cycle: Array<[LineageDoc, LineageDoc]> = [
        [ROOT, topic],
        [topic, dashboard],
        [dashboard, ROOT],
      ];
      await openCanvas({
        downstream: [
          { doc: topic, depth: 1 },
          { doc: dashboard, depth: 2 },
        ],
        edges: cycle.map(([from, to]) => edgeBetween(from, to)),
      });

      for (const doc of [topic, dashboard]) {
        await expect.element(node(doc)).toBeVisible();
      }
      for (const [from, to] of cycle) {
        await expect.element(edge(from, to)).toBeInTheDocument();

        expect(edge(from, to).elements()).toHaveLength(1);
      }

      expect(
        document.querySelectorAll(
          `.react-flow__node > [data-testid="lineage-node-${ROOT.fullyQualifiedName}"]`
        )
      ).toHaveLength(1);
    },
    scaled(90_000)
  );
});
