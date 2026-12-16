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
 * The platform lineage map on /lineage (lenses, search, settings, empty and
 * error states, view-only bands, going up a level at the minimum zoom) and the
 * platform views on an asset's Lineage tab. Replaces
 * playwright/e2e/Pages/Lineage/PlatformLineage.spec.ts and the view-only check
 * of LineageInteraction.spec.ts. Only the network is mocked: each scene is
 * built from the request's lens, band and focus.
 */
import { http, HttpResponse } from 'msw';
import { HelmetProvider } from 'react-helmet-async';
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import AuthenticatedAppRouter from '../../../components/AppRouter/AuthenticatedAppRouter';
import AppSidebar from '../../../components/AppSidebar/AppSidebar.component';
import { DocumentTitleProvider } from '../../../components/common/DocumentTitle/DocumentTitleProvider';
import { EntityExportModalProvider } from '../../../components/Entity/EntityExportModalProvider/EntityExportModalProvider.component';
import { PROGRAMMATIC_ZOOM_SUPPRESSION_MS } from '../../../components/Lineage/LineageMap/LineageMap.component';
import {
  LineageBand,
  LineageLens,
  LineageLevelKind,
  LineageScene,
  LineageSceneNode,
} from '../../../generated/api/lineage/lineageScene';
import { LINEAGE_ROOT, serveLineage } from '../fixtures/lineage';
import { serveSearch } from '../fixtures/search';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp, RenderAppOptions } from '../renderWithApp';
import { scaled } from '../timeouts';

const uidOf = (i: number) =>
  `0f1e0000-0000-4000-8000-${String(i).padStart(12, '0')}`;

const DB_SERVICE = 'pw_mysql';
const DATABASE = {
  id: '0f1e0000-0000-4000-8000-000000000001',
  name: 'pw_db',
  fullyQualifiedName: `${DB_SERVICE}.pw_db`,
};
const SCHEMA_FQN = `${DATABASE.fullyQualifiedName}.pw_schema`;
// A '/' in the name: the URL must carry it encoded, and the scene the raw FQN.
const TABLE_NAME = 'pw-table-with/slash';
const TABLE = {
  id: '0f1e0000-0000-4000-8000-000000000002',
  name: TABLE_NAME,
  displayName: TABLE_NAME,
  fullyQualifiedName: `${SCHEMA_FQN}."${TABLE_NAME}"`,
  columns: [],
  service: { id: uidOf(3), type: 'databaseService', name: DB_SERVICE },
};
const UPSTREAM_FQN = `${SCHEMA_FQN}.pw_upstream`;
const DOMAIN_FQN = 'PW_Domain';

const sceneNode = (
  fqn: string,
  levelKind: LineageLevelKind,
  band: LineageBand,
  entityType: string,
  extra: Partial<LineageSceneNode> = {}
): LineageSceneNode => ({
  id: `${levelKind}:${fqn}`,
  label: fqn.split('.').pop() ?? fqn,
  displayName: fqn.split('.').pop() ?? fqn,
  levelKind,
  band,
  fullyQualifiedName: fqn,
  entityType,
  isExpandable: band === LineageBand.Layer,
  childrenCount: 1,
  ...extra,
});

const edge = (
  from: LineageSceneNode,
  to: LineageSceneNode,
  band: LineageBand
) => ({
  id: `${from.id}->${to.id}`,
  from: from.id,
  to: to.id,
  band,
  weight: 1,
});

/** The scene a request asks for: its lens, band and focus decide the nodes. */
const sceneFor = (params: URLSearchParams): LineageScene => {
  const lens = (params.get('lens') as LineageLens) ?? LineageLens.Service;
  const band = (params.get('band') as LineageBand) ?? LineageBand.Layer;
  const focus = params.get('focusFqn');
  const scene = (nodes: LineageSceneNode[], withEdge = nodes.length > 1) => ({
    lens,
    band,
    focusFqn: focus ?? undefined,
    focusEntityType: params.get('entityType') ?? undefined,
    nodes,
    edges: withEdge ? [edge(nodes[0], nodes[1], band)] : [],
    breadcrumb: [],
    hiddenNodeCount: 0,
    sampled: false,
  });

  if (focus === TABLE.fullyQualifiedName) {
    return scene([
      sceneNode(UPSTREAM_FQN, LineageLevelKind.Table, band, 'table'),
      sceneNode(
        TABLE.fullyQualifiedName,
        LineageLevelKind.Table,
        band,
        'table',
        { isFocus: true }
      ),
    ]);
  }
  if (focus === DATABASE.fullyQualifiedName) {
    return scene([
      sceneNode(SCHEMA_FQN, LineageLevelKind.Schema, band, 'databaseSchema'),
    ]);
  }
  if (lens === LineageLens.Domain) {
    return focus
      ? scene([sceneNode(focus, LineageLevelKind.Domain, band, 'domain')])
      : scene([
          sceneNode(DOMAIN_FQN, LineageLevelKind.Domain, band, 'domain'),
          sceneNode('PW_Domain_2', LineageLevelKind.Domain, band, 'domain'),
        ]);
  }
  if (lens === LineageLens.DataProduct) {
    return scene([
      sceneNode(
        'PW_Domain.pw_dp',
        LineageLevelKind.DataProduct,
        band,
        'dataProduct'
      ),
    ]);
  }
  if (band === LineageBand.Asset) {
    return scene([
      sceneNode(UPSTREAM_FQN, LineageLevelKind.Table, band, 'table'),
      sceneNode(
        `${SCHEMA_FQN}.pw_downstream`,
        LineageLevelKind.Table,
        band,
        'table'
      ),
    ]);
  }

  return scene([
    sceneNode(DB_SERVICE, LineageLevelKind.Service, band, 'databaseService'),
    sceneNode(
      'pw_snowflake',
      LineageLevelKind.Service,
      band,
      'databaseService'
    ),
  ]);
};

/**
 * Answers /lineage/scene with `sceneFor`, unless `respond` answers first.
 * Returns every request's params, the map's adjacent-band prefetch included.
 */
const serveScenes = (
  respond: (params: URLSearchParams) => Response | LineageScene | void = () =>
    undefined
) => {
  const scenes: URLSearchParams[] = [];
  worker.use(
    http.get('/api/v1/lineage/scene', ({ request }) => {
      const params = new URL(request.url).searchParams;
      scenes.push(params);
      const answer = respond(params);

      if (answer instanceof Response) {
        return answer;
      }

      return HttpResponse.json(answer ?? sceneFor(params));
    })
  );

  return scenes;
};

/** The opened entity's own lineage, which the page also loads behind the map. */
const serveEntityLineage = () =>
  worker.use(
    http.get('/api/v1/lineage/getLineage', () =>
      HttpResponse.json({ nodes: {}, upstreamEdges: {}, downstreamEdges: {} })
    )
  );

const serveDomain = () => {
  serveEntityLineage();
  worker.use(
    http.get('/api/v1/domains/name/:fqn', () =>
      HttpResponse.json({
        id: uidOf(9),
        name: DOMAIN_FQN,
        fullyQualifiedName: DOMAIN_FQN,
      })
    )
  );
};

const sceneFailure = () =>
  HttpResponse.json({ message: 'Scene unavailable' }, { status: 500 });

const node = (fqn: string) => page.getByTestId(`lineage-node-${fqn}`);
const heading = () =>
  page.getByTestId('page-header-container').getByTestId('heading');
const location = () => page.getByTestId('__location');
const placeholder = () => page.getByTestId('empty-placeholder');

// AppRoot and AuthenticatedApp provide these; renderApp mounts below them.
const WITH_PROVIDERS: RenderAppOptions = {
  wrap: (app) => (
    <HelmetProvider>
      <DocumentTitleProvider>
        <EntityExportModalProvider>{app}</EntityExportModalProvider>
      </DocumentTitleProvider>
    </HelmetProvider>
  ),
};

const openMap = async (
  url = '/lineage',
  first = `lineage-node-${DB_SERVICE}`
) => {
  await renderApp(url, undefined, WITH_PROVIDERS);

  await expect
    .element(page.getByTestId(first), { timeout: scaled(60_000) })
    .toBeVisible();
};

const pickLens = async (lens: LineageLens) => {
  await userEvent.click(page.getByTestId('lineage-layer-btn'));
  await userEvent.click(page.getByTestId(`lineage-layer-lens-${lens}`));
};

const asked = (scenes: URLSearchParams[], name: string, value: string) =>
  scenes.some((params) => params.get(name) === value);

beforeEach(() => {
  // The map's introduction, which a first visit opens over the canvas.
  document.cookie = 'lineageMapsOnboardingSeen=true; path=/';
});

afterEach(() => {
  vi.restoreAllMocks();
  document.cookie = 'lineageMapsOnboardingSeen=; path=/; max-age=0';
});

describe('Platform lineage page', () => {
  test(
    'opens on the Service lens, exports a PNG, and switches to Domain and Data Product',
    async () => {
      const scenes = serveScenes();
      const downloads: string[] = [];
      vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(
        function (this: HTMLAnchorElement) {
          downloads.push(this.download);
        }
      );
      await openMap();

      expect(scenes[0].get('lens')).toBe(LineageLens.Service);
      await expect.element(heading()).toHaveTextContent('Service Lineage');

      await userEvent.click(page.getByTestId('export-button'));
      const modal = page.getByTestId('export-entity-modal');

      await expect
        .element(modal.getByTestId('export-type-select'))
        .toHaveTextContent('PNG');

      await userEvent.click(modal.getByTestId('submit-button'));

      await expect
        .poll(() => downloads, { timeout: scaled(30_000) })
        .toEqual([expect.stringMatching(/\.png$/)]);

      await pickLens(LineageLens.Domain);

      await expect.element(heading()).toHaveTextContent('Domain Lineage');
      await expect
        .poll(() => asked(scenes, 'lens', LineageLens.Domain))
        .toBe(true);

      await pickLens(LineageLens.DataProduct);

      await expect.element(heading()).toHaveTextContent('Data Product Lineage');
      await expect
        .poll(() => asked(scenes, 'lens', LineageLens.DataProduct))
        .toBe(true);
    },
    scaled(120_000)
  );

  test(
    'search opens a table with a slash in its name, then a database, each in its own scene',
    async () => {
      const scenes = serveScenes();
      // Search documents carry the entity and its type.
      const tableDoc = { ...TABLE, entityType: 'table', type: 'table' };
      const databaseDoc = {
        ...DATABASE,
        entityType: 'database',
        type: 'database',
      };
      const searches = serveSearch({ dataAsset: [tableDoc, databaseDoc] });
      serveEntityLineage();
      // Only the exact FQN answers, so a wrong or double encoding of the
      // slash in the name reaches a 404 instead of the fixture.
      const byFqn =
        (entity: { fullyQualifiedName: string }) =>
        ({ params }: { params: Record<string, unknown> }) =>
          params.fqn === entity.fullyQualifiedName
            ? HttpResponse.json(entity)
            : HttpResponse.json({ code: 404 }, { status: 404 });
      worker.use(
        http.get('/api/v1/tables/name/:fqn', byFqn(TABLE)),
        http.get('/api/v1/databases/name/:fqn', byFqn(DATABASE))
      );
      await openMap();
      const search = page
        .getByTestId('search-entity-select')
        .getByRole('combobox');

      await userEvent.fill(search, TABLE_NAME);

      // Opening the list searches everything; wait for the typed search, or
      // the click races its 800 ms debounce and passes on the opening list.
      await expect
        .poll(() => searches.at(-1)?.get('q'))
        .toContain('slash');
      expect(searches[searches.length - 1].get('deleted')).toBe('false');

      await userEvent.click(
        page.getByTestId(`option-${TABLE.fullyQualifiedName}`)
      );

      await expect
        .element(location())
        .toHaveTextContent(
          `/lineage/table/${encodeURIComponent(TABLE.fullyQualifiedName)}`
        );
      await expect.element(page.getByTestId('lineage-details')).toBeVisible();
      await expect.element(node(TABLE.fullyQualifiedName)).toBeVisible();
      expect(asked(scenes, 'focusFqn', TABLE.fullyQualifiedName)).toBe(true);
      await expect
        .poll(() => document.title)
        .toMatch(new RegExp(`^${TABLE_NAME} Lineage \\|`));

      await userEvent.fill(search, DATABASE.name);
      await expect
        .poll(() => searches.at(-1)?.get('q'))
        .toContain(DATABASE.name);
      await userEvent.click(
        page.getByTestId(`option-${DATABASE.fullyQualifiedName}`)
      );

      await expect
        .element(location())
        .toHaveTextContent(
          `/lineage/database/${encodeURIComponent(DATABASE.fullyQualifiedName)}`
        );
      await expect.element(page.getByTestId('lineage-details')).toBeVisible();
      await expect.element(node(SCHEMA_FQN)).toBeVisible();
      expect(asked(scenes, 'focusFqn', DATABASE.fullyQualifiedName)).toBe(true);
    },
    scaled(120_000)
  );

  test(
    'a depth change in the settings refetches the scene with the new depths',
    async () => {
      const scenes = serveScenes();
      await openMap();
      const atDepth = (depth: string) =>
        scenes.some(
          (params) =>
            params.get('upstreamDepth') === depth &&
            params.get('downstreamDepth') === depth
        );
      const upstream = page.getByTestId('field-upstream');

      await userEvent.click(page.getByTestId('lineage-config'));

      await expect.element(upstream).toBeVisible();

      // An unchanged depth fetches nothing, so move away from the current one.
      const depth =
        (upstream.element() as HTMLInputElement).value === '2' ? '1' : '2';

      expect(atDepth(depth)).toBe(false);

      await userEvent.fill(upstream, depth);
      await userEvent.fill(page.getByTestId('field-downstream'), depth);
      await userEvent.click(
        page
          .getByRole('dialog')
          .getByRole('button', { name: 'Ok', exact: true })
      );

      await expect.poll(() => atDepth(depth)).toBe(true);
      await expect.element(page.getByRole('dialog')).not.toBeInTheDocument();
    },
    scaled(90_000)
  );

  test(
    'an empty scene shows the placeholder inside the canvas, below the toolbar',
    async () => {
      serveScenes((params) => ({ ...sceneFor(params), nodes: [], edges: [] }));
      await renderApp('/lineage', undefined, WITH_PROVIDERS);

      await expect
        .element(placeholder(), { timeout: scaled(60_000) })
        .toHaveTextContent('No lineage data available');

      const canvas = page
        .getByTestId('lineage-container')
        .element()
        .getBoundingClientRect();
      const box = placeholder().element().getBoundingClientRect();

      expect(box.top).toBeGreaterThanOrEqual(canvas.top - 1);
      expect(box.bottom).toBeLessThanOrEqual(canvas.bottom + 1);
      expect(box.width).toBeGreaterThan(canvas.width * 0.9);
    },
    scaled(90_000)
  );

  test(
    'a domain opens as its own card on the Domain lens, and clearing the search returns to all domains',
    async () => {
      const scenes = serveScenes();
      serveDomain();
      await openMap(
        `/lineage/domain/${DOMAIN_FQN}`,
        `lineage-node-${DOMAIN_FQN}`
      );
      const request = scenes.find(
        (params) => params.get('focusFqn') === DOMAIN_FQN
      );

      expect(request?.get('lens')).toBe(LineageLens.Domain);
      expect(request?.get('band')).toBe(LineageBand.Layer);
      await expect.element(heading()).toHaveTextContent('Domain Lineage');

      await userEvent.click(page.getByTestId('clear-lineage-search'));

      await expect
        .element(location())
        .toHaveTextContent(/^\/lineage\?lineageLens=domain$/);
      await expect
        .element(page.getByTestId('clear-lineage-search'))
        .not.toBeInTheDocument();
    },
    scaled(90_000)
  );

  test(
    'switching lens from a domain opens the new lens root, not the domain',
    async () => {
      const scenes = serveScenes();
      serveDomain();
      await openMap(
        `/lineage/domain/${DOMAIN_FQN}`,
        `lineage-node-${DOMAIN_FQN}`
      );

      await pickLens(LineageLens.DataProduct);

      await expect.element(heading()).toHaveTextContent('Data Product Lineage');

      await expect
        .poll(() => asked(scenes, 'lens', LineageLens.DataProduct))
        .toBe(true);

      const request = scenes.find(
        (params) => params.get('lens') === LineageLens.DataProduct
      );

      expect(request?.get('focusFqn')).toBeNull();
      expect(request?.get('band')).toBe(LineageBand.Layer);
      await expect
        .element(page.getByTestId('search-entity-select').getByRole('combobox'))
        .toHaveAttribute('placeholder', 'Search data product to view lineage');
      await expect
        .element(page.getByTestId('clear-lineage-search'))
        .not.toBeInTheDocument();
    },
    scaled(90_000)
  );

  test(
    'a failed scene request offers a reload that refetches',
    async () => {
      const scenes = serveScenes(sceneFailure);
      await renderApp('/lineage', undefined, WITH_PROVIDERS);

      await expect
        .element(placeholder(), { timeout: scaled(60_000) })
        .toHaveTextContent('Something went wrong');

      const before = scenes.length;
      await userEvent.click(
        placeholder().getByRole('button', { name: 'Reload' })
      );

      await expect.poll(() => scenes.length).toBeGreaterThan(before);
    },
    scaled(90_000)
  );

  test(
    'a failed request after a scene is shown replaces it with a reload',
    async () => {
      serveScenes((params) =>
        params.get('lens') === LineageLens.Domain ? sceneFailure() : undefined
      );
      await openMap();

      await pickLens(LineageLens.Domain);

      await expect
        .element(placeholder())
        .toHaveTextContent('Something went wrong');
      await expect
        .element(placeholder().getByRole('button', { name: 'Reload' }))
        .toBeVisible();
      await expect
        .element(page.getByTestId('lineage-map-canvas'))
        .not.toBeInTheDocument();
    },
    scaled(90_000)
  );

  test(
    'a search that matches no entity says so and stays on the platform view',
    async () => {
      serveScenes();
      const searches = serveSearch({ dataAsset: [] });
      await openMap();
      const search = page
        .getByTestId('search-entity-select')
        .getByRole('combobox');
      const term = 'invalid_fqn_does_not_exist_12345';

      await userEvent.fill(search, term);

      await expect
        .poll(() => searches.map((params) => params.get('q')))
        .toContainEqual(expect.stringContaining(term));
      // react-aria draws a list's empty state as its one option.
      await expect
        .element(page.getByRole('option'))
        .toHaveTextContent('No data found');
      await expect.element(location()).toHaveTextContent(/^\/lineage$/);
    },
    scaled(90_000)
  );

  test(
    'the map is view only in every band, and the Data Assets band skips an empty service',
    async () => {
      const EMPTY = 'pw-empty-service';
      const scenes = serveScenes((params) => {
        const scene = sceneFor(params);
        const isRoot =
          params.get('band') === LineageBand.Layer && !params.get('focusFqn');

        return isRoot
          ? {
              ...scene,
              nodes: [
                sceneNode(
                  EMPTY,
                  LineageLevelKind.Service,
                  LineageBand.Layer,
                  'databaseService',
                  { childrenCount: 0, counts: {} }
                ),
                ...scene.nodes,
              ],
            }
          : undefined;
      });
      await openMap();

      await expect.element(node(EMPTY)).toBeVisible();
      // The same admin gets this menu on an asset's Lineage tab (see "the
      // asset Lineage tab offers the node menu…"), so its absence is the map's.
      await expect
        .element(page.getByTestId('lineage-node-menu'))
        .not.toBeInTheDocument();

      await userEvent.click(page.getByTestId('lineage-map-band-ASSET'));

      await expect.element(node(UPSTREAM_FQN)).toBeVisible();

      const asset = scenes.filter(
        (params) => params.get('band') === LineageBand.Asset
      );

      expect(asset.map((params) => params.get('focusFqn'))).not.toContain(
        EMPTY
      );
      await expect
        .element(page.getByTestId('lineage-node-menu'))
        .not.toBeInTheDocument();
      await expect
        .element(page.getByTestId('lineage-column-menu'))
        .not.toBeInTheDocument();
    },
    scaled(90_000)
  );
});

// The map ignores semantic zoom for 1.2 s after it fits a scene, and nothing
// in the DOM marks the end of that window. The clock is faked so the test can
// step past it instead of sleeping; `shouldAdvanceTime` keeps every other
// timer running in real time.
const settleFit = async () => {
  await vi.advanceTimersByTimeAsync(PROGRAMMATIC_ZOOM_SUPPRESSION_MS + 300);
};

const wheel = (target: Element, deltaY: number) => {
  const { left, top, width, height } = target.getBoundingClientRect();
  target.dispatchEvent(
    new WheelEvent('wheel', {
      bubbles: true,
      cancelable: true,
      deltaY,
      clientX: left + width / 2,
      clientY: top + height / 2,
    })
  );
};

const WIDE_SERVICE = 'pw_wide_svc';

/**
 * A service whose databases form a chain far too wide to fit: the Layer scene
 * lands at the minimum zoom, where only the min-zoom gesture leaves it.
 */
const serveWideService = () =>
  serveScenes((params) => {
    if (params.get('focusFqn') !== WIDE_SERVICE) {
      return undefined;
    }
    const nodes = Array.from({ length: 150 }, (_, i) =>
      sceneNode(
        `${WIDE_SERVICE}.pw_wide_${i}`,
        LineageLevelKind.Database,
        LineageBand.Layer,
        'database'
      )
    );

    return {
      ...sceneFor(params),
      nodes,
      edges: nodes
        .slice(1)
        .map((to, i) => edge(nodes[i], to, LineageBand.Layer)),
      breadcrumb: [
        {
          id: 'service-root',
          label: 'service',
          levelKind: LineageLevelKind.Service,
          band: LineageBand.Layer,
        },
        {
          id: `service-${WIDE_SERVICE}`,
          label: WIDE_SERVICE,
          levelKind: LineageLevelKind.Service,
          band: LineageBand.Layer,
          fullyQualifiedName: WIDE_SERVICE,
          entityType: 'databaseService',
        },
      ],
    };
  });

describe('Semantic zoom on the platform lineage map', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'Date'],
      shouldAdvanceTime: true,
    });
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  const openWideService = async () => {
    serveWideService();
    await openMap(
      `/lineage?lineageLens=service&lineageBand=LAYER&lineageFocus=${WIDE_SERVICE}&lineageEntityType=databaseService`,
      `lineage-node-${WIDE_SERVICE}.pw_wide_0`
    );

    await expect
      .element(page.getByTestId('zoom-level'))
      .toHaveTextContent('10%');
    await expect.element(location()).toHaveTextContent(/lineageFocus=/);

    await settleFit();
  };

  test(
    'the zoom-out button at the minimum zoom goes up to the parent level',
    async () => {
      await openWideService();

      await userEvent.click(page.getByTestId('zoom-out'));

      await expect.element(location()).not.toHaveTextContent(/lineageFocus=/);
    },
    scaled(90_000)
  );

  test(
    'a wheel step down over the canvas at the minimum zoom goes up to the parent level',
    async () => {
      await openWideService();

      wheel(document.querySelector('.react-flow__pane') as Element, 100);

      await expect.element(location()).not.toHaveTextContent(/lineageFocus=/);
    },
    scaled(90_000)
  );
});

describe('Platform views on an asset Lineage tab', () => {
  const DOMAIN = {
    id: uidOf(9),
    type: 'domain',
    name: DOMAIN_FQN,
    fullyQualifiedName: DOMAIN_FQN,
  };
  const SERVICE_FQN = LINEAGE_ROOT.service?.fullyQualifiedName ?? '';

  const openTab = async (facets?: Record<string, string[]>) => {
    const calls = serveLineage({ facets });
    worker.use(
      http.get('/api/v1/tables/name/:fqn', () =>
        HttpResponse.json({ ...LINEAGE_ROOT, domains: [DOMAIN] })
      )
    );
    await renderApp(
      `/table/${LINEAGE_ROOT.fullyQualifiedName}/lineage`,
      undefined,
      {
        ...WITH_PROVIDERS,
        // The app's left sidebar, as AppContainer mounts it beside the routes.
        router: (
          <>
            <AppSidebar />
            <AuthenticatedAppRouter />
          </>
        ),
      }
    );

    await expect
      .element(node(LINEAGE_ROOT.fullyQualifiedName ?? ''), {
        timeout: scaled(60_000),
      })
      .toBeVisible();

    return calls;
  };

  const viewButton = (view: 'service' | 'domain') =>
    page.getByTestId(`lineage-layer-${view}-btn`);

  const fetchedFor = (calls: URL[], fqn: string) =>
    calls.some((url) => url.searchParams.get('fqn') === fqn);

  // The positive control for the map's view-only checks: here, as the same
  // admin, the node offers the menu the map never shows.
  test(
    'the asset Lineage tab offers the node menu that the map leaves out',
    async () => {
      await openTab();

      await expect
        .element(
          node(LINEAGE_ROOT.fullyQualifiedName ?? '').getByTestId(
            'lineage-node-menu'
          )
        )
        .toBeVisible();
    },
    scaled(90_000)
  );

  test(
    'the service view draws the service lineage, and picking the domain view replaces it',
    async () => {
      const { canvas } = await openTab();

      await userEvent.click(page.getByTestId('lineage-layer-btn'));

      await expect
        .element(viewButton('service'))
        .not.toHaveAttribute('data-selected');

      await userEvent.click(viewButton('service'));

      await expect.poll(() => fetchedFor(canvas, SERVICE_FQN)).toBe(true);

      await userEvent.keyboard('{Escape}');
      await userEvent.click(page.getByTestId('lineage-layer-btn'));

      await expect
        .element(viewButton('service'))
        .toHaveAttribute('data-selected');
      await expect
        .element(viewButton('domain'))
        .not.toHaveAttribute('data-selected');

      await userEvent.click(viewButton('domain'));

      await expect.poll(() => fetchedFor(canvas, DOMAIN_FQN)).toBe(true);

      await userEvent.keyboard('{Escape}');
      await userEvent.click(page.getByTestId('lineage-layer-btn'));

      await expect
        .element(viewButton('domain'))
        .toHaveAttribute('data-selected');
      await expect
        .element(viewButton('service'))
        .not.toHaveAttribute('data-selected');
    },
    scaled(90_000)
  );

  test(
    'a quick filter set on the Lineage tab does not reach the map',
    async () => {
      const { canvas } = await openTab({
        'service.displayName.keyword': ['pw_mysql'],
      });
      const scenes = serveScenes();

      await userEvent.click(page.getByTestId('filters-button'));
      await userEvent.click(page.getByTestId('search-dropdown-Service'));
      // The options arrive from the aggregation after the menu opens.
      await networkIdle();
      const option = page.getByTestId('drop-down-menu').getByTestId('pw_mysql');

      await expect.element(option).toBeVisible();

      await userEvent.click(option);
      await userEvent.click(page.getByTestId('update-btn'));

      await expect
        .element(page.getByTestId('update-btn'))
        .not.toBeInTheDocument();
      // The filter took on the tab: its own lineage request carries it.
      await expect
        .poll(() => canvas.at(-1)?.searchParams.get('query_filter') ?? '')
        .toContain('service.displayName.keyword');

      // The sidebar's Lineage item: an in-app navigation, so the tab's
      // lineage store survives it.
      await userEvent.click(
        page.getByTestId('left-sidebar').getByTestId('app-bar-item-lineage')
      );

      await expect
        .element(page.getByTestId('lineage-map-canvas'), {
          timeout: scaled(60_000),
        })
        .toBeVisible();
      // The map's own request and its adjacent-band prefetch.
      await expect.poll(() => scenes.length).toBeGreaterThanOrEqual(2);

      expect(
        scenes.map((params) => params.get('query_filter')).filter(Boolean)
      ).toEqual([]);
    },
    scaled(90_000)
  );
});
