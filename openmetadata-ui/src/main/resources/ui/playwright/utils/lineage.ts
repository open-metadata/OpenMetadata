/*
 *  Copyright 2024 Collate.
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
import { APIRequestContext, expect, Locator, Page } from '@playwright/test';
import { get } from 'lodash';
import { LONG_ACTION_TIMEOUT } from '../constant/common';
import { DashboardDataModelClass } from '../support/entity/DashboardDataModelClass';
import { EntityClass } from '../support/entity/EntityClass';
import { MetricClass } from '../support/entity/MetricClass';
import { PipelineClass } from '../support/entity/PipelineClass';
import { TableClass } from '../support/entity/TableClass';
import {
  clickOutside,
  getEntityTypeSearchIndexMapping,
  selectOptionWithRetry,
  toastNotification,
} from './common';
import { waitForAllLoadersToDisappear } from './entity';

export type LineageEdge = {
  fromEntity: {
    id: string;
    type: string;
  };
  toEntity: {
    id: string;
    type: string;
  };
  columns: {
    fromColumns: string[];
    toColumn: string;
  }[];
};

export const activateColumnLayer = async (page: Page) => {
  await page.getByTestId('lineage-layer-btn').click();

  const columnLayer = page.getByTestId('lineage-layer-column-btn');
  const isColumnLayerSelected = await columnLayer.evaluate((element) =>
    element.hasAttribute('data-selected')
  );
  if (!isColumnLayerSelected) {
    await columnLayer.click();
    await expect(columnLayer).toHaveAttribute('data-selected');
  }
  await clickOutside(page);
};

export const performZoomOut = async (page: Page, xTimes = 10) => {
  const zoomOutBtn = page.getByTestId('zoom-out');
  const enabled = await zoomOutBtn.isEnabled();
  if (enabled) {
    for (const _index of Array.from({ length: xTimes })) {
      await zoomOutBtn.dispatchEvent('click');
    }
  }
};

/**
 * Drags the React Flow camera by (dx, dy) without touching a node.
 *
 * The grip has to be a point the pane itself owns: starting the drag on a node
 * moves that node instead of the camera, and starting it on a connection handle
 * begins drawing an edge.
 */
const panCanvas = async (page: Page, dx: number, dy: number) => {
  const paneBounds = await page.locator('.react-flow__pane').boundingBox();
  if (!paneBounds) {
    throw new Error('The lineage canvas has no bounds');
  }

  const grip = await page.evaluate((bounds) => {
    for (let row = 0.2; row <= 0.85; row += 0.1) {
      for (let column = 0.05; column <= 0.95; column += 0.05) {
        const x = bounds.x + bounds.width * column;
        const y = bounds.y + bounds.height * row;
        if (
          document
            .elementFromPoint(x, y)
            ?.classList.contains('react-flow__pane')
        ) {
          return { x, y };
        }
      }
    }

    return null;
  }, paneBounds);

  if (!grip) {
    throw new Error('The lineage canvas has no empty point to drag from');
  }

  await page.mouse.move(grip.x, grip.y);
  await page.mouse.down();
  await page.mouse.move(grip.x + dx, grip.y + dy, { steps: 8 });
  await page.mouse.up();
};

/**
 * Pans until the marker's midpoint is the point the canvas actually receives.
 *
 * Panels painted over the pane (the layer control, the zoom-band rail) sit
 * above the canvas while fitView measures the whole pane. A midpoint that lands
 * under one still satisfies `toBeInViewport` — that compares against the
 * viewport rectangle, not against what is painted on top — so the coordinate
 * click below goes to the panel instead: the edge is never selected, the
 * toolbar never opens, and the caller's retry loop repeats the same dead click
 * until the test times out.
 */
const clearMidpointOfOverlays = async (page: Page, marker: Locator) => {
  for (let attempt = 0; attempt < 4; attempt++) {
    const box = await marker.boundingBox();
    if (!box) {
      return false;
    }

    const shift = await page.evaluate(
      ([pointX, pointY]) => {
        const top = document.elementFromPoint(pointX, pointY);
        const flow = document.querySelector('.react-flow');
        if (!top || !flow || top.closest('.react-flow')) {
          return null;
        }

        // Climb to the outermost element that is still only the overlay: the
        // first ancestor that also wraps the canvas is the shared container,
        // and shifting by its width would throw the graph off screen.
        let overlay = top;
        while (
          overlay.parentElement &&
          overlay.parentElement !== document.body &&
          !overlay.parentElement.contains(flow)
        ) {
          overlay = overlay.parentElement;
        }
        const bounds = overlay.getBoundingClientRect();
        const margin = 8;
        const right = bounds.right - pointX + margin;
        const left = pointX - bounds.left + margin;
        const down = bounds.bottom - pointY + margin;
        const up = pointY - bounds.top + margin;
        const dx = right <= left ? right : -left;
        const dy = down <= up ? down : -up;

        return Math.abs(dx) <= Math.abs(dy) ? { dx, dy: 0 } : { dx: 0, dy };
      },
      [box.x + box.width / 2, box.y + box.height / 2]
    );

    if (!shift) {
      return true;
    }

    await panCanvas(page, shift.dx, shift.dy);
  }

  return false;
};

const clickCanvasEdge = async (page: Page, marker: Locator) => {
  await fitToScreen(page);
  await expect(marker).toBeInViewport();
  const viewport = page.locator('.react-flow__viewport');
  const getZoom = () =>
    viewport.evaluate(
      (element) => new DOMMatrix(getComputedStyle(element).transform).a
    );
  const zoom = await getZoom();
  const initialBounds = await marker.boundingBox();
  if (!initialBounds) {
    throw new Error('The canvas edge midpoint has no bounds');
  }

  // At overview scale neighbouring curves collapse into the same screen pixel.
  // Zoom around this edge before clicking, using React Flow's wheel interaction.
  if (zoom < 1) {
    await page.mouse.move(
      initialBounds.x + initialBounds.width / 2,
      initialBounds.y + initialBounds.height / 2
    );
    await page.mouse.wheel(0, -500 * Math.log2(1 / zoom));
    await expect.poll(getZoom).toBeGreaterThanOrEqual(0.99);
  }

  expect(
    await clearMidpointOfOverlays(page, marker),
    'the edge midpoint stayed behind an overlay'
  ).toBe(true);

  await expect(marker).toBeInViewport();

  // The click below is by screen coordinate, so the midpoint has to stop moving
  // first. React Flow re-lays the graph out after every deletion, and a box read
  // while that is in flight puts the click on a NEIGHBOURING edge -- which still
  // opens a toolbar and still deletes something, just not the edge asked for.
  // Hold until two consecutive reads agree before taking the coordinates.
  let previous: { x: number; y: number } | null = null;
  await expect
    .poll(
      async () => {
        const box = await marker.boundingBox();
        if (!box) {
          previous = null;

          return false;
        }
        const settled =
          previous !== null &&
          Math.abs(box.x - previous.x) < 1 &&
          Math.abs(box.y - previous.y) < 1;
        previous = { x: box.x, y: box.y };

        return settled;
      },
      { timeout: 15_000 }
    )
    .toBe(true);

  const bounds = await marker.boundingBox();
  if (!bounds) {
    throw new Error('The canvas edge midpoint has no bounds');
  }

  // Canvas edges receive real pointer events through the React Flow pane above
  // the test-only midpoint marker, rather than through the marker's DOM button.
  await page.mouse.click(
    bounds.x + bounds.width / 2,
    bounds.y + bounds.height / 2
  );
};

// computeEdgeDataTestId only names the midpoint marker `pipeline-label-*` once
// the edge's own details have loaded — the scene returns skeletal edges and each
// pipeline arrives later via getLineageEdge. Until then the same marker still
// carries the plain `edge-*` id. Exactly one is present for a given edge and
// both open the same toolbar, so accept either rather than racing the hydration.
const edgeMarker = (
  page: Page,
  fromNodeFqn: string | undefined,
  toNodeFqn: string | undefined,
  isPipeline: boolean
) => {
  const plainEdge = page.getByTestId(`edge-${fromNodeFqn}-${toNodeFqn}`);

  return isPipeline
    ? page
        .getByTestId(`pipeline-label-${fromNodeFqn}-${toNodeFqn}`)
        .or(plainEdge)
    : plainEdge;
};

export const clickEdgeBetweenNodes = async (
  page: Page,
  fromNode: EntityClass,
  toNode: EntityClass,
  isPipeline = false
) => {
  const fromNodeFqn = get(fromNode, 'entityResponseData.fullyQualifiedName');
  const toNodeFqn = get(toNode, 'entityResponseData.fullyQualifiedName');

  await clickCanvasEdge(
    page,
    edgeMarker(page, fromNodeFqn, toNodeFqn, isPipeline)
  );
};

export const clickEdgeBetweenColumns = async (
  page: Page,
  fromNodeFqn: string,
  toNodeFqn: string
) => {
  const edgeDiv = page.getByTestId(`column-edge-${fromNodeFqn}-${toNodeFqn}`);

  await clickCanvasEdge(page, edgeDiv);
};

// Edge actions live in the edge drawer's header menu. Picking one closes the
// drawer so the pipeline or delete dialog it opens is not hidden behind it.
export const chooseEdgeDrawerAction = async (
  page: Page,
  action: 'Edit Pipeline' | 'Delete'
) => {
  const drawer = page.getByTestId('lineage-entity-panel');
  await expect(drawer.getByTestId('edge-header-title')).toBeVisible();
  await drawer.getByTestId('edge-drawer-menu').click();
  await page.getByRole('menuitem', { name: action }).click();
  await expect(drawer).not.toBeVisible();
};

/**
 * Pans the canvas so the target sits at the pane centre when it is off-screen or
 * something else is painted over its midpoint. The canvas never scrolls, so a
 * plain click cannot bring an off-screen node into view, and the panels float
 * over the pane's edges.
 */
export const panIntoCanvasView = async (page: Page, target: Locator) => {
  const isHitTarget = () =>
    target.evaluate((element) => {
      const bounds = element.getBoundingClientRect();
      const top = document.elementFromPoint(
        bounds.x + bounds.width / 2,
        bounds.y + bounds.height / 2
      );

      return Boolean(top && element.contains(top));
    });

  if (await isHitTarget()) {
    return;
  }

  const [targetBounds, paneBounds] = await Promise.all([
    target.boundingBox(),
    page.locator('.react-flow__pane').boundingBox(),
  ]);
  if (!targetBounds || !paneBounds) {
    throw new Error('The lineage menu trigger or the canvas has no bounds');
  }

  await panCanvas(
    page,
    paneBounds.x +
      paneBounds.width / 2 -
      (targetBounds.x + targetBounds.width / 2),
    paneBounds.y +
      paneBounds.height / 2 -
      (targetBounds.y + targetBounds.height / 2)
  );
  await expect.poll(isHitTarget).toBe(true);
};

export const openLineageMenu = async (
  page: Page,
  trigger: Locator,
  menuTestId: 'lineage-node-menu' | 'lineage-column-menu'
) => {
  const menuButton = trigger.getByTestId(menuTestId);

  await panIntoCanvasView(page, menuButton);
  // The column ⋮ is only revealed by CSS hover/focus on its row. Hover the
  // button itself: it is laid out while transparent, it is what the pan above
  // cleared, and the middle of a large node can sit under the minimap.
  await menuButton.hover();
  await menuButton.click();
};

// At the Field band a node lists only the columns that already carry lineage,
// and the list itself can be collapsed behind its "N Columns" chip, so a
// column about to get its first edge is usually not on the canvas yet.
export const revealColumn = async (
  page: Page,
  columnFqn: string,
  // A dashboard's columns are its charts, whose FQNs do not start with the
  // dashboard's, so callers that know the owning entity pass it in.
  ownerFqn?: string
) => {
  const column = page.getByTestId(`column-${columnFqn}`);
  if (await column.isVisible()) {
    return column;
  }

  const nodeTestIds = await page
    .locator('.react-flow__node > [data-testid^="lineage-node-"]')
    .evaluateAll((nodes) =>
      nodes.map((node) => node.getAttribute('data-testid') ?? '')
    );
  // Otherwise the owning node is the one whose FQN is the longest prefix of
  // the column's.
  const ownerTestId = ownerFqn
    ? `lineage-node-${ownerFqn}`
    : nodeTestIds
        .filter((testId) => {
          const nodeFqn = testId.slice('lineage-node-'.length);

          return columnFqn === nodeFqn || columnFqn.startsWith(`${nodeFqn}.`);
        })
        .sort((a, b) => b.length - a.length)[0];
  if (!ownerTestId) {
    throw new Error(`No lineage node on the canvas owns column ${columnFqn}`);
  }
  // A metric is its own column endpoint and has no column row to reveal.
  if (ownerTestId === `lineage-node-${columnFqn}`) {
    return page.getByTestId(ownerTestId);
  }

  const owner = page.getByTestId(ownerTestId);
  const lineageOnlyFilter = owner.locator(
    '.only-show-columns-with-lineage-filter-button.active'
  );
  if (await lineageOnlyFilter.isVisible()) {
    await panIntoCanvasView(page, lineageOnlyFilter);
    await lineageOnlyFilter.click();
    await clickOutside(page);
  }
  const collapsedColumns = owner.locator(
    '.children-info-dropdown-label.collapsed'
  );
  if (await collapsedColumns.isVisible()) {
    await panIntoCanvasView(page, collapsedColumns);
    await collapsedColumns.click();
  }

  await expect(column).toBeVisible();

  return column;
};

export const addLineageViaMenu = async (
  page: Page,
  {
    trigger,
    direction,
    toEntity,
    columnFqn,
  }: {
    trigger: Locator;
    direction: 'upstream' | 'downstream';
    toEntity: EntityClass;
    columnFqn?: string;
  }
) => {
  await openLineageMenu(
    page,
    trigger,
    columnFqn ? 'lineage-column-menu' : 'lineage-node-menu'
  );
  await page
    .getByRole('menuitem', {
      name: direction === 'upstream' ? 'Edit Upstream' : 'Edit Downstream',
    })
    .click();
  const popover = page.getByTestId('add-lineage-popover');
  await expect(popover).toBeVisible();

  const lineageMutation = page.waitForResponse(
    (response) =>
      response.request().method() === 'PUT' &&
      new URL(response.url()).pathname.endsWith('/api/v1/lineage')
  );

  if (columnFqn) {
    // A column edit picks its counterpart among the nodes already on the
    // canvas, keyed by entity id.
    const toId = get(toEntity, 'entityResponseData.id') ?? '';
    await popover
      .getByTestId('add-lineage-canvas-asset-select')
      .getByRole('button')
      .click();
    await page.locator(`[role="listbox"]:visible [data-key="${toId}"]`).click();
    // A metric is its own column endpoint, so there is no column to pick.
    if (columnFqn !== get(toEntity, 'entityResponseData.fullyQualifiedName')) {
      await popover
        .getByTestId('add-lineage-column-select')
        .getByRole('button')
        .click();
      await page
        .locator(`[role="listbox"]:visible [data-key="${columnFqn}"]`)
        .click();
    }
  } else {
    // Type rows carry their search index as test id, which is
    // locale-independent where the option labels are not.
    await popover.getByTestId('add-lineage-type-select').click();
    await page
      .getByTestId('drop-down-menu')
      .getByTestId(getEntityTypeSearchIndexMapping(toEntity.type))
      .click();

    const toName = get(toEntity, 'entityResponseData.name') ?? '';
    const toFqn = get(toEntity, 'entityResponseData.fullyQualifiedName') ?? '';
    await popover
      .getByTestId('add-lineage-entity-input')
      .getByRole('combobox')
      .fill(toName);
    // Asset options are keyed by FQN, which tells apart entities that share a
    // name across services. The list also searches on open, so wait for the
    // option itself rather than for a search response.
    const assetOption = page.getByTestId(`option-${toFqn}`);
    await expect(assetOption).toBeVisible();
    await assetOption.click();
  }
  await popover.getByTestId('add-lineage-submit').click();
  const lineageResponse = await lineageMutation;
  expect(lineageResponse.ok()).toBeTruthy();
  await expect(popover).not.toBeVisible();
};

export const fitToScreen = async (page: Page) => {
  await page.getByTestId('fit-screen').click();
};

export const connectEdgeBetweenNodes = async (
  page: Page,
  fromNode: EntityClass,
  toNode: EntityClass
) => {
  const fromNodeFqn = get(fromNode, 'entityResponseData.fullyQualifiedName');
  const toNodeFqn = get(toNode, 'entityResponseData.fullyQualifiedName');
  // A saved edge reloads the classic lineage graph.
  const lineageRefresh = page.waitForResponse(
    (response) =>
      response.request().method() === 'GET' &&
      new URL(response.url()).pathname.endsWith('/api/v1/lineage/getLineage')
  );

  await addLineageViaMenu(page, {
    trigger: page.getByTestId(`lineage-node-${fromNodeFqn}`),
    direction: 'downstream',
    toEntity: toNode,
  });
  expect((await lineageRefresh).ok()).toBeTruthy();
  // The canvas mounts only the nodes in view, and the redraw recenters on the
  // root, so bring the whole graph into view before looking for the new node.
  await fitToScreen(page);
  await expect(page.getByTestId(`lineage-node-${toNodeFqn}`)).toBeVisible();
};

export const verifyNodePresent = async (page: Page, node: EntityClass) => {
  const nodeFqn = get(node, 'entityResponseData.fullyQualifiedName');
  const name =
    get(node, 'entityResponseData.displayName') ??
    get(node, 'entityResponseData.name') ??
    '';
  const lineageNode = page.locator(`[data-testid="lineage-node-${nodeFqn}"]`);

  await lineageNode.waitFor({ state: 'attached' });
  await lineageNode.scrollIntoViewIfNeeded();

  await expect(lineageNode).toBeVisible();

  const entityHeaderName = lineageNode.locator(
    '[data-testid="entity-header-display-name"]'
  );

  await expect(entityHeaderName).toHaveText(name);
};

const verifyNodeDepth = async (
  page: Page,
  node: EntityClass,
  expectedDepth: number
) => {
  const nodeFqn = get(node, 'entityResponseData.fullyQualifiedName');
  const lineageNode = page.getByTestId(`lineage-node-${nodeFqn}`);
  await lineageNode.waitFor({ state: 'attached' });
  await lineageNode.scrollIntoViewIfNeeded();
  await expect(lineageNode).toBeVisible();
  const nodeDepth = await lineageNode.getAttribute('data-nodedepth');
  expect(Number(nodeDepth)).toBe(expectedDepth);
};

export const performExpand = async (
  page: Page,
  node: EntityClass,
  upstream: boolean,
  newNode?: EntityClass
) => {
  const nodeFqn = get(node, 'entityResponseData.fullyQualifiedName');
  const handleDirection = upstream ? 'left' : 'right';
  const nodeLocator = page.locator(`[data-testid="lineage-node-${nodeFqn}"]`);
  await nodeLocator.hover();
  const expandBtn = page
    .getByTestId(`lineage-node-${nodeFqn}`)
    .locator(`.react-flow__handle-${handleDirection}`)
    .getByTestId('plus-icon');

  const existingNodeDepth = Number(
    await page
      .getByTestId(`lineage-node-${nodeFqn}`)
      .getAttribute('data-nodedepth')
  );

  if (newNode) {
    const expandRes = page.waitForResponse('/api/v1/lineage/getLineage/*?*');
    await expandBtn.dispatchEvent('click');
    await expandRes;

    // perform a zoom out to have everything in view
    await performZoomOut(page, 5);
    await verifyNodePresent(page, newNode);
    await verifyNodeDepth(
      page,
      newNode,
      upstream ? existingNodeDepth - 1 : existingNodeDepth + 1
    );
  }
};

export const performCollapse = async (
  page: Page,
  node: EntityClass,
  upstream: boolean,
  hiddenEntity: EntityClass[]
) => {
  const nodeFqn = get(node, 'entityResponseData.fullyQualifiedName');
  const handleDirection = upstream ? 'left' : 'right';
  const collapseBtn = page
    .locator(`[data-testid="lineage-node-${nodeFqn}"]`)
    .locator(`.react-flow__handle-${handleDirection}`)
    .getByTestId('minus-icon');

  await collapseBtn.dispatchEvent('click');

  for (const entity of hiddenEntity) {
    const hiddenNodeFqn = get(entity, 'entityResponseData.fullyQualifiedName');
    const hiddenNode = page.locator(
      `[data-testid="lineage-node-${hiddenNodeFqn}"]`
    );

    await expect(hiddenNode).not.toBeVisible();
  }
};

export const verifyExpandHandleHover = async (
  page: Page,
  node: EntityClass,
  upstream: boolean
) => {
  const nodeFqn = get(node, 'entityResponseData.fullyQualifiedName');
  const handleDirection = upstream ? 'left' : 'right';
  const handle = page
    .locator(`[data-testid="lineage-node-${nodeFqn}"]`)
    .locator(
      `.react-flow__handle-${handleDirection}.lineage-node-handle-expand-all`
    );

  await handle.hover();

  const expandBtn = handle.getByTestId('lineage-expand-all-btn');
  await expect(expandBtn).toBeVisible();

  const plusIcon = handle.getByTestId('plus-icon');
  const plusBox = await plusIcon.boundingBox();
  const expandBox = await expandBtn.boundingBox();

  if (upstream) {
    expect(expandBox?.x).toBeLessThan(plusBox?.x ?? Number.MAX_VALUE);
  } else {
    expect(expandBox?.x).toBeGreaterThan(plusBox?.x ?? 0);
  }
};

export const verifyPipelineDataInDrawer = async (
  page: Page,
  fromNode: EntityClass,
  toNode: EntityClass,
  pipelineItem: PipelineClass,
  bVisitPipelinePageFromDrawer: boolean
) => {
  const fromNodeFqn = get(fromNode, 'entityResponseData.fullyQualifiedName');
  const toNodeFqn = get(toNode, 'entityResponseData.fullyQualifiedName');
  const pipelineName = get(pipelineItem, 'entityResponseData.name');

  await page
    .getByTestId(`pipeline-label-${fromNodeFqn}-${toNodeFqn}`)
    .dispatchEvent('click');

  await expect(page.getByTestId('edge-header-title')).toBeVisible();

  if (bVisitPipelinePageFromDrawer) {
    await expect(page.getByTestId('edge-header-title')).toHaveText(
      'Edge Information'
    );
    await expect(
      page.locator('.overview-section').getByTestId('Source-value')
    ).toHaveText(get(fromNode, 'entity.displayName', ''));
    await expect(
      page.locator('.overview-section').getByTestId('Target-value')
    ).toHaveText(get(toNode, 'entity.displayName', ''));
    await expect(
      page.locator('.overview-section').getByTestId('Edge-value')
    ).toHaveText(pipelineName);

    await fromNode.visitEntityPage(page);
  } else {
    await page.getByTestId('drawer-close-icon').click();
  }
};

export const applyPipelineFromModal = async (
  page: Page,
  fromNode: EntityClass,
  toNode: EntityClass,
  pipelineItem?: PipelineClass
) => {
  const pipelineName = get(pipelineItem, 'entityResponseData.name') ?? '';
  const pipelineFqn = get(
    pipelineItem,
    'entityResponseData.fullyQualifiedName'
  );

  await fitToScreen(page);
  await clickEdgeBetweenNodes(page, fromNode, toNode);
  await chooseEdgeDrawerAction(page, 'Edit Pipeline');

  const waitForSearchResponse = page.waitForResponse(
    `/api/v1/search/query?q=*`
  );

  await page
    .locator('[data-testid="add-edge-modal"] [data-testid="field-input"]')
    .fill(pipelineName);

  await waitForSearchResponse;

  await page.click(`[data-testid="pipeline-entry-${pipelineFqn}"]`);

  const saveButton = page.getByTestId('save-button');
  await expect(saveButton).not.toHaveAttribute('data-loading');

  const saveRes = page.waitForResponse('/api/v1/lineage');
  await saveButton.click();
  await saveRes;

  await page.getByTestId('add-edge-modal').waitFor({
    state: 'detached',
  });
};

export const deleteNode = async (page: Page, node: EntityClass) => {
  const nodeFqn = get(node, 'entityResponseData.fullyQualifiedName');

  await openLineageMenu(
    page,
    page.getByTestId(`lineage-node-${nodeFqn}`),
    'lineage-node-menu'
  );
  await page.getByRole('menuitem', { name: 'Delete' }).click();

  const modal = page.getByTestId('delete-node-confirmation-modal');
  await expect(modal).toBeVisible();

  const lineageRes = page.waitForResponse('/api/v1/lineage/**');
  await modal.getByTestId('confirm-button').click();
  await lineageRes;
};

// The column menu only offers Table and Data Model targets, so column lineage
// to any other type has to be set up through the API.
export const addColumnLineage = async (
  page: Page,
  fromColumnFqn: string,
  toColumnFqn: string,
  toEntity: TableClass | DashboardDataModelClass | MetricClass,
  fromOwnerFqn?: string
) => {
  const fromColumn = await revealColumn(page, fromColumnFqn, fromOwnerFqn);
  // The column menu only connects to nodes already on the canvas, so callers
  // must put the target there first.

  await addLineageViaMenu(page, {
    trigger: fromColumn,
    direction: 'downstream',
    toEntity,
    columnFqn: toColumnFqn,
  });

  // The canvas only draws edges whose nodes are in view.
  await fitToScreen(page);
  await expect(
    page.getByTestId(`column-edge-${fromColumnFqn}-${toColumnFqn}`)
  ).toBeVisible();
};

export const removeColumnLineage = async (
  page: Page,
  fromColumnNode: string,
  toColumnNode: string,
  owners: { fromFqn?: string; toFqn?: string } = {}
) => {
  await revealColumn(page, fromColumnNode, owners.fromFqn);
  await revealColumn(page, toColumnNode, owners.toFqn);
  await clickEdgeBetweenColumns(page, fromColumnNode, toColumnNode);
  await chooseEdgeDrawerAction(page, 'Delete');

  const deleteRes = page.waitForResponse('/api/v1/lineage');
  await page
    .locator(
      '[data-testid="delete-edge-confirmation-modal"] [data-testid="confirm-button"]'
    )
    .click();
  await deleteRes;

  // Reload before asserting. removeColumnEdge optimistically mutates local
  // React state (setEntityLineage / removeEdgeById / setColumnsHavingLineage),
  // so the edge disappears from the DOM regardless of what the server did.
  // Only a fresh /api/v1/lineage/getLineage response proves the removal
  // actually persisted.
  const lineageRes = page.waitForResponse('/api/v1/lineage/getLineage?*');
  await page.reload();
  await lineageRes;

  await waitForAllLoadersToDisappear(page);
  await activateColumnLayer(page);
  await revealColumn(page, fromColumnNode, owners.fromFqn);
  await revealColumn(page, toColumnNode, owners.toFqn);

  await expect(
    page.getByTestId(`column-edge-${fromColumnNode}-${toColumnNode}`)
  ).not.toBeVisible();
};

export const dismissLineageMapOnboarding = async (page: Page) => {
  const onboardingDialog = page.getByTestId('lineage-map-onboarding-dialog');
  // The onboarding dialog belongs to the main Lineage page; asset lineage
  // tabs never show it.
  const isMainLineagePage = new URL(page.url()).pathname.startsWith('/lineage');
  if (!isMainLineagePage) {
    await expect(onboardingDialog).not.toBeVisible();

    return;
  }
  const hasSeenOnboarding = (await page.context().cookies()).some(
    ({ name, value }) =>
      name === 'lineageMapsOnboardingSeen' && value === 'true'
  );
  if (!hasSeenOnboarding) {
    await expect(onboardingDialog).toBeVisible();
    await onboardingDialog.getByRole('button').click();
    await expect(onboardingDialog).not.toBeVisible();
  }
};

export const visitLineageTab = async (page: Page) => {
  const lineageRes = page.waitForResponse('/api/v1/lineage/getLineage?*');
  await page.click('[data-testid="lineage"]');
  const lineageResponse = await lineageRes;
  expect(lineageResponse.ok()).toBeTruthy();
  await waitForAllLoadersToDisappear(page);
  await dismissLineageMapOnboarding(page);
  // Go to full screen to get nodes to view
  await page.getByRole('button', { name: 'Full Screen View' }).first().click();
  const pane = page.locator('.react-flow__pane');
  await pane.click({ position: { x: 0, y: 0 } });
};

export const openImpactAnalysisTab = async (page: Page) => {
  const impactAnalysisTab = page.getByRole('tab', {
    name: 'Impact Analysis',
  });

  await expect(impactAnalysisTab).toBeVisible();
  await impactAnalysisTab.scrollIntoViewIfNeeded();
  await impactAnalysisTab.click();
  await waitForAllLoadersToDisappear(page);
};

export const addPipelineBetweenNodes = async (
  page: Page,
  sourceEntity: EntityClass,
  targetEntity: EntityClass,
  pipelineItem?: PipelineClass,
  bVerifyPipeline = false
) => {
  await sourceEntity.visitEntityPage(page);
  await visitLineageTab(page);
  await fitToScreen(page);

  await connectEdgeBetweenNodes(page, sourceEntity, targetEntity);
  if (pipelineItem) {
    await applyPipelineFromModal(
      page,
      sourceEntity,
      targetEntity,
      pipelineItem
    );
    await verifyPipelineDataInDrawer(
      page,
      sourceEntity,
      targetEntity,
      pipelineItem,
      bVerifyPipeline
    );
  }
};

export const fillLineageConfigForm = async (
  page: Page,
  config: { upstreamDepth: number; downstreamDepth: number; layer: string }
) => {
  await page
    .getByTestId('field-upstream')
    .fill(config.upstreamDepth.toString());
  await page
    .getByTestId('field-downstream')
    .fill(config.downstreamDepth.toString());
  await selectOptionWithRetry(
    page.getByTestId('field-lineage-layer').getByRole('button'),
    page.getByRole('option', { name: config.layer, exact: true })
  );

  const saveRes = page.waitForResponse('/api/v1/system/settings');
  await page.getByTestId('save-button').click();
  await saveRes;

  await toastNotification(page, /Lineage Config updated successfully/);
};

export const verifyColumnLayerActive = async (page: Page) => {
  await page.click('[data-testid="lineage-layer-btn"]'); // Open Layer popover
  await page
    .locator('[data-testid="lineage-layer-column-btn"][data-selected]')
    .waitFor();
  await clickOutside(page); // Close Layer popover
};

export const verifyExportLineagePNG = async (
  page: Page,
  isPNGSelected?: boolean
) => {
  await expect(page.getByTestId('export-button')).toBeEnabled();

  await page.getByTestId('export-button').click();

  await page
    .locator(
      '[data-testid="export-entity-modal"] [data-testid="submit-button"]'
    )
    .waitFor({
      state: 'visible',
    });

  if (!isPNGSelected) {
    await selectOptionWithRetry(
      page.getByTestId('export-type-select'),
      page.getByRole('option', { name: 'PNG' })
    );
  }

  await expect(page.getByTestId('export-type-select')).toContainText('PNG');

  // If the client-side render throws, no download event ever fires and the wait
  // below expires with nothing to say. Capture page errors so a silent exception
  // is reported as the cause instead of an anonymous 120s timeout; a genuinely
  // slow render still surfaces the original timeout untouched.
  const pageErrors: string[] = [];
  const collectPageError = (error: Error) =>
    pageErrors.push(error.stack ?? error.message);
  page.on('pageerror', collectPageError);

  try {
    const [download] = await Promise.all([
      // Platform lineage renders up to 500 nodes at pixelRatio:3 — give the PNG
      // render enough headroom before the download event fires.
      page.waitForEvent('download', { timeout: LONG_ACTION_TIMEOUT }),
      page.click(
        '[data-testid="export-entity-modal"] [data-testid="submit-button"]:visible'
      ),
    ]);

    const filePath = await download.path();

    expect(filePath).not.toBeNull();
  } catch (error) {
    // Only the download wait is ambiguous about its cause. A click or selector
    // failure already says what went wrong, so a stray page error must never
    // replace it — and even for a timeout the original message is kept and the
    // page errors appended, so a slow render still reads as a slow render.
    const isDownloadTimeout =
      error instanceof Error &&
      error.message.includes('waiting for event "download"');

    if (isDownloadTimeout && pageErrors.length > 0) {
      throw new Error(
        `${
          error.message
        }\n\nThe page also threw during the export, which may be the real cause:\n  ${pageErrors.join(
          '\n  '
        )}`
      );
    }

    throw error;
  } finally {
    page.off('pageerror', collectPageError);
  }
};

export const connectEdgeBetweenNodesViaAPI = (
  apiContext: APIRequestContext,
  fromEntity: { id: string; type: string },
  toEntity: { id: string; type: string },
  columnsLineage?: Array<{ fromColumns: string[]; toColumn: string }>,
  lineageDetails: Record<string, unknown> = {}
) => {
  return apiContext.put('/api/v1/lineage/', {
    data: {
      edge: {
        fromEntity,
        toEntity,
        lineageDetails: { columnsLineage, description: '', ...lineageDetails },
      },
    },
    headers: {
      'Content-Type': 'application/json',
    },
  });
};

export const toggleLineageFilters = async (page: Page, tableFqn: string) => {
  await page
    .getByTestId(`lineage-node-${tableFqn}`)
    .getByTestId('lineage-filter-button')
    .click();

  // To remove tooltip
  await clickOutside(page);
};

export const clickLineageNode = async (page: Page, nodeFqn: string) => {
  // React Flow mounts nodes after its own layout pass, which runs well after the
  // getLineage response the caller waited on. Clicking straight away leaves the
  // action auto-waiting with no timeout of its own, so a graph that is slow to
  // lay out surfaces as a bare test timeout with nothing naming the node.
  const nodeTitle = page
    .locator(`[data-testid="lineage-node-${nodeFqn}"]`)
    .locator(`[data-testid="entity-header-display-name"]`);

  await expect(nodeTitle).toBeVisible();
  await nodeTitle.click();
};

export const updateLineageConfigFromModal = async (
  page: Page,
  config: { upstreamDepth: number; downstreamDepth: number }
) => {
  await page.getByTestId('lineage-config').click();

  await page.getByTestId('field-upstream').waitFor({ state: 'visible' });

  await page
    .getByTestId('field-upstream')
    .fill(config.upstreamDepth.toString());
  await page
    .getByTestId('field-downstream')
    .fill(config.downstreamDepth.toString());

  await page.getByText('OK').click();
  await page.getByRole('dialog').waitFor({ state: 'hidden' });
};

export const expectLineageNodeVisible = async (
  page: Page,
  fqn: string | undefined
) => {
  if (!fqn) {
    throw new Error(
      'expectLineageNodeVisible was given no fully qualified name'
    );
  }

  const node = page.getByTestId(`lineage-node-${fqn}`);

  await expect(async () => {
    if ((await node.count()) === 0) {
      if ((await page.getByTestId('fit-screen').count()) > 0) {
        await fitToScreen(page);
      } else {
        await performZoomOut(page);
      }
    }

    await expect(node).toBeVisible({ timeout: 5_000 });
  }).toPass({ timeout: 60_000 });
};

export const openLineageNodeDrawer = async (
  page: Page,
  fqn: string | undefined
) => {
  // A node testid built from `undefined` matches nothing, and the retry below
  // would spend its whole budget re-fitting for it. Say so immediately.
  if (!fqn) {
    throw new Error('openLineageNodeDrawer called without a node FQN');
  }

  const trigger = page
    .getByTestId(`lineage-node-${fqn}`)
    .getByTestId('entity-header-display-name')
    .getByRole('button');

  // Recover when the click fails, not when the node is missing from the DOM.
  // Attachment is not proof the trigger can be pressed: the canvas can keep an
  // attached node clipped outside the viewport, and React Flow transforms
  // rather than scrolls, so Playwright's scroll-into-view cannot reach it.
  // Gating recovery on `count() === 0` skipped that case and re-clicked the
  // same unreachable trigger until the 90s budget ran out.
  //
  // The escalation is the one verifyNodePresent uses, for the same reason: a
  // fit is capped at the band's minZoom floor (0.9 in the Field band), so on a
  // tall scene it cannot widen the view far enough, and re-fitting on every
  // attempt throws away the zoom-out that can. Press first -- the node is
  // usually right there -- then fit, then widen progressively.
  let attempt = 0;
  await expect(async () => {
    if (attempt === 1) {
      await fitToScreen(page);
    } else if (attempt > 1) {
      await performZoomOut(page, 3);
    }
    attempt += 1;

    await trigger.click({ timeout: 10_000 });
  }).toPass({ timeout: 90_000 });
};
