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
 * The global lineage settings: the Preferences › Lineage page
 * (`/settings/preferences/lineageConfig`) and what its saved settings do to an
 * entity's Lineage tab (depths, layer, pipeline view mode, architecture
 * layers), with the canvas's expand and collapse handles and its time filter.
 * Replaces the browser half of LineageSettings.spec.ts. The app reads the
 * settings once it signs in (useAppConfigurations), so the lineage tests mount
 * the app with that hook, the way AppContainer does.
 */
import { http, HttpResponse } from 'msw';
import { ReactNode } from 'react';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { LineageDirection } from '../../../generated/api/lineage/lineageDirection';
import { ArchitectureLayer } from '../../../generated/configuration/lineageSettings';
import { useAppConfigurations } from '../../../hooks/useAppConfigurations';
import {
  edgeBetween,
  LineageDoc,
  lineageTable,
  LINEAGE_ROOT,
  serveLineage,
  ServeLineageSpec,
} from '../fixtures/lineage';
import { serveSearch } from '../fixtures/search';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { currentUrl } from '../renderWithApp';
import { closeToastsAfterEach, renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';
import { chooseOption } from './platformSettings';
import { serveSetting } from './settingsModal';

closeToastsAfterEach();

/** What the server stores, with the settings the page's form does not edit. */
const STORED_LAYERS: ArchitectureLayer[] = [
  { name: 'bronze', fqnPatterns: ['pw.*'] },
];

const STORED = {
  upstreamDepth: 2,
  downstreamDepth: 2,
  lineageLayer: 'EntityLineage',
  pipelineViewMode: 'Node',
  graphPerformanceConfig: {
    cacheTTLSeconds: 600,
    maxNodesPerLayer: 50,
  },
  architectureLayers: STORED_LAYERS,
};

const CONFIG_URL = '/settings/preferences/lineageConfig';

const openConfigPage = async () => {
  // Each stored layer has a tag picker, which searches the tags on open.
  serveSearch({ tag: [] });
  await renderWithToasts(CONFIG_URL);

  await expect
    .element(page.getByTestId('field-upstream'), { timeout: scaled(30_000) })
    .toBeVisible();
};

const fillField = (testId: string, value: string) =>
  userEvent.fill(page.getByTestId(testId), value);

const save = () => userEvent.click(page.getByTestId('save-button'));

const savedToast = () => page.getByText('Lineage Config updated successfully');

describe('Preferences › Lineage', suiteTimeout(120_000), () => {
  test('saving keeps the stored settings the form does not edit', async () => {
    const settings = serveSetting('lineageSettings', STORED);
    await openConfigPage();

    await fillField('field-upstream', '3');
    await save();

    await expect.element(savedToast()).toBeVisible();

    expect(settings.puts).toEqual([
      {
        config_type: 'lineageSettings',
        config_value: { ...STORED, upstreamDepth: 3 },
      },
    ]);
  });

  test('a negative depth is refused, and depths of 0 save', async () => {
    const settings = serveSetting('lineageSettings', STORED);
    await openConfigPage();

    await fillField('field-upstream', '-1');
    await fillField('field-downstream', '-1');
    await save();

    await expect
      .element(page.getByText('Upstream Depth size cannot be less than 0'))
      .toBeVisible();
    await expect
      .element(page.getByText('Downstream Depth size cannot be less than 0'))
      .toBeVisible();

    expect(settings.puts).toEqual([]);

    await fillField('field-upstream', '0');
    await fillField('field-downstream', '0');
    await save();

    await expect.element(savedToast()).toBeVisible();

    expect(settings.puts).toHaveLength(1);
    expect(settings.puts[0].config_value).toMatchObject({
      upstreamDepth: 0,
      downstreamDepth: 0,
    });
  });

  test('the pipeline view mode and layer save with the depths', async () => {
    const settings = serveSetting('lineageSettings', STORED);
    await openConfigPage();

    await chooseOption('field-pipeline-view-mode', 'Edge');
    await chooseOption('field-lineage-layer', 'Column Level Lineage');
    await save();

    await expect.element(savedToast()).toBeVisible();

    expect(settings.puts[0].config_value).toEqual({
      ...STORED,
      pipelineViewMode: 'Edge',
      lineageLayer: 'ColumnLevelLineage',
    });
  });
});

/** Loads the app-wide settings, as AppContainer does around the router. */
const AppConfigurations = ({ children }: { children: ReactNode }) => {
  useAppConfigurations();

  return <>{children}</>;
};

const ROOT: LineageDoc = {
  id: LINEAGE_ROOT.id,
  type: 'table',
  name: LINEAGE_ROOT.name,
  fullyQualifiedName: LINEAGE_ROOT.fullyQualifiedName ?? '',
  columns: [],
};

const lineageUrl = `/table/${encodeURIComponent(
  ROOT.fullyQualifiedName
)}/lineage`;

// A node only offers to expand upstream when its search doc lists lineage.
const UP_1 = {
  ...lineageTable(1, 'orders_up_1'),
  upstreamLineage: [{ fromEntity: 'orders_up_2' }],
} as LineageDoc;
const UP_2 = lineageTable(2, 'orders_up_2');
const DOWN_1 = lineageTable(3, 'orders_down_1', {
  tags: [{ tagFQN: 'PII.Sensitive' }],
});
const DOWN_2 = lineageTable(4, 'orders_down_2');
const PIPELINE: LineageDoc = {
  id: '00000000-0000-4000-8000-000000000199',
  type: 'pipeline',
  name: 'orders_etl',
  displayName: 'orders_etl',
  fullyQualifiedName: 'pw_airflow.orders_etl',
};

const TWO_DEEP: ServeLineageSpec = {
  upstream: [
    { doc: UP_1, depth: 1 },
    { doc: UP_2, depth: 2 },
  ],
  downstream: [
    { doc: DOWN_1, depth: 1 },
    { doc: DOWN_2, depth: 2 },
  ],
  edges: [
    edgeBetween(UP_2, UP_1),
    edgeBetween(UP_1, ROOT),
    edgeBetween(ROOT, DOWN_1),
    edgeBetween(DOWN_1, DOWN_2),
  ],
};

const node = (doc: LineageDoc) =>
  page.getByTestId(`lineage-node-${doc.fullyQualifiedName}`);

const openLineage = async (
  settings: Partial<typeof STORED>,
  spec: ServeLineageSpec = TWO_DEEP
) => {
  serveSetting('lineageSettings', { ...STORED, ...settings });
  const calls = serveLineage({ root: ROOT, ...spec });
  await renderWithToasts(lineageUrl, undefined, {
    wrap: (app) => <AppConfigurations>{app}</AppConfigurations>,
  });

  await expect.element(node(ROOT), { timeout: scaled(60_000) }).toBeVisible();

  return calls;
};

/** The last request the canvas made, as `upstreamDepth`/`downstreamDepth`. */
const lastDepths = (calls: ReturnType<typeof serveLineage>) => {
  const params = calls.canvas[calls.canvas.length - 1]?.searchParams;

  return [params?.get('upstreamDepth'), params?.get('downstreamDepth')];
};

const expandHandle = (doc: LineageDoc, side: 'left' | 'right') =>
  node(doc).getByCSS(
    `.lineage-node-handle-expand-all.react-flow__handle-${side}`
  );

/** Hovers a node, which shows its handles, then the handle itself. */
const hover = async (
  doc: LineageDoc,
  handle: ReturnType<typeof expandHandle>
) => {
  await userEvent.hover(node(doc));
  await userEvent.hover(handle);
};

const leftOf = (testId: string, handle: ReturnType<typeof expandHandle>) =>
  (handle.getByTestId(testId).element() as HTMLElement).getBoundingClientRect()
    .x;

describe(
  'Lineage tab with the global lineage settings',
  suiteTimeout(240_000),
  () => {
    test('the saved depths and layer decide what the canvas loads', async () => {
      const calls = await openLineage({
        upstreamDepth: 1,
        downstreamDepth: 1,
        lineageLayer: 'ColumnLevelLineage',
      });

      await expect.element(node(UP_1)).toBeVisible();
      await expect.element(node(DOWN_1)).toBeVisible();
      await expect.element(node(UP_2)).not.toBeInTheDocument();
      await expect.element(node(DOWN_2)).not.toBeInTheDocument();

      expect(lastDepths(calls)).toEqual(['1', '1']);

      await userEvent.click(page.getByTestId('lineage-layer-btn'));

      await expect
        .element(page.getByTestId('lineage-layer-column-btn'))
        .toHaveAttribute('data-selected');
    });

    test('depths of 2 load the second layer on both sides', async () => {
      const calls = await openLineage({ upstreamDepth: 2, downstreamDepth: 2 });

      for (const doc of [UP_1, UP_2, DOWN_1, DOWN_2]) {
        await expect.element(node(doc)).toBeVisible();
      }

      expect(lastDepths(calls)).toEqual(['2', '2']);
    });

    test('the expand handles offer expand all on their outer side, expand a layer, and collapse', async () => {
      await openLineage({ upstreamDepth: 1, downstreamDepth: 1 });
      // The minimap sits over the canvas's corner, where a handle can be.
      await userEvent.click(page.getByTestId('toggle-mind-map'));

      await expect
        .element(page.getByTestId('rf__minimap'))
        .not.toBeInTheDocument();

      const downstream = expandHandle(DOWN_1, 'right');
      await hover(DOWN_1, downstream);

      await expect
        .element(downstream.getByTestId('lineage-expand-all-btn'))
        .toBeVisible();

      expect(leftOf('lineage-expand-all-btn', downstream)).toBeGreaterThan(
        leftOf('plus-icon', downstream)
      );

      const upstream = expandHandle(UP_1, 'left');
      await hover(UP_1, upstream);

      await expect
        .element(upstream.getByTestId('lineage-expand-all-btn'))
        .toBeVisible();

      expect(leftOf('lineage-expand-all-btn', upstream)).toBeLessThan(
        leftOf('plus-icon', upstream)
      );

      // Expanding one node asks for one more layer from that node.
      const expanded: URL[] = [];
      worker.use(
        http.get('/api/v1/lineage/getLineage/:direction', ({ request }) => {
          expanded.push(new URL(request.url));

          return HttpResponse.json({
            nodes: {
              [DOWN_1.fullyQualifiedName]: { entity: DOWN_1, nodeDepth: 0 },
              [DOWN_2.fullyQualifiedName]: { entity: DOWN_2, nodeDepth: 1 },
            },
            upstreamEdges: {},
            downstreamEdges: {
              [`${DOWN_1.fullyQualifiedName}-->${DOWN_2.fullyQualifiedName}`]:
                edgeBetween(DOWN_1, DOWN_2),
            },
          });
        })
      );
      // The handles show on hover; the click moves the pointer onto them.
      await userEvent.click(downstream.getByTestId('plus-icon'));

      await expect.element(node(DOWN_2)).toBeVisible();

      expect(expanded).toHaveLength(1);
      expect(expanded[0].pathname).toMatch(LineageDirection.Downstream);
      expect(expanded[0].searchParams.get('fqn')).toBe(
        DOWN_1.fullyQualifiedName
      );
      expect(expanded[0].searchParams.get('downstreamDepth')).toBe('1');

      // Collapsing the root's downstream side hides everything after it.
      await userEvent.hover(node(ROOT));
      await userEvent.click(
        node(ROOT).getByTestId('downstream-collapse-handle')
      );

      await expect.element(node(DOWN_1)).not.toBeInTheDocument();
      await expect.element(node(DOWN_2)).not.toBeInTheDocument();
      await expect.element(node(UP_1)).toBeVisible();
    });

    const pipelineLineage = () =>
      worker.use(
        http.get('/api/v1/lineage/getLineage', () =>
          HttpResponse.json({
            nodes: Object.fromEntries(
              [
                [ROOT, 0],
                [DOWN_1, 1],
                [PIPELINE, 1],
              ].map(([doc, depth]) => [
                (doc as LineageDoc).fullyQualifiedName,
                {
                  entity: {
                    entityType: (doc as LineageDoc).type,
                    ...(doc as LineageDoc),
                  },
                  nodeDepth: depth,
                  paging: {},
                },
              ])
            ),
            upstreamEdges: {},
            downstreamEdges: {
              [`${ROOT.fullyQualifiedName}-->${DOWN_1.fullyQualifiedName}`]:
                edgeBetween(ROOT, DOWN_1, {
                  pipeline: {
                    id: PIPELINE.id,
                    type: 'pipeline',
                    name: PIPELINE.name,
                    displayName: PIPELINE.displayName,
                    fullyQualifiedName: PIPELINE.fullyQualifiedName,
                  },
                }),
            },
          })
        )
      );

    const pipelineLabel = () =>
      page.getByTestId(
        `pipeline-label-${ROOT.fullyQualifiedName}-${DOWN_1.fullyQualifiedName}`
      );

    test('pipeline view mode Edge draws the pipeline on the edge', async () => {
      serveSetting('lineageSettings', { ...STORED, pipelineViewMode: 'Edge' });
      serveLineage({ root: ROOT, downstream: [{ doc: DOWN_1, depth: 1 }] });
      pipelineLineage();
      await renderWithToasts(lineageUrl, undefined, {
        wrap: (app) => <AppConfigurations>{app}</AppConfigurations>,
      });

      await expect
        .element(pipelineLabel(), { timeout: scaled(60_000) })
        .toBeInTheDocument();
    });

    test('pipeline view mode Node draws the pipeline as a node between its ends', async () => {
      serveSetting('lineageSettings', { ...STORED, pipelineViewMode: 'Node' });
      serveLineage({ root: ROOT, downstream: [{ doc: DOWN_1, depth: 1 }] });
      pipelineLineage();
      await renderWithToasts(lineageUrl, undefined, {
        wrap: (app) => <AppConfigurations>{app}</AppConfigurations>,
      });

      await expect
        .element(node(PIPELINE), { timeout: scaled(60_000) })
        .toBeVisible();
      await expect.element(pipelineLabel()).not.toBeInTheDocument();
    });

    test('the architecture layer overlay tags nodes by FQN pattern or by tag', async () => {
      await openLineage(
        {
          upstreamDepth: 1,
          downstreamDepth: 1,
          architectureLayers: [
            { name: 'bronze', fqnPatterns: [ROOT.fullyQualifiedName] },
            { name: 'silver', fqnPatterns: ['pw-no-such-asset.*'] },
            { name: 'gold', tags: ['PII.Sensitive'] },
          ],
        },
        {
          downstream: [
            { doc: DOWN_1, depth: 1 },
            { doc: DOWN_2, depth: 1 },
          ],
        }
      );

      await userEvent.click(page.getByTestId('lineage-layer-btn'));
      const architecture = page.getByTestId('lineage-layer-architecture-btn');
      await userEvent.click(architecture);

      await expect.element(architecture).toHaveAttribute('data-selected');

      await userEvent.keyboard('{Escape}');

      await expect
        .element(node(ROOT).getByTestId('architecture-layer-tag'))
        .toHaveTextContent('bronze');
      await expect
        .element(node(DOWN_1).getByTestId('architecture-layer-tag'))
        .toHaveTextContent('gold');
      // DOWN_2 matches no layer's pattern or tag (silver's pattern matches
      // nothing), so it shows with no tag at all.
      await expect.element(node(DOWN_2)).toBeVisible();
      expect(
        node(DOWN_2).getByTestId('architecture-layer-tag').query()
      ).toBeNull();
    });

    test('group by layer puts each layer in its own column, in layer order', async () => {
      // By depth UP_2 is drawn first and DOWN_2 last. The layers run the other
      // way: bronze is DOWN_2, silver the root, gold UP_2.
      await openLineage({
        upstreamDepth: 2,
        downstreamDepth: 2,
        architectureLayers: [
          { name: 'bronze', fqnPatterns: [DOWN_2.fullyQualifiedName] },
          { name: 'silver', fqnPatterns: [ROOT.fullyQualifiedName] },
          { name: 'gold', fqnPatterns: [UP_2.fullyQualifiedName] },
        ],
      });
      const xOf = (doc: LineageDoc) =>
        (node(doc).element() as HTMLElement).getBoundingClientRect().x;

      await expect.element(node(DOWN_2)).toBeVisible();
      expect(xOf(UP_2)).toBeLessThan(xOf(DOWN_2));
      // The legend and its toggle come with the overlay.
      await expect
        .element(page.getByTestId('architecture-layer-legend'))
        .not.toBeInTheDocument();

      await userEvent.click(page.getByTestId('lineage-layer-btn'));
      await userEvent.click(page.getByTestId('lineage-layer-architecture-btn'));
      await userEvent.keyboard('{Escape}');

      const legend = page.getByTestId('architecture-layer-legend');
      const groupByLayer = legend.getByRole('switch', {
        name: 'Group by layer',
      });

      await expect.element(legend).toHaveTextContent('bronze');
      await expect.element(legend).toHaveTextContent('gold');

      await userEvent.click(legend.getByText('Group by layer'));

      await expect.element(groupByLayer).toBeChecked();
      await expect.poll(() => xOf(DOWN_2) < xOf(ROOT)).toBe(true);
      expect(xOf(ROOT)).toBeLessThan(xOf(UP_2));

      // The edge canvas draws a column for each layer, under the edges.
      const edgeCanvas = () =>
        document.querySelector('.lineage-canvas-container canvas');

      await expect
        .poll(() => edgeCanvas()?.getAttribute('data-architecture-layer-bands'))
        .toBe('bronze,silver,gold');

      // A node with no layer stays without a tag, in its upstream node's column.
      expect(
        node(UP_1).getByTestId('architecture-layer-tag').query()
      ).toBeNull();

      await userEvent.click(legend.getByText('Group by layer'));

      await expect.element(groupByLayer).not.toBeChecked();
      await expect.poll(() => xOf(UP_2) < xOf(DOWN_2)).toBe(true);
      expect(edgeCanvas()?.hasAttribute('data-architecture-layer-bands')).toBe(
        false
      );
    });

    test('the time filter sends its window, and switching views reuses the loaded graph', async () => {
      const calls = await openLineage(
        { upstreamDepth: 1, downstreamDepth: 1 },
        { downstream: [{ doc: DOWN_1, depth: 1 }] }
      );

      await userEvent.click(page.getByTestId('lineage-time-filter'));
      await userEvent.click(
        page.getByRole('menuitemradio', { name: 'Last 7 days' })
      );

      await expect
        .element(page.getByTestId('lineage-time-filter'))
        .toHaveTextContent('Last 7 days');
      await expect
        .poll(() =>
          calls.canvas.some((url) => url.searchParams.has('startTime'))
        )
        .toBe(true);

      const windowed = calls.canvas.find((url) =>
        url.searchParams.has('startTime')
      );

      expect(Number(windowed?.searchParams.get('startTime'))).toBeLessThan(
        Number(windowed?.searchParams.get('endTime'))
      );

      const views = page.getByRole('tabpanel', { name: 'Lineage' });
      await userEvent.click(
        views.getByRole('tab', { name: 'Impact Analysis' })
      );

      await expect.poll(currentUrl).toMatch(/mode=impact_analysis/);

      await networkIdle();
      const canvasRequests = calls.canvas.length;
      await userEvent.click(views.getByRole('tab', { name: 'Lineage' }));

      await expect.poll(currentUrl).not.toMatch(/mode=impact_analysis/);
      await expect.element(node(DOWN_1)).toBeVisible();

      await networkIdle();

      expect(calls.canvas).toHaveLength(canvasRequests);
    });
  }
);
