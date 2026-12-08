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
import { HOVER_CARD_CLOSE_DELAY } from '@openmetadata/ui-core-components';
import { http, HttpResponse } from 'msw';
import ReactFlow, { Node } from 'reactflow';
import 'reactflow/dist/style.css';
import {
  afterEach,
  beforeEach,
  describe,
  expect,
  it,
  MockInstance,
  vi,
} from 'vitest';
import { page } from 'vitest/browser';
import { StatusType } from '../../../generated/entity/data/pipeline';
import { useLineageStore } from '../../../hooks/useLineageStore';
import { makePipeline } from '../../../test/browser/fixtures/dataAssets';
import { worker } from '../../../test/browser/msw';
import { currentUrl, renderWithApp } from '../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';
import { CanvasEdgeRenderer } from './CanvasEdgeRenderer.component';
import './entity-lineage.style.less';

const CLOSE_DELAY_MARGIN = 100;
// The card links to the pipeline only through View more, which shows once the
// description outgrows its two clamped lines.
const pipeline = {
  ...makePipeline(),
  description: Array.from(
    { length: 4 },
    () =>
      'Loads the nightly orders extract, joins the customer and product dimensions and publishes the curated tables the dashboards read.'
  ).join(' '),
};
const pipelinePath = `/pipeline/${pipeline.fullyQualifiedName}`;
const nodes: Node[] = [
  {
    id: 'source',
    position: { x: 80, y: 150 },
    data: { label: 'Source table' },
    style: { width: 140, height: 40 },
  },
  {
    id: 'target',
    position: { x: 520, y: 150 },
    data: { label: 'Target table' },
    style: { width: 140, height: 40 },
  },
];
const edges = [
  {
    id: 'source-target',
    source: 'source',
    target: 'target',
    data: {
      edge: {
        pipelineEntityType: 'pipeline',
        pipeline: {
          ...pipeline,
          pipelineStatus: {
            executionStatus: StatusType.Successful,
            timestamp: 1,
          },
        },
      },
    },
  },
];

// A close timer that must not fire leaves nothing in the DOM to wait on, so
// the only proof the card survived it is to let its deadline pass.
const outlastCloseDelay = () =>
  new Promise((resolve) =>
    setTimeout(resolve, HOVER_CARD_CLOSE_DELAY + CLOSE_DELAY_MARGIN)
  );

const openPreviewFromCanvasIcon = async (suppliedEdges?: typeof edges) => {
  worker.use(
    http.get('/api/v1/pipelines/name/:fqn', ({ params }) => {
      expect(params.fqn).toBe(pipeline.fullyQualifiedName);

      return HttpResponse.json(pipeline);
    })
  );
  useLineageStore.setState({
    ...useLineageStore.getInitialState(),
    edges: suppliedEdges ? [] : edges,
  });
  await renderWithApp(
    <div style={{ width: 760, height: 400 }}>
      <ReactFlow nodes={nodes}>
        <CanvasEdgeRenderer
          dqHighlightedEdges={new Set()}
          edges={suppliedEdges}
          hoverEdge={null}
        />
      </ReactFlow>
    </div>,
    { url: '/canvas-lineage-test', path: '/canvas-lineage-test' }
  );

  const sourceNode = page.getByText('Source table');
  const targetNode = page.getByText('Target table');

  await expect.element(sourceNode).toBeVisible();
  await expect.element(targetNode).toBeVisible();

  const paneElement = page
    .getByTestId('rf__wrapper')
    .element()
    .querySelector('.react-flow__pane');
  if (!paneElement) {
    throw new Error('React Flow pane is missing');
  }
  const pane = page.elementLocator(paneElement);
  const viewport = paneElement.getBoundingClientRect();
  const source = sourceNode.element().getBoundingClientRect();
  const target = targetNode.element().getBoundingClientRect();

  await pane.hover({
    position: {
      x: (source.right + target.left) / 2 - viewport.left,
      y: source.top + source.height / 2 - viewport.top,
    },
  });

  // The card body is a lazy chunk, which the first test of a run loads cold.
  await expect
    .element(page.getByTestId('pipeline-status-badge'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent(StatusType.Successful);

  const link = page.getByTestId('context-card-view-more');

  await expect.element(link).toHaveAttribute('href', pipelinePath);

  return { pane, link };
};

describe('CanvasEdgeRenderer', suiteTimeout(90_000), () => {
  let previousState: ReturnType<typeof useLineageStore.getState>;
  let webdriver: MockInstance;

  beforeEach(() => {
    previousState = useLineageStore.getState();
    // The E2E helper uses webdriver to add DOM midpoint buttons, which bypass
    // the canvas hit test. These tests need the production canvas path.
    webdriver = vi.spyOn(navigator, 'webdriver', 'get').mockReturnValue(false);
  });

  afterEach(() => {
    webdriver.mockRestore();
    useLineageStore.setState(previousState, true);
  });

  describe.each([
    ['entity lineage', undefined],
    ['lineage map', edges],
  ] as const)('%s preview', (_, suppliedEdges) => {
    it('opens with the pointer stationary on the canvas icon and its link still navigates after the close delay', async () => {
      const { link } = await openPreviewFromCanvasIcon(suppliedEdges);

      await link.hover();
      await outlastCloseDelay();

      await expect.element(link).toBeVisible();

      await link.click();

      await expect.poll(currentUrl).toBe(pipelinePath);
    });

    it('closes once the pointer has left both the canvas icon and the card', async () => {
      const { pane, link } = await openPreviewFromCanvasIcon(suppliedEdges);

      await link.hover();
      // The pane corner is clear of the edge, its icon and the card below it.
      await pane.hover({ position: { x: 8, y: 8 } });

      await expect.element(link).not.toBeInTheDocument();
    });
  });
});
