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
 * A table's Knowledge Graph tab, served the way RdfResource#exploreEntityGraph
 * answers: the subject, every node within `depth` hops of it, the edges
 * between them, narrowed by `entityTypes` / `relationshipTypes`.
 */
import { http, HttpResponse } from 'msw';
import { parse } from 'papaparse';
import { ReactNode } from 'react';
import { expect } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Column } from '../../../generated/entity/data/table';
import { useApplicationConfig } from '../../../hooks/useApplicationConfig';
import { entityConfig, servePickers } from '../entity-matrix/entityMatrix';
import { serveEntity } from '../fixtures/entityPage';
import { ADMIN, servePersona } from '../fixtures/personas';
import { makeTable, TABLE_FQN } from '../fixtures/table';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled } from '../timeouts';

export interface GraphData {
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

const TABLE = entityConfig('Table');

// The Table page's entity (TABLE.make()).
export const ROOT = makeTable().id;
export const ROOT_FQN = TABLE_FQN;

/**
 * Orders with its schema, a downstream table, an owner, a domain, a glossary
 * term and a test suite; `dense` adds 192 tables under the schema.
 */
export const fixture = (dense = false): GraphData => {
  const nodes: GraphData['nodes'] = [
    {
      id: ROOT,
      label: 'Orders',
      type: 'table',
      fullyQualifiedName: ROOT_FQN,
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
      from: ROOT,
      to: 'schema',
      label: 'Belongs to',
      relationType: 'belongsTo',
    },
    { from: 'schema', to: ROOT, label: 'Contains', relationType: 'contains' },
    {
      from: ROOT,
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
      from: ROOT,
      to: 'direct',
      label: 'Downstream',
      relationType: 'downstream',
    },
    { from: 'direct', to: ROOT, label: 'Upstream', relationType: 'upstream' },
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
    { from: ROOT, to: 'owner', label: 'Owned by', relationType: 'ownedBy' },
    {
      from: ROOT,
      to: 'domain',
      label: 'Has domain',
      relationType: 'hasDomain',
    },
    {
      from: ROOT,
      to: 'term',
      label: 'Has glossary term',
      relationType: 'hasGlossaryTerm',
    },
    {
      from: ROOT,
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
      edges.push(
        { from: 'schema', to: id, label: 'Contains', relationType: 'contains' },
        {
          from: 'direct',
          to: id,
          label: 'Downstream',
          relationType: 'downstream',
        }
      );
    }
  }
  const count = <T,>(items: T[], key: (item: T) => string) =>
    [...new Set(items.map(key))].map((id) => ({
      id,
      label: id,
      count: items.filter((item) => key(item) === id).length,
    }));

  return {
    nodes,
    edges,
    filterOptions: {
      entityTypes: count(nodes, (node) => node.type),
      relationshipTypes: count(edges, (edge) => edge.relationType ?? ''),
    },
    truncated: dense,
  };
};

/** What the explore endpoint returns for `url` over `graph`. */
export const responseFor = (url: URL, graph = fixture()): GraphData => {
  const root = url.searchParams.get('entityId') ?? ROOT;
  const depth = Number(url.searchParams.get('depth'));
  const included = new Set([root]);
  for (let distance = 0; distance < depth; distance++) {
    const current = new Set(included);
    graph.edges.forEach((edge) => {
      if (current.has(edge.from)) {
        included.add(edge.to);
      }
      if (current.has(edge.to)) {
        included.add(edge.from);
      }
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
      (!predicates || predicates.includes(edge.relationType ?? ''))
  );

  return { ...graph, nodes, edges };
};

/** Serves `/rdf/graph/explore` over `graph`; returns each request's URL. */
export const serveGraph = (graph = fixture()) => {
  const requests: URL[] = [];
  worker.use(
    http.get('/api/v1/rdf/graph/explore', ({ request }) => {
      const url = new URL(request.url);
      requests.push(url);

      return HttpResponse.json(responseFor(url, graph));
    })
  );

  return requests;
};

/** Serves `/rdf/graph/explore/export`; returns each request's URL. */
export const serveExport = (body: string) => {
  const requests: URL[] = [];
  worker.use(
    http.get('/api/v1/rdf/graph/explore/export', ({ request }) => {
      requests.push(new URL(request.url));

      return new HttpResponse(body, {
        headers: { 'Content-Type': 'text/plain' },
      });
    })
  );

  return requests;
};

/** The table's columns, by id, as the graph's column list pages them. */
export const serveTableColumns = (columns: Column[] = []) =>
  worker.use(
    http.get('/api/v1/tables/:id/columns', ({ request }) => {
      const params = new URL(request.url).searchParams;
      const offset = Number(params.get('offset') ?? 0);
      const limit = Number(params.get('limit') ?? 50);

      return HttpResponse.json({
        data: columns.slice(offset, offset + limit),
        paging: { total: columns.length },
      });
    })
  );

/** Loads the system config as the app shell does, so RDF is on when it says so. */
const ApplicationConfig = ({ children }: { children: ReactNode }) => {
  useApplicationConfig();

  return children;
};

export const canvas = () => page.getByTestId('knowledge-graph-canvas');

/** Opens the table's Knowledge Graph tab in full screen and waits for the graph. */
export const openGraph = async () => {
  worker.use(
    http.get('/api/v1/system/config/rdf', () =>
      HttpResponse.json({ basePath: '/', rdfEnabled: true })
    )
  );
  // As mountEntityPage, but full screen hides the header it waits for.
  servePickers();
  const server = serveEntity(TABLE.endpoint, TABLE.make(), {
    ...ADMIN.user,
    type: 'user',
  });
  servePersona(ADMIN, () => server.current());
  TABLE.serveExtras(server);
  await renderApp(`${TABLE.url}/knowledge_graph?fullscreen=true`, ADMIN.user, {
    wrap: (app) => <ApplicationConfig>{app}</ApplicationConfig>,
  });

  await expect
    .element(canvas(), { timeout: scaled(60_000) })
    .toHaveAttribute('data-ready', 'true');
  await expect.element(canvas()).toHaveAttribute('aria-busy', 'false');
};

/** Nodes and edges the graph exposes to assistive tech, one per drawn item. */
export const nodes = () => document.querySelectorAll('[data-node-id]').length;
export const edges = () => document.querySelectorAll('[data-edge-id]').length;

/** Closes an open listbox or menu with Escape from a control that is still focused. */
const escapeFrom = async (testId: string) => {
  (
    page.getByTestId(testId).getByRole('button').element() as HTMLElement
  ).focus();
  await userEvent.keyboard('{Escape}');
};

export const chooseLevel = async (level: number) => {
  await userEvent.click(page.getByTestId('level-chooser').getByRole('button'));
  await userEvent.click(page.getByTestId(`graph-level-${level}`));

  await expect
    .element(page.getByTestId('level-chooser'))
    .toHaveTextContent(new RegExp(`${level} ·`));
};

const CHOOSERS: Record<string, string> = {
  Concentric: 'graph-layout-chooser',
  Hierarchical: 'graph-layout-chooser',
  'Connection lanes': 'graph-layout-chooser',
  'Every entity': 'graph-presentation-chooser',
  Balanced: 'graph-presentation-chooser',
};

/** Picks a layout, presentation or label mode in the View menu, then closes it. */
export const chooseView = async (name: string) => {
  if (name === 'Ontology' || name === 'Knowledge Graph') {
    await userEvent.click(page.getByRole('tab', { name, exact: true }));

    return;
  }
  await userEvent.click(page.getByTestId('graph-view-menu'));
  const chooser = CHOOSERS[name] ?? 'graph-label-chooser';
  await userEvent.click(page.getByTestId(chooser).getByRole('button'));
  await userEvent.click(page.getByRole('option', { name, exact: true }));

  await expect.element(page.getByRole('listbox')).not.toBeInTheDocument();

  await escapeFrom(chooser);

  await expect
    .element(page.getByTestId('graph-view-settings'))
    .not.toBeInTheDocument();
};

/** Records the files the page saves, keeping the browser from saving them. */
export const recordDownloads = () => {
  const files: Array<{ name: string; blob: Blob }> = [];
  const blobs = new Map<string, Blob>();
  const create = URL.createObjectURL;
  URL.createObjectURL = (object: Blob | MediaSource) => {
    const url = create.call(URL, object);
    if (object instanceof Blob) {
      blobs.set(url, object);
    }

    return url;
  };
  const onClick = (event: MouseEvent) => {
    const anchor = event.target;
    if (anchor instanceof HTMLAnchorElement && anchor.download) {
      files.push({
        name: anchor.download,
        blob: blobs.get(anchor.href) ?? new Blob(),
      });
      event.preventDefault();
    }
  };
  document.addEventListener('click', onClick, true);

  return {
    files,
    stop: () => {
      URL.createObjectURL = create;
      document.removeEventListener('click', onClick, true);
    },
  };
};

/** Exports the relationships as CSV from the View menu and returns its rows. */
export const downloadRelationships = async () => {
  const downloads = recordDownloads();
  try {
    await userEvent.click(page.getByTestId('graph-view-menu'));
    await userEvent.click(page.getByTestId('knowledge-graph-export'));
    await userEvent.click(
      page.getByRole('menuitemradio', { name: 'CSV', exact: true })
    );

    await expect.poll(() => downloads.files).toHaveLength(1);

    const [{ name, blob }] = downloads.files;

    expect(name).toBe('knowledge-graph-relationships.csv');

    await escapeFrom('graph-layout-chooser');

    return parse<string[]>((await blob.text()).replace(/^\uFEFF/, ''), {
      skipEmptyLines: true,
    }).data;
  } finally {
    downloads.stop();
  }
};

/** Opaque pixels G6 has painted on the graph's canvases. */
export const paintedPixels = () => {
  let count = 0;
  for (const element of canvas().element().querySelectorAll('canvas')) {
    const context = (element as HTMLCanvasElement).getContext('2d');
    if (!context) {
      throw new Error('Expected a real G6 canvas');
    }
    const pixels = context.getImageData(
      0,
      0,
      element.width,
      element.height
    ).data;
    for (let i = 3; i < pixels.length; i += 4) {
      if (pixels[i] > 0) {
        count++;
      }
    }
  }

  return count;
};

/** A node's centre relative to the canvas, and its width. */
export const nodePosition = (label: string) => {
  const node = page.getByTestId(`node-${label}`).element();
  const box = (
    node.closest('.knowledge-graph-custom-node') ?? node
  ).getBoundingClientRect();
  const area = canvas().element().getBoundingClientRect();

  return {
    x: box.x + box.width / 2 - area.x,
    y: box.y + box.height / 2 - area.y,
    width: box.width,
  };
};
