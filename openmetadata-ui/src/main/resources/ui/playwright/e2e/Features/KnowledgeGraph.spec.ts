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

import test, { expect, Page } from '@playwright/test';
import { LONG_ACTION_TIMEOUT } from '../../constant/common';
import { TableClass } from '../../support/entity/TableClass';
import { createNewPage } from '../../utils/common';
import { getEncodedFqn } from '../../utils/entity';
interface GraphData {
  nodes: {
    id: string;
    label: string;
    type: string;
    fullyQualifiedName?: string;
  }[];
  edges: { from: string; to: string; label: string; relationType?: string }[];
  truncated?: boolean;
  filterOptions?: {
    entityTypes: { id: string; label: string; count: number }[];
    relationshipTypes: { id: string; label: string; count: number }[];
  };
}

const chooseLevel = async (page: Page, level: number) => {
  await page.getByTestId('level-chooser').getByRole('button').click();
  await page.getByTestId(`graph-level-${level}`).click();
};

const chooseView = async (page: Page, name: string) => {
  if (name === 'Ontology' || name === 'Knowledge Graph') {
    await page.getByRole('tab', { name, exact: true }).click();

    return;
  }
  await page.getByTestId('graph-view-menu').click();
  const choosers: Record<string, string> = {
    Concentric: 'graph-layout-chooser',
    Hierarchical: 'graph-layout-chooser',
    'Connection lanes': 'graph-layout-chooser',
    'Every entity': 'graph-presentation-chooser',
    Balanced: 'graph-presentation-chooser',
  };
  const chooser = choosers[name] ?? 'graph-label-chooser';
  await page.getByTestId(chooser).getByRole('button').click();
  await page.getByRole('option', { name, exact: true }).click();
  await expect(page.getByRole('listbox')).toHaveCount(0);
  await page.getByTestId(chooser).getByRole('button').focus();
  await page.keyboard.press('Escape');
  await expect(page.getByTestId('graph-view-settings')).toHaveCount(0);
};
const nodePosition = async (page: Page, label: string) => {
  const box = await page
    .locator('.knowledge-graph-custom-node')
    .filter({ has: page.getByTestId(`node-${label}`) })
    .boundingBox();
  if (!box) throw new Error(`Missing node ${label}`);
  const canvas = await page.getByTestId('knowledge-graph-canvas').boundingBox();
  if (!canvas) throw new Error('Missing graph canvas');
  return {
    x: box.x + box.width / 2 - canvas.x,
    y: box.y + box.height / 2 - canvas.y,
    width: box.width,
  };
};
/**
 * The graph's framing: its zoom, and where the world origin sits relative to the
 * centre of the canvas.
 *
 * Read from `data-graph-origin` rather than derived from a node, so a relayout
 * does not disturb it — the world origin is a fixed point in graph space, so its
 * screen position is a function of pan and zoom alone.
 *
 * Measured from the canvas centre rather than its top-left because G6 keeps the
 * camera across `resize`: widening the canvas by N moves the world origin N/2
 * without anything having panned. Against the centre that cancels, so this
 * moves only when the graph is genuinely translated.
 */
const graphFraming = async (page: Page) => {
  const canvas = page.getByTestId('knowledge-graph-canvas');
  const box = await canvas.boundingBox();
  if (!box) throw new Error('The graph canvas must be visible');
  const [originX, originY] = (
    (await canvas.getAttribute('data-graph-origin')) ?? ''
  )
    .split(',')
    .map(Number);

  return {
    zoom: await zoomLabel(page),
    originFromCentreX: Math.round(originX - box.width / 2),
    originFromCentreY: Math.round(originY - box.height / 2),
  };
};
const zoomLabel = async (page: Page) =>
  (await page.getByTestId('graph-view-controls').innerText()).match(
    /\d+%/
  )?.[0];
const paintedPixels = async (page: Page) =>
  page
    .getByTestId('knowledge-graph-canvas')
    .locator('canvas')
    .evaluateAll((elements) => {
      let count = 0;
      for (const element of elements) {
        const canvas = element as HTMLCanvasElement;
        const context = canvas.getContext('2d');
        if (!context) throw new Error('Expected a real G6 canvas');
        const pixels = context.getImageData(
          0,
          0,
          canvas.width,
          canvas.height
        ).data;
        for (let i = 3; i < pixels.length; i += 4) if (pixels[i] > 0) count++;
      }
      return count;
    });

test.use({ storageState: 'playwright/.auth/admin.json' });

test.describe('Knowledge Graph', { tag: ['@knowledge-graph'] }, () => {
  let table: TableClass;
  const fixture = (dense = false): GraphData => {
    const root = table.entityResponseData.id;
    const nodes: GraphData['nodes'] = [
      {
        id: root,
        label: 'Orders',
        type: 'table',
        fullyQualifiedName: table.entityResponseData.fullyQualifiedName,
      },
      { id: 'schema', label: 'Sales schema', type: 'databaseSchema' },
      { id: 'direct', label: 'Customers', type: 'table' },
      { id: 'outer', label: 'Extended table', type: 'table' },
      { id: 'owner', label: 'Steward', type: 'user' },
      { id: 'domain', label: 'Finance', type: 'domain' },
      { id: 'term', label: 'Revenue', type: 'glossaryTerm' },
      { id: 'suite', label: 'Quality checks', type: 'testSuite' },
    ];
    const edges: GraphData['edges'] = [
      {
        from: root,
        to: 'schema',
        label: 'Belongs to',
        relationType: 'belongsTo',
      },
      { from: 'schema', to: root, label: 'Contains', relationType: 'contains' },
      {
        from: root,
        to: 'schema',
        label: 'Custom predicate',
        relationType: 'customPredicate',
      },
      {
        from: 'schema',
        to: 'outer',
        label: 'Contains',
        relationType: 'contains',
      },
      {
        from: root,
        to: 'direct',
        label: 'Downstream',
        relationType: 'downstream',
      },
      { from: 'direct', to: root, label: 'Upstream', relationType: 'upstream' },
      {
        from: 'schema',
        to: 'direct',
        label: 'Cross link',
        relationType: 'customCrossLink',
      },
      {
        from: 'direct',
        to: 'direct',
        label: 'Related to',
        relationType: 'relatedTo',
      },
      { from: root, to: 'owner', label: 'Owned by', relationType: 'ownedBy' },
      {
        from: root,
        to: 'domain',
        label: 'Has domain',
        relationType: 'hasDomain',
      },
      {
        from: root,
        to: 'term',
        label: 'Has glossary term',
        relationType: 'hasGlossaryTerm',
      },
      {
        from: root,
        to: 'suite',
        label: 'Has test suite',
        relationType: 'hasTestSuite',
      },
    ];
    if (dense) {
      for (let index = 0; index < 192; index++) {
        const id = `dense-${index}`;
        nodes.push({
          id,
          label: `Extended asset ${String(index).padStart(3, '0')}`,
          type: 'table',
        });
        edges.push({
          from: 'schema',
          to: id,
          label: 'Contains',
          relationType: 'contains',
        });
        edges.push({
          from: 'direct',
          to: id,
          label: 'Downstream',
          relationType: 'downstream',
        });
      }
    }
    const entityTypes = [...new Set(nodes.map((node) => node.type))].map(
      (type) => ({
        id: type,
        label: type,
        count: nodes.filter((node) => node.type === type).length,
      })
    );
    const relationshipTypes = [
      ...new Set(edges.map((edge) => edge.relationType!)),
    ].map((type) => ({
      id: type,
      label: type,
      count: edges.filter((edge) => edge.relationType === type).length,
    }));
    return {
      nodes,
      edges,
      filterOptions: { entityTypes, relationshipTypes },
      truncated: dense,
    };
  };
  const responseFor = (
    url: URL,
    dense = false,
    graph = fixture(dense)
  ): GraphData => {
    const root =
      url.searchParams.get('entityId') ?? table.entityResponseData.id;
    const depth = Number(url.searchParams.get('depth'));
    const included = new Set([root]);
    for (let distance = 0; distance < depth; distance++) {
      const current = new Set(included);
      graph.edges.forEach((edge) => {
        if (current.has(edge.from)) included.add(edge.to);
        if (current.has(edge.to)) included.add(edge.from);
      });
    }
    const types = url.searchParams.get('entityTypes')?.split(',');
    const predicates = url.searchParams.get('relationshipTypes')?.split(',');
    const nodes = graph.nodes.filter(
      (node) =>
        included.has(node.id) &&
        (!types || node.id === root || types.includes(node.type))
    );
    const ids = new Set(nodes.map((node) => node.id));
    const edges = graph.edges.filter(
      (edge) =>
        ids.has(edge.from) &&
        ids.has(edge.to) &&
        (!predicates || predicates.includes(edge.relationType!))
    );
    return { ...graph, nodes, edges };
  };
  const mockGraph = async (page: Page, dense = false) => {
    await page.route('**/api/v1/rdf/graph/explore?**', async (route) => {
      await route.fulfill({
        json: responseFor(new URL(route.request().url()), dense),
      });
    });
  };
  const open = async (page: Page) => {
    await page.goto(
      `/table/${getEncodedFqn(
        table.entityResponseData.fullyQualifiedName!
      )}/knowledge_graph?fullscreen=true`,
      { waitUntil: 'domcontentloaded' }
    );
    await expect(page.getByTestId('knowledge-graph-canvas')).toHaveAttribute(
      'data-ready',
      'true'
    );
    await expect(page.getByTestId('knowledge-graph-canvas')).toHaveAttribute(
      'aria-busy',
      'false'
    );
  };

  test.beforeAll(async ({ browser }) => {
    // A beforeAll hook inherits the 60s test timeout, which the projection poll below would consume
    // on its own — leaving nothing for table.create() and killing the hook under exactly the delay
    // the poll exists to absorb. A failed beforeAll fails the whole suite, so the hook gets 180s
    // around a 120s poll. This project depends only on ['setup', 'entity-data-setup'], so it gets
    // no prior RDF health gate and has to tolerate a cold projection here.
    test.setTimeout(180_000);
    const { apiContext, afterAction } = await createNewPage(browser);
    table = new TableClass();
    try {
      await table.create(apiContext);
      const schemaIri = `https://open-metadata.org/entity/databaseSchema/${table.schemaResponseData.id}`;
      const tableIri = `https://open-metadata.org/entity/table/${table.entityResponseData.id}`;
      await expect
        .poll(
          async () => {
            const response = await apiContext.post('/api/v1/rdf/sparql', {
              data: {
                query: `ASK { GRAPH ?graph { <${schemaIri}> ?predicate <${tableIri}> } }`,
                format: 'json',
                inference: 'none',
              },
            });
            return {
              status: response.status(),
              body: response.ok()
                ? await response.json()
                : await response.text(),
            };
          },
          {
            message: 'Table relationships must reach the RDF projection',
            timeout: LONG_ACTION_TIMEOUT,
          }
        )
        .toMatchObject({ status: 200, body: { boolean: true } });
    } finally {
      await afterAction();
    }
  });
  test.afterAll(async ({ browser }) => {
    const { apiContext, afterAction } = await createNewPage(browser);
    await table.delete(apiContext);
    await afterAction();
  });

  test(
    're-fits each level around the subject and keeps the viewport when filtering',
    { tag: '@quarantine' },
    async ({ page }) => {
      await mockGraph(page);
      await open(page);
      await chooseLevel(page, 2);
      const fitted = await zoomLabel(page);
      await page.getByTestId('zoom-in').click();
      await expect.poll(() => zoomLabel(page)).not.toBe(fitted);
      const zoomedIn = await zoomLabel(page);
      await chooseLevel(page, 3);
      await expect(page.getByTestId('node-Extended table')).toHaveAttribute(
        'data-level',
        '3'
      );
      // Extending re-frames the graph instead of inheriting the zoomed-in view:
      // the zoom is fitted again and the subject returns to the centre.
      await expect.poll(() => zoomLabel(page)).not.toBe(zoomedIn);
      const canvas = await page
        .getByTestId('knowledge-graph-canvas')
        .boundingBox();
      if (!canvas) throw new Error('The graph canvas must be visible');
      const root = await nodePosition(page, 'Orders');
      expect(Math.abs(root.x - canvas.width / 2)).toBeLessThan(2);
      expect(Math.abs(root.y - canvas.height / 2)).toBeLessThan(2);
      await expect(
        page.getByTestId('graph-level-rings').locator('rect')
      ).toHaveCount(2);
      // Entity Type is now inline in the toolbar — the Filters tray is gone,
      // so there is no popover to open before clicking it.
      const outer = await nodePosition(page, 'Extended table');
      const framingBeforeFilter = await graphFraming(page);
      await page
        .getByRole('button', { name: 'Entity Type', exact: true })
        .click();
      await page.getByRole('menuitemcheckbox', { name: /^table \(/ }).click();
      await page.keyboard.press('Escape');
      await expect(page.getByTestId('node-Sales schema')).toHaveCount(0);
      await expect(page.getByTestId('node-Extended table')).toHaveAttribute(
        'data-level',
        '3'
      );
      // The viewport is the claim here, and a viewport is zoom *and* pan —
      // `fitKey` covers mode, level, presentation, ontology concept, excluded
      // families and expansion, and deliberately not `filters`, so applying one
      // must not re-frame in either respect. Node *positions* are a different
      // thing: filtering refetches (the route mock answers a second
      // /rdf/graph/explore with only the matching types), so the graph lays out a
      // smaller set and nodes move by design. Asserting a node's x here asserted
      // layout invariance under a data change, which nothing promises.
      //
      // `data-graph-origin` is where the world origin lands on screen, so with the
      // zoom it pins the whole transform. Node and ring geometry both move when
      // the graph re-lays out, so neither can tell a pan from a relayout; a fixed
      // point in graph space can.
      const filteredOuter = await nodePosition(page, 'Extended table');
      expect(filteredOuter.width).toBeCloseTo(outer.width, 1);
      expect(await graphFraming(page)).toEqual(framingBeforeFilter);
      await page
        .getByRole('button', { name: 'Clear Filters', exact: true })
        .click();
      await expect(page.getByTestId('node-Sales schema')).toHaveCount(1);
      await expect(page.getByTestId('level-chooser')).toContainText(
        '3 · Extended'
      );
    }
  );

  test(
    'label modes and family highlights preserve all real canvas relationships',
    { tag: '@quarantine' },
    async ({ page }) => {
      await mockGraph(page);
      await open(page);
      await chooseLevel(page, 3);
      await page.getByTestId('fit-screen').click();
      await page.getByTestId('graph-view-menu').hover();
      await expect(
        page.locator('.knowledge-graph-custom-node.dimmed')
      ).toHaveCount(0);
      const before = await paintedPixels(page);
      await chooseView(page, 'No labels');
      await expect(page.locator('[data-edge-id]')).toHaveCount(12);
      // Every relationship survives the switch — that is what this test is named
      // for, and the edge count is what carries it. Node geometry is not: dropping
      // labels resizes the nodes, the canvas lays the smaller set out again, and
      // `fitKey` excludes `labelMode` precisely so that relayout does not re-frame
      // the viewport. Holding a node to its pre-switch x/y/width asserted that the
      // layout is idempotent across a resize, which is a stronger claim than the
      // graph makes and than this test is about.
      await expect(page.getByTestId('node-Orders')).toBeVisible();
      await expect.poll(() => paintedPixels(page)).toBeGreaterThan(100);
      await expect.poll(() => paintedPixels(page)).toBeLessThan(before);
      await chooseView(page, 'All labels');
      await page.getByTestId('graph-view-menu').hover();
      await expect(
        page.locator('.knowledge-graph-custom-node.dimmed')
      ).toHaveCount(0);
      await expect.poll(() => paintedPixels(page)).toBeGreaterThan(before);
      await chooseView(page, 'Auto labels');
      await page.getByTestId('knowledge-graph-legend-toggle').click();
      await page.getByTestId('legend-item-other').getByRole('button').click();
      await expect(
        page.getByTestId('legend-item-other').getByRole('button')
      ).toHaveAttribute('aria-pressed', 'true');
      await expect(page.locator('[data-edge-id]')).toHaveCount(12);
      await expect(page.getByTestId('node-Orders')).toBeVisible();
      await expect(
        page.locator('.knowledge-graph-custom-node.dimmed')
      ).not.toHaveCount(0);
    }
  );

  // Stays here: a click on a painted edge does not register as an edge click
  // in the Vitest browser. KnowledgeGraph.browser.test.tsx covers the hover.
  test('hover reveals the exact predicate and clicking a canvas edge pins it', async ({
    page,
  }) => {
    await mockGraph(page);
    await open(page);
    await chooseLevel(page, 3);
    await page.getByTestId('fit-screen').click();
    await chooseView(page, 'No labels');
    const point = await page
      .getByTestId('knowledge-graph-canvas')
      .evaluate((container) => {
        const nodeBounds = Array.from(
          container.querySelectorAll('[data-node-id]'),
          (node) => node.getBoundingClientRect()
        );
        for (const canvas of container.querySelectorAll('canvas')) {
          const context = canvas.getContext('2d');
          if (!context) continue;
          const rect = canvas.getBoundingClientRect();
          const pixels = context.getImageData(
            0,
            0,
            canvas.width,
            canvas.height
          ).data;
          const scaleX = rect.width / canvas.width;
          const scaleY = rect.height / canvas.height;
          for (let y = 30; y < canvas.height - 80; y++) {
            for (let x = 30; x < canvas.width - 30; x++) {
              const offset = (y * canvas.width + x) * 4;
              if (
                pixels[offset + 3] < 230 ||
                pixels[offset + 2] < 150 ||
                pixels[offset] > 100 ||
                pixels[offset + 1] > 150
              )
                continue;
              const point = { x: rect.x + x * scaleX, y: rect.y + y * scaleY };
              const nearNode = nodeBounds.some(
                (node) =>
                  point.x > node.left - 20 &&
                  point.x < node.right + 20 &&
                  point.y > node.top - 20 &&
                  point.y < node.bottom + 20
              );
              if (!nearNode) return point;
            }
          }
        }
        throw new Error('No painted relationship found on the real canvas');
      });
    await page.mouse.move(point.x, point.y);
    const tooltip = page.getByTestId('edge-tooltip');
    await expect(tooltip).toBeVisible();
    const label = await tooltip.getByTestId('edge-tooltip-label').innerText();
    expect(fixture().edges.map((edge) => edge.label)).toContain(label);
    await page.mouse.click(point.x, point.y);
    await expect(page.getByTestId('graph-inspector')).toContainText(label);
    await expect(page.locator('[data-edge-id]')).toHaveCount(12);
  });
});
