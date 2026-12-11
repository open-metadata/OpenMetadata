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
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { many } from '../fixtures/entities';
import { closeToasts } from '../session';
import { scaled } from '../timeouts';
import {
  Asset,
  asset,
  openDataProduct,
  PRODUCT,
  TIMEOUT,
} from './dataProductPorts';

// isolate:false shares the toast queue across files: an earlier suite's toast can cover a target.
beforeEach(closeToasts);

const lineageView = () => page.getByTestId('ports-lineage-view');
const portNode = (a: Asset) =>
  page.getByTestId(`port-node-${a.fullyQualifiedName}`);
const controlsVisible = () =>
  lineageView()
    .element()
    .querySelector('.react-flow__controls')
    ?.checkVisibility() ?? false;
const position = () => getComputedStyle(lineageView().element()).position;

/** Opens the ports tab with these ports and expands the lineage graph. */
const openLineage = async (inputs: Asset[], outputs: Asset[]) => {
  const all = [...inputs, ...outputs];
  await openDataProduct(
    {
      catalog: all,
      members: all.map((a) => a.id),
      inputPorts: inputs.map((a) => a.id),
      outputPorts: outputs.map((a) => a.id),
    },
    'input_output_ports'
  );
  const header = page.getByTestId('toggle-lineage-collapse');

  await expect
    .element(header, { timeout: scaled(60_000) })
    .toHaveTextContent(`(${inputs.length} input, ${outputs.length} output)`);

  await userEvent.click(header);

  await expect.element(lineageView()).toBeVisible();
  await expect
    .element(page.getByTestId('data-product-center-node'))
    .toBeVisible();
};

describe('Ports lineage', () => {
  test('expanding the section loads the graph', TIMEOUT, async () => {
    await openLineage([asset('table', 1)], [asset('dashboard', 1)]);

    await expect.poll(controlsVisible).toBe(true);
  });

  test('the data product is the centre node', TIMEOUT, async () => {
    await openLineage([asset('table', 1)], []);

    const centre = page.getByTestId('data-product-center-node');

    await expect.element(centre).toHaveTextContent('Data Product');
    await expect.element(centre).toHaveTextContent(PRODUCT.displayName ?? '');
  });

  test(
    'input and output ports are nodes, and a node opens in the preview',
    TIMEOUT,
    async () => {
      const tables = many(2, (i) => asset('table', i));
      const dashboards = many(2, (i) => asset('dashboard', i));
      await openLineage(tables, dashboards);

      for (const port of [...tables, ...dashboards]) {
        await expect.element(portNode(port)).toBeVisible();
      }

      await userEvent.click(portNode(tables[0]));

      const panel = page.getByTestId('entity-summary-panel-container');

      await expect.element(panel).toBeVisible();
      await expect.element(panel).toHaveTextContent(tables[0].displayName);
    }
  );

  test('with only input ports the graph shows them', TIMEOUT, async () => {
    const table = asset('table', 1);
    await openLineage([table], []);

    await expect.element(portNode(table)).toBeVisible();
  });

  test('with only output ports the graph shows them', TIMEOUT, async () => {
    const dashboard = asset('dashboard', 1);
    await openLineage([], [dashboard]);

    await expect.element(portNode(dashboard)).toBeVisible();
  });
});

describe('Ports lineage: fullscreen', () => {
  /**
   * How far the graph's centre sits from the pane's. React Flow keeps the
   * viewport transform across a container resize, so a graph that was not
   * refit sits off-centre, or outside the pane.
   */
  const graphOffsetFromCenter = () => {
    const view = lineageView().element().getBoundingClientRect();
    const rects = [
      ...lineageView().element().querySelectorAll('.react-flow__node'),
    ].map((node) => node.getBoundingClientRect());
    const left = Math.min(...rects.map((r) => r.left));
    const right = Math.max(...rects.map((r) => r.right));
    const top = Math.min(...rects.map((r) => r.top));
    const bottom = Math.max(...rects.map((r) => r.bottom));

    return Math.max(
      Math.abs((left + right) / 2 - (view.left + view.width / 2)),
      Math.abs((top + bottom) / 2 - (view.top + view.height / 2))
    );
  };

  test('the toggle enters fullscreen', TIMEOUT, async () => {
    await openLineage([asset('table', 1)], []);

    await userEvent.click(page.getByTestId('toggle-fullscreen-btn'));

    await expect.poll(position).toBe('fixed');
  });

  test('the toggle leaves fullscreen', TIMEOUT, async () => {
    await openLineage([asset('table', 1)], []);

    await userEvent.click(page.getByTestId('toggle-fullscreen-btn'));

    await expect.poll(position).toBe('fixed');

    await userEvent.click(page.getByTestId('toggle-fullscreen-btn'));

    await expect.poll(position).toBe('relative');
  });

  test(
    'Escape leaves fullscreen and the graph is refit both ways',
    TIMEOUT,
    async () => {
      await openLineage([asset('table', 1)], [asset('dashboard', 1)]);

      await userEvent.click(page.getByTestId('toggle-fullscreen-btn'));

      await expect.poll(position).toBe('fixed');
      await expect.poll(graphOffsetFromCenter).toBeLessThan(40);

      await userEvent.keyboard('{Escape}');

      await expect.poll(position).toBe('relative');
      await expect.poll(graphOffsetFromCenter).toBeLessThan(40);
    }
  );

  test('the graph keeps its controls in fullscreen', TIMEOUT, async () => {
    await openLineage([asset('table', 1)], []);

    await userEvent.click(page.getByTestId('toggle-fullscreen-btn'));

    await expect.poll(position).toBe('fixed');
    await expect.poll(controlsVisible).toBe(true);
  });
});
