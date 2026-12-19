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
 * The controls around the lineage canvas on an entity's Lineage tab: zoom,
 * fit to screen, the minimap, fullscreen and the observability layer.
 * Replaces the canvas-control half of LineageControls.spec.ts.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { ZOOM_VALUE } from '../../../../constants/Lineage.constants';
import {
  edgeBetween,
  LineageDoc,
  lineageTable,
  LINEAGE_ROOT,
  serveLineage,
  ServeLineageSpec,
} from '../../../../test/browser/fixtures/lineage';
import { networkIdle } from '../../../../test/browser/network';
import { currentUrl, renderApp } from '../../../../test/browser/renderWithApp';
import { scaled } from '../../../../test/browser/timeouts';

const ROOT: LineageDoc = {
  id: LINEAGE_ROOT.id,
  type: 'table',
  name: LINEAGE_ROOT.name,
  fullyQualifiedName: LINEAGE_ROOT.fullyQualifiedName ?? '',
};
const DOWNSTREAM = lineageTable(31, 'orders_downstream');

const node = (doc: LineageDoc) =>
  page.getByTestId(`lineage-node-${doc.fullyQualifiedName}`);

const zoomPercent = () =>
  Number.parseInt(
    page.getByTestId('zoom-level').element().textContent ?? '',
    10
  );

const openCanvas = async (spec: ServeLineageSpec = {}) => {
  serveLineage({ root: ROOT, ...spec });
  await renderApp(
    `/table/${encodeURIComponent(ROOT.fullyQualifiedName)}/lineage`
  );

  await expect.element(node(ROOT), { timeout: scaled(60_000) }).toBeVisible();
  // The canvas animates to its opening zoom after the nodes show; a zoom read
  // or click before it settles races that animation.
  await expect.poll(zoomPercent).toBe(Math.round(ZOOM_VALUE * 100));
};

const GRAPH: ServeLineageSpec = {
  downstream: [{ doc: DOWNSTREAM, depth: 1 }],
  edges: [edgeBetween(ROOT, DOWNSTREAM)],
};

/**
 * Whether the node is drawn wholly inside the canvas. The canvas renders only
 * the nodes in view, so a node panned out of it is not in the DOM at all.
 */
const insidePane = (doc: LineageDoc) => {
  const element = document.querySelector(
    `.react-flow__node > [data-testid="lineage-node-${doc.fullyQualifiedName}"]`
  );
  const pane = element?.closest('.react-flow')?.getBoundingClientRect();
  const box = element?.getBoundingClientRect();

  return (
    pane !== undefined &&
    box !== undefined &&
    box.left >= pane.left &&
    box.right <= pane.right &&
    box.top >= pane.top &&
    box.bottom <= pane.bottom
  );
};

describe('Lineage canvas controls', () => {
  test(
    'zoom in and zoom out step the zoom level up and down',
    async () => {
      await openCanvas(GRAPH);
      const start = zoomPercent();

      await userEvent.click(page.getByTestId('zoom-in'));

      await expect.poll(zoomPercent).toBeGreaterThan(start);

      const zoomedIn = zoomPercent();
      await userEvent.click(page.getByTestId('zoom-out'));

      await expect.poll(zoomPercent).toBeLessThan(zoomedIn);
    },
    scaled(90_000)
  );

  test(
    'fit to screen brings the zoomed-in root node back into view',
    async () => {
      await openCanvas(GRAPH);

      for (let i = 0; i < 5; i++) {
        await userEvent.click(page.getByTestId('zoom-in'));
      }

      await expect.poll(() => insidePane(DOWNSTREAM)).toBe(false);

      const zoomedIn = zoomPercent();

      await userEvent.click(page.getByTestId('fit-screen'));

      await expect.poll(zoomPercent).not.toBe(zoomedIn);
      await expect.poll(() => insidePane(ROOT)).toBe(true);
      await expect.poll(() => insidePane(DOWNSTREAM)).toBe(true);
    },
    scaled(90_000)
  );

  test(
    'the minimap shows at first and the toggle hides and shows it',
    async () => {
      await openCanvas();
      const minimap = () => document.querySelector('.react-flow__minimap');
      const toggle = page.getByTestId('toggle-mind-map');

      await expect.poll(minimap).not.toBeNull();
      await expect.element(toggle).toHaveAttribute('aria-pressed', 'true');

      await userEvent.click(toggle);

      await expect.poll(minimap).toBeNull();
      await expect.element(toggle).toHaveAttribute('aria-pressed', 'false');

      await userEvent.click(toggle);

      await expect.poll(minimap).not.toBeNull();
    },
    scaled(90_000)
  );

  test(
    'the fullscreen button puts fullscreen in the URL and exit takes it out',
    async () => {
      await openCanvas();

      expect(currentUrl()).not.toContain('fullscreen=true');

      await userEvent.click(
        page.getByRole('button', { name: 'Full Screen View' })
      );

      await expect.poll(currentUrl).toContain('fullscreen=true');

      await userEvent.click(
        page.getByRole('button', { name: 'Exit Full Screen' })
      );

      await expect.poll(currentUrl).not.toContain('fullscreen=true');
      await expect
        .element(page.getByRole('button', { name: 'Full Screen View' }))
        .toBeVisible();
    },
    scaled(90_000)
  );

  test(
    'the observability layer turns on and off from the layer menu',
    async () => {
      await openCanvas();
      const layerMenu = page.getByTestId('lineage-layer-btn');
      const observability = page.getByTestId('lineage-layer-observability-btn');

      await userEvent.click(layerMenu);

      await expect.element(observability).not.toHaveAttribute('data-selected');

      await userEvent.click(observability);
      await userEvent.keyboard('{Escape}');

      await expect.element(observability).not.toBeInTheDocument();

      await userEvent.click(layerMenu);

      await expect.element(observability).toHaveAttribute('data-selected');

      await userEvent.click(observability);
      await userEvent.keyboard('{Escape}');

      await expect.element(observability).not.toBeInTheDocument();

      await userEvent.click(layerMenu);

      await expect.element(observability).not.toHaveAttribute('data-selected');
    },
    scaled(90_000)
  );

  test(
    'an entity with no lineage draws only its own node',
    async () => {
      await openCanvas();
      // Counted once the canvas's requests have settled, so a node drawn from
      // a late response is counted too.
      await networkIdle();

      await expect
        .poll(
          () =>
            document.querySelectorAll(
              '.react-flow__node > [data-testid^="lineage-node-"]'
            ).length
        )
        .toBe(1);
    },
    scaled(90_000)
  );
});
