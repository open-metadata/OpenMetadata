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
 * playwright/e2e/Features/KnowledgeGraph.spec.ts: a table's Knowledge Graph
 * tab on the real G6 canvas — full screen, levels, Find and the inspector,
 * hover and click on painted edges, stale and failed refreshes, dense and
 * wide graphs, the view controls, the ontology view and the exports. The
 * graph is served the way /rdf/graph/explore answers; what the RDF store
 * projects and returns is RdfGraphExploreIT's job.
 */
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test } from 'vitest';
import { cdp, page, userEvent } from 'vitest/browser';
import {
  DataType,
  LabelType,
  State,
  TagSource,
} from '../../../generated/entity/data/table';
import { worker } from '../msw';
import { suiteTimeout } from '../timeouts';
import {
  canvas,
  chooseLevel,
  chooseView,
  downloadRelationships,
  edges,
  fixture,
  GraphData,
  nodePosition,
  nodes,
  openGraph,
  paintedPixels,
  responseFor,
  ROOT,
  ROOT_FQN,
  serveExport,
  serveGraph,
  serveTableColumns,
} from './knowledgeGraph';

/** Chromium's DevTools session (typed by the Playwright provider). */
type DevTools = { send: (method: string, params: object) => Promise<unknown> };
const devTools = () => cdp() as unknown as DevTools;

const VIEWPORT = { width: 1440, height: 900 };

const open = async (graph?: GraphData) => {
  serveTableColumns();
  const requests = serveGraph(graph);
  await openGraph();

  return requests;
};

const node = (label: string) => page.getByTestId(`node-${label}`);
// Each node card mounts in its own React root that commits on its own
// schedule, after the draw resolves and after its neighbours: assert on the
// cards through expect.poll or expect.element, never a one-off read.
const groups = () => document.querySelectorAll('.kg-node-group').length;
const levelRings = () =>
  page.getByTestId('graph-level-rings').element().querySelectorAll('rect')
    .length;
const focus = (testId: string) =>
  (
    page.getByTestId(testId).getByRole('button').element() as HTMLElement
  ).focus();

describe('A table’s Knowledge Graph', suiteTimeout(180_000), () => {
  afterEach(async () => {
    document.documentElement.style.zoom = '';
    await page.viewport(VIEWPORT.width, VIEWPORT.height);
  });

  test('full screen fills the viewport, and Escape leaves it keeping the same canvas', async () => {
    await open();
    const fullscreen = () =>
      document
        .querySelector('.full-screen-knowledge-graph')
        ?.getBoundingClientRect()
        .toJSON();
    const viewport = {
      x: 0,
      y: 0,
      width: window.innerWidth,
      height: window.innerHeight,
    };

    await expect.poll(fullscreen).toMatchObject(viewport);
    await expect
      .poll(
        () =>
          page
            .getByTestId('knowledge-graph-container')
            .element()
            .getBoundingClientRect().y
      )
      .toBeLessThan(32);
    await expect.element(page.getByTestId('graph-footer')).toBeInViewport();

    canvas()
      .element()
      .querySelectorAll('canvas')
      .forEach((element) => element.setAttribute('data-retained', 'true'));
    const replaced = () =>
      canvas().element().querySelectorAll('canvas:not([data-retained])').length;

    (page.getByTestId('exit-full-screen').element() as HTMLElement).focus();
    await userEvent.keyboard('{Escape}');

    await expect.poll(fullscreen).toBeUndefined();
    await expect.element(page.getByTestId('full-screen')).toHaveFocus();
    expect(replaced()).toBe(0);

    await userEvent.keyboard('{Enter}');

    await expect.poll(fullscreen).toMatchObject(viewport);

    await chooseView('All labels');

    await expect.poll(fullscreen).toMatchObject(viewport);
    expect(replaced()).toBe(0);
  });

  test('the level menu is keyboard operable; levels 1 and 2 share one depth-1 fetch and 3 asks for depth 2', async () => {
    const requests = await open();

    await expect
      .element(page.getByTestId('level-chooser'))
      .toHaveTextContent('2 · Direct');

    const before = requests.length;
    focus('level-chooser');
    await userEvent.keyboard('{Enter}');

    await expect
      .poll(() => page.getByRole('listbox').getByRole('option').elements())
      .toHaveLength(3);

    await userEvent.keyboard('{Home}');
    await userEvent.keyboard('{Enter}');

    await expect
      .element(page.getByTestId('level-chooser'))
      .toHaveTextContent('1 ·');
    // Level 1: the entity with its owners, containers and governance.
    await expect.poll(nodes).toBe(4);
    await expect.poll(edges).toBe(4);

    for (const label of ['Orders', 'Steward', 'Finance']) {
      await expect.element(node(label)).toBeVisible();
    }

    await expect.element(node('Customers')).not.toBeInTheDocument();
    await expect.element(node('Revenue')).not.toBeInTheDocument();
    await expect.poll(levelRings).toBe(0);
    expect(requests).toHaveLength(before);

    await chooseLevel(2);

    await expect.element(node('Customers')).toBeVisible();
    await expect.element(node('Revenue')).toBeVisible();
    await expect.poll(levelRings).toBe(1);
    expect(requests).toHaveLength(before);

    await chooseLevel(3);

    await expect
      .poll(() => requests.at(-1)?.searchParams.get('depth'))
      .toBe('2');
    await expect
      .element(node('Extended table'))
      .toHaveAttribute('data-level', '3');

    await userEvent.click(page.getByTestId('graph-view-menu'));
    (
      page
        .getByRole('checkbox', { name: 'Show level bands' })
        .element() as HTMLElement
    ).focus();
    await userEvent.keyboard(' ');
    await userEvent.keyboard('{Escape}');

    await expect
      .poll(
        () =>
          page
            .getByTestId('graph-level-rings')
            .element()
            .querySelectorAll('text').length
      )
      .toBe(0);
  });

  test('Find and the keyboard inspector show each directed relationship of a node', async () => {
    await open();
    await chooseLevel(3);

    await userEvent.fill(
      page.getByRole('combobox', { name: 'Find in graph' }),
      'Orders'
    );
    await userEvent.click(
      page.getByRole('option', { name: 'Orders', exact: true })
    );

    await expect.element(node('Orders')).toHaveFocus();

    await userEvent.keyboard('{Enter}');
    const inspector = page.getByTestId('graph-inspector');

    await expect.element(inspector.getByRole('heading')).toHaveFocus();

    // Each row reads subject, predicate, object; the arrows are aria-hidden.
    for (const label of [
      'Orders Belongs to Sales schema',
      'Sales schema Contains Orders',
      'Orders Custom predicate Sales schema',
    ]) {
      await expect
        .element(inspector.getByRole('button', { name: label, exact: true }))
        .toBeVisible();
    }

    await userEvent.click(
      inspector.getByRole('button', {
        name: 'Orders Custom predicate Sales schema',
        exact: true,
      })
    );

    await expect.element(inspector).toHaveTextContent('Custom predicate');
    await expect
      .element(inspector.getByRole('link', { name: 'Orders', exact: true }))
      .toHaveAttribute('href', expect.stringMatching(/\/table\//));
    await expect.poll(edges).toBe(12);

    await userEvent.click(
      inspector.getByRole('button', { name: 'Close', exact: true })
    );

    await expect.element(inspector).not.toBeInTheDocument();
  });

  test('hovering a painted edge names its exact predicate', async () => {
    await open();
    await chooseLevel(3);
    await userEvent.click(page.getByTestId('fit-screen'));
    await chooseView('No labels');

    await expect.poll(nodes).toBe(fixture().nodes.length);

    // A blue-ish opaque pixel away from every node is on an edge.
    const container = canvas().element();
    const findEdge = () => {
      const nodeBounds = Array.from(
        container.querySelectorAll('[data-node-id]'),
        (element) => element.getBoundingClientRect()
      );
      const area = container.getBoundingClientRect();
      for (const element of container.querySelectorAll('canvas')) {
        const context = element.getContext('2d');
        if (!context) {
          continue;
        }
        const rect = element.getBoundingClientRect();
        const pixels = context.getImageData(
          0,
          0,
          element.width,
          element.height
        ).data;
        const scaleX = rect.width / element.width;
        const scaleY = rect.height / element.height;
        for (let y = 30; y < element.height - 80; y++) {
          for (let x = 30; x < element.width - 30; x++) {
            const offset = (y * element.width + x) * 4;
            if (
              pixels[offset + 3] < 230 ||
              pixels[offset + 2] < 150 ||
              pixels[offset] > 100 ||
              pixels[offset + 1] > 150
            ) {
              continue;
            }
            const point = { x: rect.x + x * scaleX, y: rect.y + y * scaleY };
            const nearNode = nodeBounds.some(
              (bounds) =>
                point.x > bounds.left - 20 &&
                point.x < bounds.right + 20 &&
                point.y > bounds.top - 20 &&
                point.y < bounds.bottom + 20
            );
            if (!nearNode) {
              return { x: point.x - area.x, y: point.y - area.y };
            }
          }
        }
      }

      return undefined;
    };

    // The canvas paints after the draw settles; wait for an edge to be on it.
    await expect.poll(findEdge).toBeDefined();

    await userEvent.hover(canvas(), { position: findEdge() });
    const tooltip = page.getByTestId('edge-tooltip');

    await expect.element(tooltip).toBeVisible();
    await expect
      .poll(() => page.getByTestId('edge-tooltip-label').element().textContent)
      .toBeOneOf(fixture().edges.map((edge) => edge.label));
    await expect.poll(edges).toBe(12);
  });

  test('a stale response is ignored, and a failed refresh keeps the graph and can be retried', async () => {
    let held: ((graph: GraphData) => void) | undefined;
    let fail = false;
    let hold = false;
    serveTableColumns();
    worker.use(
      http.get('/api/v1/rdf/graph/explore', async ({ request }) => {
        const url = new URL(request.url);
        if (hold && url.searchParams.get('depth') === '2') {
          return HttpResponse.json(
            await new Promise<GraphData>((resolve) => {
              held = resolve;
            })
          );
        }

        return fail
          ? HttpResponse.json({ message: 'Unavailable' }, { status: 503 })
          : HttpResponse.json(responseFor(url));
      })
    );
    await openGraph();
    await chooseLevel(2);
    hold = true;

    await userEvent.click(
      page.getByTestId('level-chooser').getByRole('button')
    );
    await userEvent.click(page.getByTestId('graph-level-3'));

    await expect.poll(() => Boolean(held)).toBe(true);
    await expect
      .element(page.getByTestId('graph-status'))
      .toHaveTextContent('Updating');
    await expect.poll(() => node('Orders').elements()).toHaveLength(1);

    await chooseLevel(1);

    await expect.poll(nodes).toBe(4);

    held?.(
      responseFor(
        new URL(
          `/api/v1/rdf/graph/explore?entityId=${ROOT}&depth=2`,
          location.href
        )
      )
    );

    await expect
      .element(page.getByTestId('graph-status'))
      .toHaveTextContent('4 entities');
    await expect.poll(nodes).toBe(4);

    fail = true;
    await userEvent.click(page.getByTestId('refresh'));

    await expect
      .element(page.getByRole('alert'))
      .toHaveTextContent('Could not load');
    await expect.poll(() => node('Orders').elements()).toHaveLength(1);
    await expect.element(page.getByTestId('level-chooser')).toBeVisible();

    fail = false;
    await userEvent.click(
      page.getByRole('button', { name: 'Retry', exact: true })
    );

    await expect.element(page.getByRole('alert')).not.toBeInTheDocument();
  });

  test('a dense graph keeps every returned entity and says it is partial', async () => {
    await open(fixture(true));
    await chooseLevel(3);
    await chooseView('Every entity');

    await expect.poll(nodes).toBe(200);
    await expect.poll(edges).toBe(396);
    await expect
      .element(page.getByTestId('graph-partial'))
      .toHaveTextContent('Partial graph');
    await expect
      .element(page.getByTestId('graph-status'))
      .toHaveTextContent('200 entities · 396 relationships');

    await userEvent.fill(
      page.getByRole('combobox', { name: 'Find in graph' }),
      'Extended asset 191'
    );
    await userEvent.click(
      page.getByRole('option', { name: 'Extended asset 191', exact: true })
    );

    await expect.element(node('Extended asset 191')).toHaveFocus();
    await expect.poll(paintedPixels).toBeGreaterThan(100);

    await chooseView('Hierarchical');

    await expect
      .poll(
        () =>
          page
            .getByTestId('graph-level-rings')
            .element()
            .querySelectorAll('ellipse').length
      )
      .toBe(0);
    await expect.poll(nodes).toBe(200);
  });

  test('a small graph fits around the subject, with the view controls and type scale of the design', async () => {
    await page.viewport(1500, 900);
    await open();
    await chooseLevel(2);
    await userEvent.click(page.getByTestId('fit-screen'));

    const inside = () => {
      const area = canvas().element().getBoundingClientRect();

      return Array.from(document.querySelectorAll('[data-node-id]')).every(
        (element) => {
          const rect = element.getBoundingClientRect();

          return (
            rect.left >= area.left &&
            rect.right <= area.right &&
            rect.top >= area.top &&
            rect.bottom <= area.bottom
          );
        }
      );
    };

    await expect.poll(inside).toBe(true);

    // How far the subject sits from the centre of the canvas, on either axis.
    const offCentre = () => {
      const area = canvas().element().getBoundingClientRect();
      const root = nodePosition('Orders');

      return Math.max(
        Math.abs(root.x - area.width / 2),
        Math.abs(root.y - area.height / 2)
      );
    };

    await expect.poll(offCentre).toBeLessThan(2);
    await expect
      .element(node('Revenue').getByTestId('type-tag'))
      .toHaveTextContent('Concept');
    await expect
      .element(node('Orders').getByTestId('label'))
      .toHaveStyle({ fontSize: '16px' });
    await expect
      .poll(() => getComputedStyle(node('Orders').element()).fontFamily)
      .toMatch(/Inter/);
    await expect
      .element(page.getByTestId('graph-status'))
      .not.toHaveTextContent('Level 2');
    await expect
      .element(page.getByTestId('knowledge-graph-export'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByRole('tab', { name: 'Ontology', exact: true }))
      .toBeVisible();

    await userEvent.click(page.getByTestId('graph-view-menu'));

    await expect
      .element(
        page
          .getByTestId('graph-view-settings')
          .getByRole('heading', { name: 'View', exact: true })
      )
      .toHaveStyle({ fontSize: '14px' });
    await expect
      .element(page.getByTestId('graph-layout-chooser'))
      .toHaveTextContent('Connection lanes');
    await expect
      .element(page.getByTestId('graph-label-chooser'))
      .toHaveTextContent('Auto labels');
    await expect
      .poll(() => page.getByRole('menuitemcheckbox').elements())
      .toHaveLength(0);
    await expect
      .element(page.getByTestId('knowledge-graph-export'))
      .toBeVisible();
  });

  test('a narrow viewport at 200% zoom, in dark mode with reduced motion, keeps the controls usable', async () => {
    await page.viewport(1000, 1000);
    await devTools().send('Emulation.setEmulatedMedia', {
      features: [
        { name: 'prefers-reduced-motion', value: 'reduce' },
        { name: 'prefers-color-scheme', value: 'dark' },
      ],
    });
    localStorage.setItem('ui-theme', 'dark');
    try {
      await open();

      await expect.element(page.getByTestId('exit-full-screen')).toBeVisible();

      document.documentElement.style.zoom = '2';
      const toolbar = page.getByTestId('knowledge-graph-controls').element();

      await expect
        .poll(() => toolbar.scrollWidth <= toolbar.clientWidth + 1)
        .toBe(true);
      await expect
        .poll(
          () =>
            page
              .getByTestId('knowledge-graph-container')
              .element()
              .getBoundingClientRect().right <=
            window.innerWidth + 1
        )
        .toBe(true);

      for (const id of [
        'graph-mode-chooser',
        'level-chooser',
        'graph-view-menu',
      ]) {
        await expect.element(page.getByTestId(id)).toBeVisible();
      }

      focus('level-chooser');
      await userEvent.keyboard('{Enter}');

      await expect
        .poll(() => page.getByRole('listbox').getByRole('option').elements())
        .toHaveLength(3);

      await userEvent.keyboard('{Escape}');
      (page.getByTestId('graph-view-menu').element() as HTMLElement).focus();
      await userEvent.keyboard('{Enter}');
      focus('graph-label-chooser');
      await userEvent.keyboard('{Enter}');
      await userEvent.keyboard('{End}');

      await expect
        .element(page.getByRole('option', { name: 'No labels', exact: true }))
        .toHaveFocus();

      await userEvent.keyboard('{Enter}');
      await userEvent.keyboard('{Escape}');

      await expect
        .element(node('Orders'))
        .toHaveStyle({ transitionDuration: '0s' });

      const container = page.getByTestId('knowledge-graph-container').element();

      await expect
        .poll(
          () =>
            canvas().element().getBoundingClientRect().bottom <=
            container.getBoundingClientRect().bottom
        )
        .toBe(true);

      // The claim is that the node is reachable; scrolling to it is how.
      node('Orders').element().scrollIntoView({ block: 'center' });

      await expect.element(node('Orders')).toBeInViewport();
    } finally {
      await devTools().send('Emulation.setEmulatedMedia', { features: [] });
    }
  });

  test('level 1 exports its entity profile as a root-only Turtle, JSON-LD and CSV', async () => {
    const graphRequests = await open();
    const exports = serveExport('root');
    await chooseLevel(1);

    await expect.poll(nodes).toBe(4);

    for (const [name, format] of [
      ['SKOS / Turtle', 'turtle'],
      ['JSON-LD', 'jsonld'],
    ]) {
      const before = exports.length;
      await userEvent.click(page.getByTestId('graph-view-menu'));
      await userEvent.click(page.getByTestId('knowledge-graph-export'));
      await userEvent.click(
        page.getByRole('menuitemradio', { name, exact: true })
      );

      await expect
        .element(page.getByRole('menuitemradio', { name: 'PNG', exact: true }))
        .not.toBeInTheDocument();

      focus('graph-layout-chooser');
      await userEvent.keyboard('{Escape}');

      await expect.poll(() => exports.length).toBe(before + 1);
      expect(exports.at(-1)?.searchParams.get('format')).toBe(format);
      expect(exports.at(-1)?.searchParams.get('depth')).toBe('0');
    }

    expect(await downloadRelationships()).toEqual([
      ['subject', 'predicate', 'object', 'family', 'iri'],
      ['Orders', 'Belongs to', 'Sales schema', 'structure', 'belongsTo'],
      ['Sales schema', 'Contains', 'Orders', 'structure', 'contains'],
      ['Orders', 'Owned by', 'Steward', 'ownership', 'ownedBy'],
      ['Orders', 'Has domain', 'Finance', 'governance', 'hasDomain'],
    ]);
    expect(graphRequests.length).toBeGreaterThan(0);
  });

  test('the ontology view explores a glossary term’s relations and exports only that term', async () => {
    const graph = fixture();
    graph.nodes.push({
      id: 'account',
      label: 'Account',
      type: 'glossaryTerm',
      fullyQualifiedName: 'Business.Account',
    });
    graph.edges.push(
      {
        from: 'direct',
        to: 'account',
        label: 'Mapped to',
        relationType: 'mappedTo',
      },
      {
        from: 'term',
        to: 'account',
        label: 'Owns',
        relationType: 'https://business.example/owns',
      },
      {
        from: 'account',
        to: 'term',
        label: 'Serves',
        relationType: 'https://business.example/serves',
      }
    );
    const requests = await open(graph);
    const exports = serveExport('concept');
    await chooseLevel(3);
    await chooseView('Ontology');

    await expect
      .poll(() =>
        requests
          .filter(
            (url) => url.searchParams.get('entityType') === 'glossaryTerm'
          )
          .map((url) => url.searchParams.get('entityId'))
      )
      .toContain('account');
    await expect.element(node('Account')).toHaveAttribute('data-level', '1');
    await expect
      .element(page.getByTestId('graph-mode'))
      .toHaveTextContent('Ontology');

    await userEvent.click(page.getByTestId('graph-open-relationships'));
    const details = page.getByTestId('graph-details');
    const serves = details.getByRole('row').filter({ hasText: 'Serves' });

    await expect.element(serves).toBeVisible();

    (serves.element() as HTMLElement).focus();
    await userEvent.keyboard('{Enter}');
    const inspector = page.getByTestId('graph-inspector');

    await expect
      .element(inspector.getByRole('heading'))
      .toHaveTextContent('Serves');
    await expect
      .element(inspector)
      .toHaveTextContent('https://business.example/serves');
    await expect
      .element(inspector.getByRole('link', { name: 'Account', exact: true }))
      .toHaveAttribute('href', expect.stringMatching(/Business.Account/));
    await expect
      .element(inspector)
      .not.toHaveTextContent('Derived relationship');

    await userEvent.click(
      inspector.getByRole('button', { name: 'Close', exact: true })
    );
    await userEvent.click(
      details.getByRole('button', { name: 'Close', exact: true })
    );
    await chooseLevel(1);

    // Level 1 shows the mapped assets; neighbouring terms wait for level 2.
    await expect.poll(nodes).toBe(2);
    await expect.poll(edges).toBe(1);
    await expect.element(node('Customers')).toBeVisible();
    await expect.element(node('Revenue')).not.toBeInTheDocument();

    await userEvent.click(page.getByTestId('graph-view-menu'));
    await userEvent.click(page.getByTestId('knowledge-graph-export'));
    await userEvent.click(
      page.getByRole('menuitemradio', { name: 'JSON-LD', exact: true })
    );

    await expect.poll(() => exports.length).toBe(1);
    expect(exports[0].searchParams.get('entityId')).toBe('account');
    expect(exports[0].searchParams.get('depth')).toBe('0');
  });

  test('300 columns stay reachable through groups, Find, the searchable lists and the gaps', async () => {
    await page.viewport(1680, 1080);
    const graph = fixture();
    for (const [type, relationType, label] of [
      ['tag', 'hasTag', 'Has tag'],
      ['user', 'followedBy', 'Followed by'],
      ['query', 'referencedBy', 'Referenced by'],
    ]) {
      for (let index = 0; index < 3; index++) {
        const id = `${type}-${index}`;
        graph.nodes.push({ id, type, label: `${type} ${index}` });
        graph.edges.push({ from: ROOT, to: id, label, relationType });
      }
    }
    graph.nodes.push(
      { id: 'tier', type: 'tag', label: 'Tier 1' },
      { id: 'certification', type: 'certification', label: 'Gold' }
    );
    graph.edges.push(
      { from: ROOT, to: 'tier', label: 'Has tier', relationType: 'hasTier' },
      {
        from: ROOT,
        to: 'certification',
        label: 'Certified as',
        relationType: 'certifiedAs',
      }
    );
    const columns = Array.from({ length: 300 }, (_, index) => {
      const name = `column_${String(index).padStart(3, '0')}`;

      return {
        name,
        dataType: DataType.Varchar,
        fullyQualifiedName: `${ROOT_FQN}.${name}`,
        tags:
          index === 0
            ? [
                {
                  tagFQN: 'Business.Revenue',
                  source: TagSource.Glossary,
                  name: 'Revenue',
                  labelType: LabelType.Manual,
                  state: State.Confirmed,
                },
                {
                  tagFQN: 'PII.Sensitive',
                  source: TagSource.Classification,
                  name: 'Sensitive',
                  labelType: LabelType.Manual,
                  state: State.Confirmed,
                },
              ]
            : [],
      };
    });
    columns.forEach((column, index) => {
      graph.nodes.push({
        id: `column-${index}`,
        label: column.fullyQualifiedName,
        fullyQualifiedName: column.fullyQualifiedName,
        type: 'column',
      });
      graph.edges.push({
        from: ROOT,
        to: `column-${index}`,
        label: 'Has column',
        relationType: 'hasColumn',
      });
    });
    graph.edges.push({
      from: 'column-0',
      to: 'term',
      label: 'Has glossary term',
      relationType: 'hasGlossaryTerm',
    });
    serveTableColumns(columns);
    serveGraph(graph);
    await openGraph();
    await chooseLevel(3);

    await expect.poll(nodes).toBe(14);
    await expect.poll(edges).toBe(324);
    await expect
      .element(page.getByTestId('graph-open-columns'))
      .toHaveTextContent('300');
    await expect.poll(groups).toBe(4);
    await expect.poll(() => node('Tier 1').elements()).toHaveLength(1);
    await expect.poll(() => node('Gold').elements()).toHaveLength(1);
    await expect
      .element(page.getByTestId('graph-entity-header'))
      .not.toBeInTheDocument();
    await expect
      .element(page.getByText('column_002', { exact: true }))
      .toBeVisible();

    const group = page
      .getByCSS('.kg-node-group')
      .filter({ has: node('column') });
    await userEvent.click(
      group.getByRole('button', { name: 'Expand group', exact: true })
    );

    await expect.poll(nodes).toBe(20);
    await expect
      .element(
        group.getByRole('button', { name: 'Collapse group', exact: true })
      )
      .toBeVisible();

    const inspector = page.getByTestId('graph-inspector');

    await expect.element(inspector).toHaveTextContent('Has column');
    // The inspector docks to the canvas's top right corner.
    await expect
      .poll(() => {
        const area = canvas().element().getBoundingClientRect();
        const panel = inspector.element().getBoundingClientRect();

        return Math.max(
          Math.abs(area.y - panel.y),
          Math.abs(area.x + area.width - panel.x)
        );
      })
      .toBeLessThan(2);
    await expect.element(page.getByTestId('graph-footer')).toBeInViewport();

    await userEvent.click(
      inspector.getByRole('button', { name: 'View in list', exact: true })
    );
    const details = page.getByTestId('graph-details');

    await expect
      .element(details)
      .toHaveTextContent('300 results in this scope');

    await userEvent.click(
      details.getByRole('button', { name: 'Close', exact: true })
    );
    await userEvent.click(
      inspector.getByRole('button', {
        name: 'Orders Has column column_000',
        exact: true,
      })
    );

    await expect
      .element(inspector.getByTestId('relationship-predicate'))
      .toHaveTextContent('hasColumn');
    await expect
      .element(inspector.getByRole('link', { name: 'Orders', exact: true }))
      .toBeVisible();

    await userEvent.click(
      inspector.getByRole('button', { name: 'Close', exact: true })
    );
    await userEvent.click(page.getByTestId('graph-collapse-groups'));

    await expect.poll(nodes).toBe(14);

    const exported = await downloadRelationships();

    expect(exported).toHaveLength(325);
    expect(exported).toContainEqual([
      'Orders',
      'Has column',
      'column_299',
      'structure',
      'hasColumn',
    ]);

    await userEvent.click(page.getByTestId('graph-open-columns'));
    const firstColumn = details
      .getByRole('row')
      .filter({ hasText: 'column_000' });

    await expect.element(firstColumn).toHaveTextContent('Revenue');
    await expect.element(firstColumn).toHaveTextContent('Sensitive');

    await userEvent.click(
      details.getByRole('button', { name: /Show 40 more/ })
    );

    await expect
      .element(details.getByRole('row').filter({ hasText: 'column_040' }))
      .toBeVisible();

    await userEvent.fill(
      details.getByRole('textbox', { name: 'Search', exact: true }),
      'column_299'
    );

    await expect
      .element(details.getByRole('row').filter({ hasText: 'column_299' }))
      .toBeVisible();

    await userEvent.click(
      details.getByRole('tab', { name: 'Relationships', exact: true })
    );
    await userEvent.fill(
      details.getByRole('textbox', { name: 'Search', exact: true }),
      'column_299'
    );
    const relationship = details
      .getByRole('row')
      .filter({ hasText: 'Has column' });

    await expect.element(relationship).toBeVisible();

    await userEvent.click(relationship);

    await expect.element(inspector).toHaveTextContent('Has column');
    await expect.element(inspector).toHaveTextContent('column_299');
    await expect.element(page.getByTestId('level-chooser')).toBeInViewport();
    await expect.element(inspector.getByRole('heading')).toBeInViewport();

    await userEvent.click(
      inspector.getByRole('button', { name: 'Close', exact: true })
    );
    await userEvent.click(
      details.getByRole('tab', { name: 'Gaps', exact: true })
    );

    await expect
      .poll(() => details.getByRole('row').elements().length)
      .toBeGreaterThan(0);

    await userEvent.click(
      details.getByRole('button', { name: 'Close', exact: true })
    );

    await expect
      .element(page.getByTestId('level-chooser'))
      .toHaveTextContent('3 · Extended');

    await userEvent.fill(
      page.getByRole('combobox', { name: 'Find in graph' }),
      'column_299'
    );
    await userEvent.click(
      page.getByRole('option', { name: 'column_299', exact: true })
    );

    await expect.element(node('column_299')).toHaveFocus();
    await expect.element(node('column_299')).toBeInViewport();
    await expect
      .element(
        inspector.getByRole('link', { name: 'Open asset page', exact: true })
      )
      .toHaveAttribute('href', expect.stringMatching(/\/table\//));
    await expect.poll(nodes).toBe(20);
    await expect.poll(edges).toBe(324);

    await userEvent.click(page.getByTestId('graph-collapse-groups'));

    await expect.poll(nodes).toBe(14);
    await expect.element(node('column')).toBeInViewport();
    await expect.element(inspector).toHaveTextContent('column_299');

    await userEvent.click(canvas(), { position: { x: 10, y: 10 } });

    expect(window.getSelection()?.toString()).toBe('');
  });

  test('every repeated predicate is bundled: business terms, tags, owners of different kinds and mixed downstream assets', async () => {
    await page.viewport(1680, 1080);
    const graph = fixture();
    for (let index = 0; index < 5; index++) {
      const id = `concept-${index}`;
      graph.nodes.push({ id, label: `Concept ${index}`, type: 'glossaryTerm' });
      // The same business term arrives twice, as a glossary term and as a tag.
      graph.edges.push(
        {
          from: ROOT,
          to: id,
          label: 'Has glossary term',
          relationType: 'hasGlossaryTerm',
        },
        { from: ROOT, to: id, label: 'Has tag', relationType: 'hasTag' }
      );
    }
    graph.nodes.push(
      { id: 'tag-person', label: 'Person', type: 'tag' },
      { id: 'tag-channels', label: 'Channels', type: 'tag' },
      { id: 'tier', label: 'Tier 4', type: 'tag' },
      { id: 'finance-team', label: 'Finance team', type: 'team' },
      { id: 'pere', label: 'Pere Miquel Brull', type: 'user' },
      {
        id: 'model-accounts',
        label: 'AccountsModel',
        type: 'dashboardDataModel',
      },
      {
        id: 'model-sales',
        label: 'sales_datamart',
        type: 'dashboardDataModel',
      },
      { id: 'view', label: 'new_view', type: 'table' },
      { id: 'watcher', label: 'Watcher', type: 'user' },
      { id: 'mention', label: 'Fix the schema', type: 'task' }
    );
    graph.edges.push(
      ...['tag-person', 'tag-channels', 'tier'].map((to) => ({
        from: ROOT,
        to,
        label: 'Has tag',
        relationType: 'hasTag',
      })),
      { from: ROOT, to: 'tier', label: 'Has tier', relationType: 'hasTier' },
      ...['finance-team', 'pere'].map((from) => ({
        from,
        to: ROOT,
        label: 'Owns',
        relationType: 'owns',
      })),
      ...['model-accounts', 'model-sales', 'view'].map((to) => ({
        from: ROOT,
        to,
        label: 'Downstream',
        relationType: 'downstream',
      })),
      // A follow returned from both ends, and a task mention: neither is
      // ownership or business meaning.
      {
        from: ROOT,
        to: 'watcher',
        label: 'Has follower',
        relationType: 'hasFollower',
      },
      { from: 'watcher', to: ROOT, label: 'Follows', relationType: 'follows' },
      {
        from: ROOT,
        to: 'mention',
        label: 'Mentioned in',
        relationType: 'mentionedIn',
      }
    );
    await open(graph);
    const bundle = (name: string) =>
      page.getByCSS('.kg-node-group').filter({ hasText: name });

    await expect.poll(groups).toBe(4);

    for (const name of ['Glossary Terms', 'Tags', 'People', 'Data Assets']) {
      await expect.poll(() => bundle(name).elements()).toHaveLength(1);
    }

    await expect.element(bundle('People')).toHaveTextContent('Finance team');
    await expect
      .element(bundle('People'))
      .toHaveTextContent('Pere Miquel Brull');
    // Tier is a distinguished tag and keeps its own card.
    await expect.poll(() => node('Tier 4').elements()).toHaveLength(1);
    await expect.poll(nodes).toBe(12);
    await expect.poll(edges).toBe(33);
    await expect
      .element(page.getByTestId('graph-footer'))
      .toHaveTextContent('8 individual · 14 bundled into 4 groups');

    // A follow from both ends counts once, in one family; a task mention is
    // activity, not business meaning.
    await userEvent.click(page.getByTestId('knowledge-graph-legend-toggle'));

    await expect
      .element(page.getByTestId('legend-count-ownership'))
      .toHaveTextContent(/^3$/);
    await expect
      .element(page.getByTestId('legend-count-other'))
      .toHaveTextContent(/^5$/);
    await expect
      .element(page.getByTestId('legend-count-ontology'))
      .toHaveTextContent(/^7$/);

    await userEvent.keyboard('{Escape}');

    await expect
      .element(page.getByTestId('knowledge-graph-legend-items'))
      .not.toBeInTheDocument();

    const inspector = page.getByTestId('graph-inspector');
    const selectBundle = (name: string) =>
      userEvent.click(
        page.getByRole('button', { name: new RegExp(`^${name},`) })
      );
    await selectBundle('Glossary Terms');

    await expect
      .element(inspector.getByRole('heading'))
      .toHaveTextContent('Has glossary term');
    await expect
      .element(inspector)
      .toHaveTextContent('Grouped · 6 relationships');
    await expect
      .element(inspector.getByTestId('relationship-predicate'))
      .toHaveTextContent('hasGlossaryTerm');
    await expect
      .element(inspector.getByTestId('group-relationship-summary'))
      .toHaveTextContent('Orders → Has glossary term → 6 Glossary Terms');

    await userEvent.click(
      inspector.getByRole('button', { name: 'Close', exact: true })
    );
    await selectBundle('People');

    await expect
      .element(inspector.getByTestId('group-relationship-summary'))
      .toHaveTextContent('2 People → Owns → Orders');
    await expect
      .element(inspector.getByTestId('relationship-predicate'))
      .toHaveTextContent('owns');
    await expect
      .element(
        inspector.getByRole('button', { name: 'Finance team Owns Orders' })
      )
      .toBeVisible();
    await expect
      .element(
        inspector.getByRole('button', { name: 'Pere Miquel Brull Owns Orders' })
      )
      .toBeVisible();

    await userEvent.click(
      inspector.getByRole('button', {
        name: 'Expand all 2 in graph',
        exact: true,
      })
    );

    await expect.element(node('Finance team')).toBeVisible();
    await expect.element(node('Pere Miquel Brull')).toBeVisible();

    await userEvent.click(page.getByTestId('graph-collapse-groups'));

    await expect.poll(nodes).toBe(12);

    // Bundles are a view over the returned statements, never a filter on them.
    const exported = await downloadRelationships();

    expect(exported).toHaveLength(34);

    for (const row of [
      [
        'Orders',
        'Has glossary term',
        'Concept 4',
        'ontology',
        'hasGlossaryTerm',
      ],
      ['Orders', 'Has tag', 'Concept 4', 'governance', 'hasTag'],
      ['Finance team', 'Owns', 'Orders', 'ownership', 'owns'],
      ['Watcher', 'Follows', 'Orders', 'other', 'follows'],
    ]) {
      expect(exported).toContainEqual(row);
    }
  });
});
