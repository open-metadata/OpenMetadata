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
 * playwright/e2e/Features/Glossary/GlossaryRelationsGraph.spec.ts and
 * GlossaryTermRelationsGraph.spec.ts: the Relations Graph tab of a glossary
 * and of a term. The graph publishes what it drew on its container
 * (`data-node-positions`, `data-edges`), which these tests read.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { uid } from '../fixtures/entities';
import { EMPTY_LIST, worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { glossaryOf, serveGlossaryPage, TermNode } from './glossaryPage';

const A = { ...glossaryOf('PW_GA', 91), termCount: 6 };
const B = { ...glossaryOf('PW_GB', 92), termCount: 1 };
const C = { ...glossaryOf('PW_GC', 93), termCount: 2 };

/**
 * Glossary A: A1 relates to A2 (relatedTo) and to C1 in glossary C, and has
 * a child A1Child (itself related to C2) with a grandchild; A2 also relates
 * to A3 by several types; AIso has no relations. B1 in glossary B relates to
 * nothing in A.
 */
const TERMS: TermNode[] = [
  {
    name: 'A1',
    related: [{ fqn: 'PW_GA.A2' }, { fqn: 'PW_GC.C1' }],
    children: [
      {
        name: 'A1Child',
        related: [{ fqn: 'PW_GC.C2' }],
        children: [{ name: 'A1Grand' }],
      },
    ],
  },
  {
    name: 'A2',
    related: [
      { fqn: 'PW_GA.A3', relationType: 'synonym' },
      { fqn: 'PW_GA.A3', relationType: 'broader' },
    ],
  },
  { name: 'A3' },
  { name: 'AIso' },
];

/** Every node the graph drew, by term name (ids → names through the API). */
const drawn = () => {
  const el = document.querySelector<HTMLElement>('.ontology-g6-container');

  return JSON.parse(el?.dataset.nodePositions ?? '{}') as Record<
    string,
    { x: number; y: number }
  >;
};

const edges = () =>
  JSON.parse(
    document.querySelector<HTMLElement>('.ontology-g6-container')?.dataset
      .edges ?? '[]'
  ) as { from: string; to: string; relationType: string }[];

/** serveGlossaryPage ids each glossary's terms in tree order. */
const ids: Record<string, string> = {
  A1: uid('7c2e3fa0', 1),
  A1Child: uid('7c2e3fa0', 2),
  A1Grand: uid('7c2e3fa0', 3),
  A2: uid('7c2e3fa0', 4),
  A3: uid('7c2e3fa0', 5),
  AIso: uid('7c2e3fa0', 6),
  B1: uid('7c2e3fa1', 1),
  C1: uid('7c2e3fa2', 1),
  C2: uid('7c2e3fa2', 2),
};
const nameOf = (id: string) =>
  Object.entries(ids).find(([, v]) => v === id)?.[0] ?? id;

const drawnNames = () => Object.keys(drawn()).map(nameOf).sort();

/** The nodes a graph search matched (the others are dimmed, not removed). */
const highlighted = () =>
  (
    JSON.parse(
      document.querySelector<HTMLElement>('.ontology-g6-container')?.dataset
        .searchHighlightIds ?? '[]'
    ) as string[]
  )
    .map(nameOf)
    .sort();
const edgeTriples = () =>
  edges()
    .map((e) => `${nameOf(e.from)} -${e.relationType}-> ${nameOf(e.to)}`)
    .sort();

const graphEdges = [
  ['A1', 'A2', 'relatedTo'],
  ['A1', 'C1', 'relatedTo'],
  ['A1Child', 'C2', 'relatedTo'],
  ['A1', 'A1Child', 'parentOf'],
  ['A1Child', 'A1Grand', 'parentOf'],
  ['A2', 'A3', 'synonym'],
  ['A2', 'A3', 'broader'],
].map(([from, to, relationType], i) => ({
  id: uid('7c2e3fa4', i + 1),
  from: ids[from],
  to: ids[to],
  relationType,
}));

function graphPage(seeds: string[], after?: string) {
  const edges = graphEdges.filter(
    (edge) => seeds.includes(edge.from) || seeds.includes(edge.to)
  );
  const visible = new Set([
    ...seeds,
    ...edges.flatMap((edge) => [edge.from, edge.to]),
  ]);
  const nodes = [...visible].map((id) => {
    const name = nameOf(id);
    const glossary = name.startsWith('C') ? C : A;

    return {
      id,
      name,
      glossaryId: glossary.id,
      glossaryName: glossary.name,
      fullyQualifiedName: glossary.name + '.' + name,
    };
  });

  return HttpResponse.json({ nodes, edges, paging: { total: 6, after } });
}

const serve = () => {
  serveGlossaryPage([
    { glossary: A, terms: TERMS },
    { glossary: B, terms: [{ name: 'B1' }] },
    { glossary: C, terms: [{ name: 'C1' }, { name: 'C2' }] },
  ]);
  worker.use(
    http.get('/api/v1/glossaryTerms/relationsGraph', () =>
      graphPage(Object.values(ids).slice(0, 6))
    ),
    http.get('/api/v1/glossaryTerms/:id/relationsGraph', ({ params }) =>
      graphPage([String(params.id)])
    ),
    http.get('/api/v1/rdf/status', () => HttpResponse.json({ enabled: false })),
    http.get('/api/v1/metrics', () => HttpResponse.json(EMPTY_LIST))
  );
};

function serveLargeGlossary(total: number) {
  const terms = Array.from({ length: total }, (_, i) => {
    const name = 'Term' + String(i + 1).padStart(5, '0');

    return {
      id: uid('7c2e3fb0', i + 1),
      name,
      fullyQualifiedName: A.name + '.' + name,
      glossaryId: A.id,
      glossaryName: A.name,
    };
  });
  const slice = (start: number, end: number) => {
    const nodes = terms.slice(Math.max(0, start - 1), end + 1);
    const edges = nodes.slice(1).map((node, index) => ({
      id: uid('7c2e3fb1', Math.max(0, start - 1) + index + 1),
      from: nodes[index].id,
      to: node.id,
      relationType: 'relatedTo',
    }));

    return { nodes, edges };
  };
  const requests: string[] = [];
  worker.use(
    http.get('/api/v1/glossaryTerms/relationsGraph', ({ request }) => {
      const params = new URL(request.url).searchParams;
      const start = Number(params.get('after') ?? 0);
      const end = start + Number(params.get('limit'));
      requests.push(String(start));

      return HttpResponse.json({
        ...slice(start, end),
        paging: { total, after: end < total ? String(end) : undefined },
      });
    }),
    http.get('/api/v1/glossaryTerms/search', ({ request }) => {
      const q = new URL(request.url).searchParams.get('q');
      const data = terms.filter((term) => term.name === q);

      return HttpResponse.json({ data, paging: { total: data.length } });
    }),
    http.get('/api/v1/glossaryTerms/:id/relationsGraph', ({ params }) => {
      const index = terms.findIndex((term) => term.id === params.id);

      return HttpResponse.json(slice(index, index + 1));
    })
  );

  return { requests, last: terms[total - 1] };
}

const renderGraphTab = async (url: string) => {
  await renderApp(url);
  const tab = page.getByRole('tab', { name: 'Relations Graph' });

  await expect.element(tab, { timeout: scaled(60_000) }).toBeVisible();

  await userEvent.click(tab);

  // OntologyExplorer is a lazy chunk; cold under coverage it outlasts the default wait.
  await expect
    .element(page.getByTestId('ontology-explorer'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
  await expect
    .poll(() => Object.keys(drawn()).length, { timeout: scaled(20_000) })
    .toBeGreaterThan(0);
};

/** Opens the Relations Graph tab of `url` and waits for its first layout. */
const openGraph = async (url: string, paged = false) => {
  serve();
  if (paged) {
    worker.use(
      http.get('/api/v1/glossaryTerms/relationsGraph', ({ request }) =>
        new URL(request.url).searchParams.get('after') === 'more'
          ? graphPage([ids.AIso])
          : graphPage([ids.A1], 'more')
      )
    );
  }
  await renderGraphTab(url);
};

const search = (text: string) =>
  userEvent.fill(
    page.getByTestId('ontology-graph-search').getByRole('textbox'),
    text
  );

/** Clicks a drawn node where the graph says it is. */
const clickNode = async (name: string) => {
  const container = page.getByCSS('.ontology-g6-container');
  const at = drawn()[ids[name]];
  const box = (container.element() as HTMLElement).getBoundingClientRect();
  await userEvent.click(container, {
    position: { x: at.x - box.left, y: at.y - box.top },
  });
};

describe('A glossary’s Relations Graph', suiteTimeout(200_000), () => {
  test.each([4000, 10000, 15000])(
    'pages a %i-term glossary and finds the last term without loading intermediate pages',
    async (total) => {
      serve();
      const { requests, last } = serveLargeGlossary(total);
      await renderGraphTab('/glossary/PW_GA');

      await expect.poll(() => Object.keys(drawn()).length).toBe(51);
      expect(requests).toEqual(['0']);

      await userEvent.click(page.getByTestId('relations-load-more'));

      await expect.poll(() => Object.keys(drawn()).length).toBe(101);

      await search(last.name);
      const match = page.getByRole('button', { name: last.fullyQualifiedName });

      await expect.element(match).toBeVisible();

      await userEvent.click(match);

      await expect.poll(() => Object.keys(drawn())).toContain(last.id);
      expect(Object.keys(drawn())).toHaveLength(2);
      expect(requests).toEqual(['0', '50']);
    }
  );

  test('routes a dense page off the main thread', async () => {
    const { default: RoutingWorker } = await import(
      '../../../components/OntologyExplorer/utils/relationsGraphRouting.worker?worker'
    );
    const router = new RoutingWorker();
    try {
      const nodes = Array.from({ length: 100 }, (_, i) => ({
        id: String(i),
        width: 100,
        height: 36,
        x: (i % 10) * 300,
        y: Math.floor(i / 10) * 150,
      }));
      const edges = Array.from({ length: 200 }, (_, i) => ({
        id: String(i),
        source: String(i % 100),
        target: String((i + (i < 100 ? 1 : 10)) % 100),
        labelWidth: 80,
        labelHeight: 20,
      }));
      const result = new Promise<Map<string, unknown>>((resolve, reject) => {
        router.onmessage = (event) => resolve(event.data);
        router.onerror = reject;
      });
      router.postMessage({ nodes, edges });

      expect((await result).size).toBe(200);
    } finally {
      router.terminate();
    }
  });

  test('finds an unloaded term on the server and resets the focused view', async () => {
    await openGraph('/glossary/PW_GA', true);
    await search('AIso');
    const result = page.getByRole('button', { name: 'PW_GA.AIso' });

    await expect.element(result).toBeVisible();

    await userEvent.click(result);

    await expect.poll(drawnNames).toEqual(['AIso']);

    await userEvent.click(page.getByRole('button', { name: 'Reset view' }));

    await expect.poll(drawnNames).toContain('A1');
  });

  test('loads the next page on demand and keeps the existing terms', async () => {
    await openGraph('/glossary/PW_GA', true);

    expect(drawnNames()).not.toContain('AIso');

    const position = drawn()[ids.A1];

    await userEvent.click(page.getByTestId('relations-load-more'));

    await expect
      .poll(drawnNames)
      .toEqual(['A1', 'A1Child', 'A2', 'AIso', 'C1']);
    expect(drawn()[ids.A1]).toEqual(position);
  });

  test('expands a term and collapses only its new neighbors', async () => {
    await openGraph('/glossary/PW_GA.A1');
    await clickNode('A2');
    await userEvent.click(page.getByTestId('relations-expand'));

    await expect.poll(drawnNames).toContain('A3');

    await userEvent.click(
      page.getByRole('button', { name: 'Collapse', exact: true })
    );

    await expect.poll(drawnNames).toEqual(['A1', 'A1Child', 'A2', 'C1']);
  });

  test('draws its terms, their related terms in other glossaries, and nothing unrelated', async () => {
    await openGraph(`/glossary/${A.fullyQualifiedName}`);

    await expect
      .poll(drawnNames)
      .toEqual(
        ['A1', 'A1Child', 'A1Grand', 'A2', 'A3', 'AIso', 'C1', 'C2'].sort()
      );
    await expect
      .poll(edgeTriples)
      .toEqual(
        expect.arrayContaining([
          'A1 -relatedTo-> A2',
          'A1 -relatedTo-> C1',
          'A1Child -relatedTo-> C2',
          'A1 -parentOf-> A1Child',
          'A1Child -parentOf-> A1Grand',
        ])
      );

    expect(drawnNames()).not.toContain('B1');
  });

  test('shows the zoom and fit controls but not the global filter toolbar', async () => {
    await openGraph(`/glossary/${A.fullyQualifiedName}`);

    await expect.element(page.getByTestId('fit-view')).toBeVisible();
    await expect.element(page.getByTestId('zoom-in')).toBeVisible();
    await expect.element(page.getByTestId('zoom-out')).toBeVisible();
    await expect
      .element(page.getByTestId('ontology-explorer-header'))
      .not.toBeInTheDocument();
  });

  test('a search highlights the match with its neighbours still drawn, and an unmatched one shows the empty state', async () => {
    await openGraph(`/glossary/${A.fullyQualifiedName}`);
    const all = drawnNames().length;
    await search('A3');

    await expect.poll(highlighted).toEqual(['A3']);

    expect(drawnNames()).toEqual(expect.arrayContaining(['A2', 'A3']));

    await search('__nonexistent_pw_term_xyz__');

    await expect
      .element(page.getByTestId('ontology-graph-search-empty'))
      .toBeVisible();

    await search('');

    await expect
      .element(page.getByTestId('ontology-graph-search-empty'))
      .not.toBeInTheDocument();
    await expect.poll(() => drawnNames().length).toBe(all);
  });

  test('clicking a node opens its summary panel', async () => {
    await openGraph(`/glossary/${A.fullyQualifiedName}`);
    await clickNode('A2');

    await expect
      .element(page.getByTestId('entity-summary-panel-container'))
      .toBeVisible();
  });
});

describe('A term’s Relations Graph', suiteTimeout(200_000), () => {
  test('draws the term, its child, and its related terms in any glossary, and nothing else', async () => {
    await openGraph('/glossary/PW_GA.A1');

    await expect.poll(drawnNames).toEqual(['A1', 'A1Child', 'A2', 'C1']);
    await expect
      .poll(edgeTriples)
      .toEqual([
        'A1 -parentOf-> A1Child',
        'A1 -relatedTo-> A2',
        'A1 -relatedTo-> C1',
      ]);
  });

  test('each relation type to the same term is its own edge', async () => {
    await openGraph('/glossary/PW_GA.A2');

    await expect
      .poll(edgeTriples)
      .toEqual(
        expect.arrayContaining(['A2 -synonym-> A3', 'A2 -broader-> A3'])
      );
  });

  test('a child term shows its parent through a parentOf edge', async () => {
    await openGraph('/glossary/PW_GA.A1.A1Child');

    await expect
      .poll(edgeTriples)
      .toEqual(expect.arrayContaining(['A1 -parentOf-> A1Child']));
    expect(drawnNames()).toContain('A1');
  });

  test('a term with no relations shows only itself', async () => {
    await openGraph('/glossary/PW_GA.AIso');

    await expect.poll(drawnNames).toEqual(['AIso']);

    expect(edges()).toEqual([]);
  });

  test('a search highlights the match with its neighbours still drawn, and an unmatched one shows the empty state', async () => {
    await openGraph('/glossary/PW_GA.A1');
    await search('C1');

    await expect.poll(highlighted).toEqual(['C1']);

    expect(drawnNames()).toEqual(expect.arrayContaining(['A1', 'C1']));

    await search('__nonexistent_pw_term_xyz__');

    await expect
      .element(page.getByTestId('ontology-graph-search-empty'))
      .toBeVisible();
  });

  test('clicking a node opens its summary panel', async () => {
    await openGraph('/glossary/PW_GA.A1');
    await clickNode('A2');

    await expect
      .element(page.getByTestId('entity-summary-panel-container'))
      .toBeVisible();
  });
});
