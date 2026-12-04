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
import { Edge, Node, Viewport } from 'reactflow';
import { EntityType } from '../enums/entity.enum';
import { useLineageStore } from '../hooks/useLineageStore';
import {
  BoundingBox,
  boundsIntersect,
  drawArrowMarker,
  drawEdgesForExport,
  getBezierEndTangentAngle,
  getEdgeAngle,
  getEdgeBounds,
  getEdgeCoordinates,
  getLineagePngExportOptions,
  getNodeHeight,
  getViewportBounds,
  hasSignificantViewportChange,
  inverseTransformPoint,
  isEdgeInViewport,
  setupCanvas,
  transformPoint,
} from './CanvasUtils';

jest.mock('./EntityLineageEdgeUtils', () => ({
  getEdgePathData: jest.fn().mockReturnValue({
    edgePath: 'M 0,0 C 50,0 50,100 100,100',
    edgeCenterX: 50,
    edgeCenterY: 50,
  }),
}));

jest.mock('./EntityLineageNodeUtils', () => ({
  getEntityChildrenAndLabel: jest.fn().mockReturnValue({ children: [] }),
}));

jest.mock('../hooks/useLineageStore', () => ({
  useLineageStore: {
    getState: jest.fn().mockReturnValue({ nodeFilterState: new Map() }),
  },
}));

const createMockCanvas = (): HTMLCanvasElement => {
  const canvas = document.createElement('canvas');
  const ctx = {
    scale: jest.fn(),
    save: jest.fn(),
    restore: jest.fn(),
    translate: jest.fn(),
    rotate: jest.fn(),
    beginPath: jest.fn(),
    moveTo: jest.fn(),
    lineTo: jest.fn(),
    closePath: jest.fn(),
    fill: jest.fn(),
    stroke: jest.fn(),
    strokeStyle: '',
    fillStyle: '',
    lineWidth: 1,
    lineCap: 'butt',
    lineJoin: 'miter',
    globalAlpha: 1,
  } as unknown as CanvasRenderingContext2D;

  jest.spyOn(canvas, 'getContext').mockReturnValue(ctx);

  return canvas;
};

const createMockNode = (
  id: string,
  columns?: number,
  isRootNode = false
): Node => ({
  id,
  position: { x: 0, y: 0 },
  data: {
    node: { columns: columns ? new Array(columns).fill({}) : [] },
    isRootNode,
  },
  width: 400,
  height: 100,
});

const createMockEdge = (
  id: string,
  source: string,
  target: string,
  isColumnLineage = false
): Edge => ({
  id,
  source,
  target,
  data: { isColumnLineage },
});

describe('CanvasUtils', () => {
  describe('setupCanvas', () => {
    it('sets up canvas with correct dimensions', () => {
      const canvas = createMockCanvas();
      const width = 800;
      const height = 600;

      setupCanvas(canvas, width, height);

      expect(canvas.width).toBe(width * window.devicePixelRatio);
      expect(canvas.height).toBe(height * window.devicePixelRatio);
      expect(canvas.style.width).toBe(`${width}px`);
      expect(canvas.style.height).toBe(`${height}px`);
    });

    it('scales context by device pixel ratio', () => {
      const canvas = createMockCanvas();
      const ctx = setupCanvas(canvas, 800, 600);

      expect(ctx.scale).toHaveBeenCalledWith(
        window.devicePixelRatio,
        window.devicePixelRatio
      );
    });

    it('throws error when canvas context is not available', () => {
      const canvas = document.createElement('canvas');
      jest.spyOn(canvas, 'getContext').mockReturnValue(null);

      expect(() => setupCanvas(canvas, 800, 600)).toThrow(
        'Could not get 2D context from canvas'
      );
    });

    it('accepts willReadFrequently parameter', () => {
      const canvas = createMockCanvas();
      const getContextSpy = jest.spyOn(canvas, 'getContext');

      setupCanvas(canvas, 800, 600, true);

      expect(getContextSpy).toHaveBeenCalledWith('2d', {
        willReadFrequently: true,
      });
    });
  });

  describe('getNodeHeight', () => {
    it('returns base height for node without columns', () => {
      const node = createMockNode('node1', 0);

      expect(getNodeHeight(node, false)).toBe(66);
    });

    it('returns increased height for node with columns', () => {
      const node = createMockNode('node1', 5);

      expect(getNodeHeight(node, true, 5)).toBe(286.25);
    });

    it('adds extra height for root node', () => {
      const node = createMockNode('node1', 0, true);

      expect(getNodeHeight(node, false)).toBe(76);
    });

    it('combines column and root node height adjustments', () => {
      const node = createMockNode('node1', 5, true);

      expect(getNodeHeight(node, true, 5)).toBe(296.25);
    });
  });

  describe('getEdgeCoordinates', () => {
    describe('validation', () => {
      it('returns null when source node is missing', () => {
        const edge = createMockEdge('edge1', 'node1', 'node2');
        const targetNode = createMockNode('node2');

        const result = getEdgeCoordinates(edge, undefined, targetNode);

        expect(result).toBeNull();
      });

      it('returns null when target node is missing', () => {
        const edge = createMockEdge('edge1', 'node1', 'node2');
        const sourceNode = createMockNode('node1');

        const result = getEdgeCoordinates(edge, sourceNode);

        expect(result).toBeNull();
      });

      it('returns null when source node width is missing', () => {
        const edge = createMockEdge('edge1', 'node1', 'node2');
        const sourceNode = createMockNode('node1');
        const targetNode = createMockNode('node2');
        sourceNode.width = undefined;

        const result = getEdgeCoordinates(edge, sourceNode, targetNode);

        expect(result).toBeNull();
      });

      it('returns null when source node height is missing', () => {
        const edge = createMockEdge('edge1', 'node1', 'node2');
        const sourceNode = createMockNode('node1');
        const targetNode = createMockNode('node2');
        sourceNode.height = undefined;

        const result = getEdgeCoordinates(edge, sourceNode, targetNode);

        expect(result).toBeNull();
      });

      it('returns null when target node dimensions are missing', () => {
        const edge = createMockEdge('edge1', 'node1', 'node2');
        const sourceNode = createMockNode('node1');
        const targetNode = createMockNode('node2');
        targetNode.width = undefined;

        const result = getEdgeCoordinates(edge, sourceNode, targetNode);

        expect(result).toBeNull();
      });
    });

    describe('entity lineage', () => {
      it('calculates coordinates for node-level lineage', () => {
        const edge = createMockEdge('edge1', 'node1', 'node2', false);
        const sourceNode = createMockNode('node1');
        sourceNode.position = { x: 0, y: 0 };
        const targetNode = createMockNode('node2');
        targetNode.position = { x: 500, y: 0 };

        const result = getEdgeCoordinates(edge, sourceNode, targetNode);

        // Y uses node.height (100) from createMockNode, so midpoint = 50
        expect(result).toEqual({
          sourceX: 400,
          sourceY: 50,
          targetX: 500,
          targetY: 50,
        });
      });

      it('calculates coordinates at different positions', () => {
        const edge = createMockEdge('edge1', 'node1', 'node2', false);
        const sourceNode = createMockNode('node1');
        sourceNode.position = { x: 100, y: 200 };
        const targetNode = createMockNode('node2');
        targetNode.position = { x: 600, y: 300 };

        const result = getEdgeCoordinates(edge, sourceNode, targetNode);

        expect(result).not.toBeNull();
        expect(result?.sourceX).toBe(500);
        expect(result?.sourceY).toBe(250); // 200 + min(58, 100/2)
        expect(result?.targetX).toBe(600);
        expect(result?.targetY).toBe(350); // 300 + min(58, 100/2)
      });
    });

    describe('column lineage', () => {
      const createNodeWithFlattenColumns = (
        id: string,
        columnCount: number
      ): Node => {
        const node = createMockNode(id, columnCount);
        node.data.node.flattenColumns = new Array(columnCount).fill({});

        return node;
      };

      it('calculates coordinates for column-level lineage', () => {
        const edge = createMockEdge('edge1', 'node1', 'node2', true);
        edge.sourceHandle = 'col1';
        edge.targetHandle = 'col2';

        const sourceNode = createNodeWithFlattenColumns('node1', 5);
        sourceNode.position = { x: 0, y: 0 };
        const targetNode = createNodeWithFlattenColumns('node2', 5);
        targetNode.position = { x: 500, y: 0 };

        const columnsInCurrentPages = new Map([
          ['node1', ['col1', 'col2']],
          ['node2', ['col1', 'col2']],
        ]);

        const result = getEdgeCoordinates(
          edge,
          sourceNode,
          targetNode,
          columnsInCurrentPages
        );

        expect(result).not.toBeNull();
        expect(result?.sourceX).toBe(400);
        expect(result?.targetX).toBe(500);
      });

      it('returns null when source handle not in current page', () => {
        const edge = createMockEdge('edge1', 'node1', 'node2', true);
        edge.sourceHandle = 'col1';
        edge.targetHandle = 'col2';

        const sourceNode = createNodeWithFlattenColumns('node1', 5);
        const targetNode = createNodeWithFlattenColumns('node2', 5);

        const columnsInCurrentPages = new Map([
          ['node1', ['col3']],
          ['node2', ['col2']],
        ]);

        const result = getEdgeCoordinates(
          edge,
          sourceNode,
          targetNode,
          columnsInCurrentPages
        );

        expect(result).toBeNull();
      });

      it('returns null when target handle not in current page', () => {
        const edge = createMockEdge('edge1', 'node1', 'node2', true);
        edge.sourceHandle = 'col1';
        edge.targetHandle = 'col2';

        const sourceNode = createNodeWithFlattenColumns('node1', 5);
        const targetNode = createNodeWithFlattenColumns('node2', 5);

        const columnsInCurrentPages = new Map([
          ['node1', ['col1']],
          ['node2', ['col4']],
        ]);

        const result = getEdgeCoordinates(
          edge,
          sourceNode,
          targetNode,
          columnsInCurrentPages
        );

        expect(result).toBeNull();
      });

      it('returns null when both handles not in current page', () => {
        const edge = createMockEdge('edge1', 'node1', 'node2', true);
        edge.sourceHandle = 'col1';
        edge.targetHandle = 'col2';

        const sourceNode = createNodeWithFlattenColumns('node1', 5);
        const targetNode = createNodeWithFlattenColumns('node2', 5);

        const columnsInCurrentPages = new Map([
          ['node1', ['col3']],
          ['node2', ['col4']],
        ]);

        const result = getEdgeCoordinates(
          edge,
          sourceNode,
          targetNode,
          columnsInCurrentPages
        );

        expect(result).toBeNull();
      });

      it('handles column at different indices correctly', () => {
        const edge = createMockEdge('edge1', 'node1', 'node2', true);
        edge.sourceHandle = 'col3';
        edge.targetHandle = 'col2';

        const sourceNode = createNodeWithFlattenColumns('node1', 5);
        sourceNode.position = { x: 0, y: 0 };
        const targetNode = createNodeWithFlattenColumns('node2', 5);
        targetNode.position = { x: 500, y: 0 };

        const columnsInCurrentPages = new Map([
          ['node1', ['col1', 'col2', 'col3']],
          ['node2', ['col1', 'col2', 'col3']],
        ]);

        const result = getEdgeCoordinates(
          edge,
          sourceNode,
          targetNode,
          columnsInCurrentPages
        );

        expect(result).not.toBeNull();
        expect(result?.sourceX).toBe(400);
        expect(result?.targetX).toBe(500);
      });

      it('ends a column edge inside one node on the right side of its target column', () => {
        const edge = createMockEdge('edge1', 'node1', 'node1', true);
        edge.sourceHandle = 'col1';
        edge.targetHandle = 'col2';

        const node = createNodeWithFlattenColumns('node1', 5);
        node.position = { x: 100, y: 0 };

        const result = getEdgeCoordinates(
          edge,
          node,
          node,
          new Map([['node1', ['col1', 'col2']]])
        );

        expect(result?.sourceX).toBe(500);
        expect(result?.targetX).toBe(500);
        expect(result?.targetY).toBeGreaterThan(result?.sourceY ?? 0);
      });

      it('falls back to entity lineage when columnsInCurrentPages not provided', () => {
        const edge = createMockEdge('edge1', 'node1', 'node2', true);
        const sourceNode = createMockNode('node1', 5);
        sourceNode.position = { x: 0, y: 0 };
        const targetNode = createMockNode('node2', 5);
        targetNode.position = { x: 500, y: 0 };

        const result = getEdgeCoordinates(edge, sourceNode, targetNode);

        expect(result).not.toBeNull();
        expect(result?.sourceX).toBe(400);
        expect(result?.targetX).toBe(500);
      });
    });

    describe('temp lineage nodes', () => {
      const createTempNode = (id: string, measuredHeight: number): Node => ({
        id,
        position: { x: 0, y: 0 },
        data: {
          node: {
            id,
            name: id,
            entityType: EntityType.TABLE,
            isTempTable: true,
            columns: [],
          },
          isRootNode: false,
        },
        width: 400,
        height: measuredHeight,
      });

      it('uses measured node.height for temp node entity-level edge', () => {
        const edge = createMockEdge('edge1', 'temp_staging', 'node2', false);
        const tempNode = createTempNode('temp_staging', 80);
        const targetNode = createMockNode('node2');
        targetNode.position = { x: 500, y: 0 };

        const result = getEdgeCoordinates(edge, tempNode, targetNode);

        expect(result).not.toBeNull();
        expect(result?.sourceY).toBe(29); // 0 + 58/2 (fixed height for temp nodes)
        expect(result?.targetY).toBe(50); // 0 + min(58, 100/2)
      });

      it('anchors edges at the handle height (min(58px, half the measured height))', () => {
        const edge = createMockEdge('edge1', 'node1', 'node2', false);
        const sourceNode = createMockNode('node1');
        sourceNode.height = 150;
        sourceNode.position = { x: 0, y: 100 };
        const targetNode = createMockNode('node2');
        targetNode.height = 200;
        targetNode.position = { x: 500, y: 100 };

        const result = getEdgeCoordinates(edge, sourceNode, targetNode);

        expect(result).not.toBeNull();
        expect(result?.sourceY).toBe(158); // 100 + min(58, 150/2)
        expect(result?.targetY).toBe(158); // 100 + min(58, 200/2)
      });
    });
  });

  describe('getEdgeBounds', () => {
    it('returns null when edge coordinates cannot be calculated', () => {
      const edge = createMockEdge('edge1', 'node1', 'node2');

      const result = getEdgeBounds(edge, undefined, undefined);

      expect(result).toBeNull();
    });

    it('calculates bounds with padding', () => {
      const edge = createMockEdge('edge1', 'node1', 'node2', false);
      const sourceNode = createMockNode('node1');
      sourceNode.position = { x: 0, y: 0 };
      const targetNode = createMockNode('node2');
      targetNode.position = { x: 500, y: 100 };

      const result = getEdgeBounds(edge, sourceNode, targetNode);

      expect(result).not.toBeNull();

      const bounds = result as NonNullable<typeof result>;

      expect(bounds.minX).toBeLessThan(351);
      expect(bounds.maxX).toBeGreaterThan(500);
      // sourceY = 50 (node.height=100 / 2), padding=50 → minY = 0
      expect(bounds.minY).toBe(0);
      expect(bounds.maxY).toBeGreaterThan(100);
    });
  });

  describe('getViewportBounds', () => {
    it('calculates viewport bounds from viewport transform', () => {
      const viewport: Viewport = { x: 100, y: 50, zoom: 1 };

      const result = getViewportBounds(viewport, 800, 600);

      expect(result).toEqual({
        minX: -100,
        maxX: 700,
        minY: -50,
        maxY: 550,
      });
    });

    it('accounts for zoom level', () => {
      const viewport: Viewport = { x: 0, y: 0, zoom: 2 };

      const result = getViewportBounds(viewport, 800, 600);

      expect(result).toEqual({
        minX: -0,
        maxX: 400,
        minY: -0,
        maxY: 300,
      });
    });
  });

  describe('boundsIntersect', () => {
    it('returns true for overlapping bounds', () => {
      const a: BoundingBox = { minX: 0, maxX: 100, minY: 0, maxY: 100 };
      const b: BoundingBox = { minX: 50, maxX: 150, minY: 50, maxY: 150 };

      expect(boundsIntersect(a, b)).toBe(true);
    });

    it('returns false for non-overlapping bounds', () => {
      const a: BoundingBox = { minX: 0, maxX: 100, minY: 0, maxY: 100 };
      const b: BoundingBox = { minX: 200, maxX: 300, minY: 200, maxY: 300 };

      expect(boundsIntersect(a, b)).toBe(false);
    });

    it('returns true for touching bounds', () => {
      const a: BoundingBox = { minX: 0, maxX: 100, minY: 0, maxY: 100 };
      const b: BoundingBox = { minX: 100, maxX: 200, minY: 100, maxY: 200 };

      expect(boundsIntersect(a, b)).toBe(true);
    });

    it('returns true when one bound contains another', () => {
      const a: BoundingBox = { minX: 0, maxX: 200, minY: 0, maxY: 200 };
      const b: BoundingBox = { minX: 50, maxX: 150, minY: 50, maxY: 150 };

      expect(boundsIntersect(a, b)).toBe(true);
    });
  });

  describe('isEdgeInViewport', () => {
    it('returns false when edge bounds cannot be calculated', () => {
      const edge = createMockEdge('edge1', 'node1', 'node2');
      const viewport: Viewport = { x: 0, y: 0, zoom: 1 };

      const result = isEdgeInViewport(
        edge,
        undefined,
        undefined,
        viewport,
        800,
        600,
        new Map()
      );

      expect(result).toBe(false);
    });

    it('returns true when edge is in viewport', () => {
      const edge = createMockEdge('edge1', 'node1', 'node2', false);
      const sourceNode = createMockNode('node1');
      sourceNode.position = { x: 100, y: 100 };
      const targetNode = createMockNode('node2');
      targetNode.position = { x: 300, y: 100 };
      const viewport: Viewport = { x: 0, y: 0, zoom: 1 };

      const result = isEdgeInViewport(
        edge,
        sourceNode,
        targetNode,
        viewport,
        800,
        600,
        new Map()
      );

      expect(result).toBe(true);
    });

    it('returns false for column lineage when handles not in current page', () => {
      const edge = createMockEdge('edge1', 'node1', 'node2', true);
      edge.sourceHandle = 'col1';
      edge.targetHandle = 'col2';

      const sourceNode = createMockNode('node1', 5);
      sourceNode.position = { x: 100, y: 100 };
      const targetNode = createMockNode('node2', 5);
      targetNode.position = { x: 300, y: 100 };
      const viewport: Viewport = { x: 0, y: 0, zoom: 1 };

      const columnsInCurrentPages = new Map([
        ['node1', ['col3']],
        ['node2', ['col4']],
      ]);

      const result = isEdgeInViewport(
        edge,
        sourceNode,
        targetNode,
        viewport,
        800,
        600,
        columnsInCurrentPages
      );

      expect(result).toBe(false);
    });
  });

  describe('hasSignificantViewportChange', () => {
    it('returns false for minimal changes', () => {
      const current: Viewport = { x: 100, y: 100, zoom: 1 };
      const previous: Viewport = { x: 100.05, y: 100.05, zoom: 1 };

      expect(hasSignificantViewportChange(current, previous)).toBe(false);
    });

    it('returns true for significant position change', () => {
      const current: Viewport = { x: 100, y: 100, zoom: 1 };
      const previous: Viewport = { x: 120, y: 100, zoom: 1 };

      expect(hasSignificantViewportChange(current, previous)).toBe(true);
    });

    it('returns true for significant zoom change', () => {
      const current: Viewport = { x: 100, y: 100, zoom: 1.5 };
      const previous: Viewport = { x: 100, y: 100, zoom: 1 };

      expect(hasSignificantViewportChange(current, previous)).toBe(true);
    });

    it('uses custom threshold', () => {
      const current: Viewport = { x: 100, y: 100, zoom: 1 };
      const previous: Viewport = { x: 105, y: 100, zoom: 1 };

      expect(hasSignificantViewportChange(current, previous, 10)).toBe(false);
      expect(hasSignificantViewportChange(current, previous, 1)).toBe(true);
    });
  });

  describe('transformPoint', () => {
    it('transforms point from canvas to screen coordinates', () => {
      const viewport: Viewport = { x: 50, y: 50, zoom: 2 };

      const result = transformPoint(100, 100, viewport);

      expect(result).toEqual({ x: 250, y: 250 });
    });

    it('handles negative viewport offset', () => {
      const viewport: Viewport = { x: -50, y: -50, zoom: 1 };

      const result = transformPoint(100, 100, viewport);

      expect(result).toEqual({ x: 50, y: 50 });
    });
  });

  describe('inverseTransformPoint', () => {
    it('transforms point from screen to canvas coordinates', () => {
      const viewport: Viewport = { x: 50, y: 50, zoom: 2 };

      const result = inverseTransformPoint(250, 250, viewport);

      expect(result).toEqual({ x: 100, y: 100 });
    });

    it('handles negative viewport offset', () => {
      const viewport: Viewport = { x: -50, y: -50, zoom: 1 };

      const result = inverseTransformPoint(50, 50, viewport);

      expect(result).toEqual({ x: 100, y: 100 });
    });
  });

  describe('drawArrowMarker', () => {
    it('draws arrow with correct transformations', () => {
      const canvas = createMockCanvas();
      const ctx = canvas.getContext('2d') as CanvasRenderingContext2D;

      drawArrowMarker(ctx, 100, 100, Math.PI / 4, '#000000');

      expect(ctx.save).toHaveBeenCalled();
      expect(ctx.translate).toHaveBeenCalledWith(100, 100);
      expect(ctx.rotate).toHaveBeenCalledWith(Math.PI / 4);
      expect(ctx.fill).toHaveBeenCalled();
      expect(ctx.stroke).toHaveBeenCalled();
      expect(ctx.restore).toHaveBeenCalled();
    });

    it('uses correct color', () => {
      const canvas = createMockCanvas();
      const ctx = canvas.getContext('2d') as CanvasRenderingContext2D;

      drawArrowMarker(ctx, 100, 100, 0, '#ff0000');

      expect(ctx.strokeStyle).toBe('#ff0000');
      expect(ctx.fillStyle).toBe('#ff0000');
    });
  });

  describe('getEdgeAngle', () => {
    it('calculates angle for horizontal edge', () => {
      const angle = getEdgeAngle(0, 0, 100, 0);

      expect(angle).toBe(0);
    });

    it('calculates angle for vertical edge', () => {
      const angle = getEdgeAngle(0, 0, 0, 100);

      expect(angle).toBe(Math.PI / 2);
    });

    it('calculates angle for diagonal edge', () => {
      const angle = getEdgeAngle(0, 0, 100, 100);

      expect(angle).toBeCloseTo(Math.PI / 4);
    });

    it('calculates negative angle', () => {
      const angle = getEdgeAngle(100, 100, 0, 0);

      expect(angle).toBeCloseTo((-3 * Math.PI) / 4);
    });
  });

  describe('getBezierEndTangentAngle', () => {
    it('extracts tangent from cubic bezier path', () => {
      const pathString = 'M 0,0 C 50,0 50,100 100,100';

      const angle = getBezierEndTangentAngle(pathString, 0, 0, 100, 100);

      expect(angle).toBeDefined();
      expect(typeof angle).toBe('number');
    });

    it('falls back to chord angle for invalid path', () => {
      const pathString = 'M 0,0 L 100,100';

      const angle = getBezierEndTangentAngle(pathString, 0, 0, 100, 100);

      expect(angle).toBeCloseTo(Math.PI / 4);
    });

    it('handles degenerate bezier', () => {
      const pathString = 'M 0,0 C 100,100 100,100 100,100';

      const angle = getBezierEndTangentAngle(pathString, 0, 0, 100, 100);

      expect(angle).toBeCloseTo(Math.PI / 4);
    });

    it('handles multiple bezier segments', () => {
      const pathString = 'M 0,0 C 25,0 25,25 50,50 C 75,75 75,100 100,100';

      const angle = getBezierEndTangentAngle(pathString, 0, 0, 100, 100);

      expect(angle).toBeDefined();
    });
  });

  describe('drawEdgesForExport', () => {
    const exportViewport: Viewport = { x: 10, y: 20, zoom: 0.5 };
    const imageWidth = 800;
    const imageHeight = 600;
    const padding = 20;
    const pixelRatio = 3;

    let mockCtx: Record<string, jest.Mock | string | number>;
    let mockCanvas: HTMLCanvasElement;

    beforeAll(() => {
      global.Path2D = jest.fn().mockImplementation((path?: string) => ({
        path,
      })) as unknown as typeof Path2D;
    });

    beforeEach(() => {
      mockCtx = {
        save: jest.fn(),
        restore: jest.fn(),
        scale: jest.fn(),
        translate: jest.fn(),
        rotate: jest.fn(),
        stroke: jest.fn(),
        fill: jest.fn(),
        beginPath: jest.fn(),
        moveTo: jest.fn(),
        lineTo: jest.fn(),
        closePath: jest.fn(),
        setLineDash: jest.fn(),
        strokeStyle: '',
        fillStyle: '',
        lineWidth: 0,
        lineCap: '',
        lineJoin: '',
        globalAlpha: 1,
        fillRect: jest.fn(),
      };

      mockCanvas = {
        width: 0,
        height: 0,
        getContext: jest.fn().mockReturnValue(mockCtx),
      } as unknown as HTMLCanvasElement;

      jest
        .spyOn(document, 'createElement')
        .mockImplementation((tag: string) => {
          if (tag === 'canvas') {
            return mockCanvas as unknown as HTMLElement;
          }

          return document.createElement(tag);
        });
    });

    afterEach(() => {
      jest.restoreAllMocks();
    });

    const makeNode = (id: string, x = 0, y = 0): Node => ({
      id,
      position: { x, y },
      data: { node: { columns: [] }, isRootNode: false },
      width: 400,
      height: 100,
    });

    const makeEdge = (
      id: string,
      source: string,
      target: string,
      isColumnLineage = false
      // eslint-disable-next-line sonarjs/no-identical-functions -- test helper; identical shape is coincidental
    ): Edge => ({
      id,
      source,
      target,
      data: { isColumnLineage },
    });

    it('sets canvas dimensions based on imageWidth, imageHeight, padding, and pixelRatio', () => {
      drawEdgesForExport(
        [],
        new Map(),
        exportViewport,
        imageWidth,
        imageHeight,
        padding,
        pixelRatio,
        new Map()
      );

      expect(mockCanvas.width).toBe((imageWidth + padding * 2) * pixelRatio);
      expect(mockCanvas.height).toBe((imageHeight + padding * 2) * pixelRatio);
    });

    it('applies pixelRatio scale then viewport translate then zoom scale', () => {
      drawEdgesForExport(
        [],
        new Map(),
        exportViewport,
        imageWidth,
        imageHeight,
        padding,
        pixelRatio,
        new Map()
      );

      const scaleCalls = (mockCtx.scale as jest.Mock).mock.calls;

      expect(scaleCalls[0]).toEqual([pixelRatio, pixelRatio]);
      expect(mockCtx.translate).toHaveBeenCalledWith(
        exportViewport.x + padding,
        exportViewport.y + padding
      );
      expect(scaleCalls[1]).toEqual([exportViewport.zoom, exportViewport.zoom]);
    });

    it('skips edge when source node is missing from nodeMap', () => {
      const edge = makeEdge('e1', 'node1', 'node2');
      const nodeMap = new Map([['node2', makeNode('node2')]]);

      drawEdgesForExport(
        [edge],
        nodeMap,
        exportViewport,
        imageWidth,
        imageHeight,
        padding,
        pixelRatio,
        new Map()
      );

      expect(mockCtx.stroke).not.toHaveBeenCalled();
    });

    it('skips edge when target node is missing from nodeMap', () => {
      const edge = makeEdge('e1', 'node1', 'node2');
      const nodeMap = new Map([['node1', makeNode('node1')]]);

      drawEdgesForExport(
        [edge],
        nodeMap,
        exportViewport,
        imageWidth,
        imageHeight,
        padding,
        pixelRatio,
        new Map()
      );

      expect(mockCtx.stroke).not.toHaveBeenCalled();
    });

    it('draws edge with lineWidth 2 for entity-level lineage', () => {
      const edge = makeEdge('e1', 'node1', 'node2', false);
      const nodeMap = new Map([
        ['node1', makeNode('node1', 0, 0)],
        ['node2', makeNode('node2', 500, 0)],
      ]);

      // Capture lineWidth at the moment the edge path is stroked (first stroke call).
      // drawArrowMarker later calls stroke again and may change lineWidth, so we
      // cannot rely on the final value.
      const lineWidthAtStroke: number[] = [];
      (mockCtx.stroke as jest.Mock).mockImplementation(() => {
        lineWidthAtStroke.push(mockCtx.lineWidth as number);
      });

      drawEdgesForExport(
        [edge],
        nodeMap,
        exportViewport,
        imageWidth,
        imageHeight,
        padding,
        pixelRatio,
        new Map()
      );

      expect(lineWidthAtStroke[0]).toBe(2);
    });

    it('draws edge with lineWidth 1 for column lineage', () => {
      const edge = makeEdge('e1', 'node1', 'node2', true);
      const nodeMap = new Map([
        ['node1', makeNode('node1', 0, 0)],
        ['node2', makeNode('node2', 500, 0)],
      ]);

      const lineWidthAtStroke: number[] = [];
      (mockCtx.stroke as jest.Mock).mockImplementation(() => {
        lineWidthAtStroke.push(mockCtx.lineWidth as number);
      });

      drawEdgesForExport(
        [edge],
        nodeMap,
        exportViewport,
        imageWidth,
        imageHeight,
        padding,
        pixelRatio,
        new Map()
      );

      expect(lineWidthAtStroke[0]).toBe(1);
    });

    it('uses dashed line for animated edges', () => {
      const edge: Edge = {
        ...makeEdge('e1', 'node1', 'node2'),
        animated: true,
      };
      const nodeMap = new Map([
        ['node1', makeNode('node1', 0, 0)],
        ['node2', makeNode('node2', 500, 0)],
      ]);

      drawEdgesForExport(
        [edge],
        nodeMap,
        exportViewport,
        imageWidth,
        imageHeight,
        padding,
        pixelRatio,
        new Map()
      );

      expect(mockCtx.setLineDash).toHaveBeenCalledWith([6, 4]);
    });

    it('resets line dash after drawing each edge', () => {
      const edge = makeEdge('e1', 'node1', 'node2');
      const nodeMap = new Map([
        ['node1', makeNode('node1', 0, 0)],
        ['node2', makeNode('node2', 500, 0)],
      ]);

      drawEdgesForExport(
        [edge],
        nodeMap,
        exportViewport,
        imageWidth,
        imageHeight,
        padding,
        pixelRatio,
        new Map()
      );

      const calls = (mockCtx.setLineDash as jest.Mock).mock.calls;
      const lastCall = calls[calls.length - 1];

      expect(lastCall).toEqual([[]]);
    });

    it('calls save and restore to isolate transform state', () => {
      drawEdgesForExport(
        [],
        new Map(),
        exportViewport,
        imageWidth,
        imageHeight,
        padding,
        pixelRatio,
        new Map()
      );

      expect(mockCtx.save).toHaveBeenCalledTimes(1);
      expect(mockCtx.restore).toHaveBeenCalledTimes(1);
    });

    it('returns canvas even when getContext returns null', () => {
      (mockCanvas.getContext as jest.Mock).mockReturnValueOnce(null);

      const result = drawEdgesForExport(
        [],
        new Map(),
        exportViewport,
        imageWidth,
        imageHeight,
        padding,
        pixelRatio,
        new Map()
      );

      expect(result).toBe(mockCanvas);
      expect(result).toBeInstanceOf(Object);
    });
  });

  describe('getLineagePngExportOptions', () => {
    const nodes = [
      {
        id: 'a',
        position: { x: 0, y: 0 },
        data: { node: { columns: [] }, isRootNode: false },
        width: 400,
        height: 100,
      },
      {
        id: 'b',
        position: { x: 1600, y: 900 },
        data: { node: { columns: [] }, isRootNode: false },
        width: 400,
        height: 100,
      },
    ] as Node[];
    const edges = [
      { id: 'a->b', source: 'a', target: 'b', data: {} },
    ] as Edge[];
    const setRenderAllNodes = jest.fn();
    const mockCtx = {
      save: jest.fn(),
      restore: jest.fn(),
      scale: jest.fn(),
      translate: jest.fn(),
      rotate: jest.fn(),
      stroke: jest.fn(),
      fill: jest.fn(),
      beginPath: jest.fn(),
      moveTo: jest.fn(),
      lineTo: jest.fn(),
      closePath: jest.fn(),
      setLineDash: jest.fn(),
    };
    const mockCanvas = {
      getContext: () => mockCtx,
    } as unknown as HTMLCanvasElement;
    const createElement = document.createElement.bind(document);

    beforeEach(() => {
      jest.clearAllMocks();
      global.Path2D = jest.fn() as unknown as typeof Path2D;
      jest
        .spyOn(document, 'createElement')
        .mockImplementation((tag: string) =>
          tag === 'canvas' ? mockCanvas : createElement(tag)
        );
      (useLineageStore.getState as jest.Mock).mockReturnValue({
        nodeFilterState: new Map(),
        columnsInCurrentPages: new Map(),
        setRenderAllNodes,
      });
    });

    afterEach(() => {
      jest.restoreAllMocks();
      (useLineageStore.getState as jest.Mock).mockReturnValue({
        nodeFilterState: new Map(),
      });
    });

    it('fits every node into the image the capture renders', () => {
      const imageWidth = 2000;
      const imageHeight = 1000;

      const { x, y, zoom } = getLineagePngExportOptions(
        nodes,
        edges
      ).getViewport(imageWidth, imageHeight);

      nodes.forEach(({ position, width, height }) => {
        expect(x + position.x * zoom).toBeGreaterThanOrEqual(0);
        expect(y + position.y * zoom).toBeGreaterThanOrEqual(0);
        expect(x + (position.x + (width ?? 0)) * zoom).toBeLessThanOrEqual(
          imageWidth
        );
        expect(y + (position.y + (height ?? 0)) * zoom).toBeLessThanOrEqual(
          imageHeight
        );
      });
    });

    it('draws no edge overlay without a frame', () => {
      expect(
        getLineagePngExportOptions(nodes, edges).renderEdgesOverlay(
          800,
          600,
          20,
          2,
          undefined
        )
      ).toBeNull();
    });

    it("draws the graph's edges in the frame it is given", () => {
      const viewport = { x: 10, y: 20, zoom: 0.5 };

      const overlay = getLineagePngExportOptions(
        nodes,
        edges
      ).renderEdgesOverlay(800, 600, 20, 2, viewport);

      expect(overlay).toBe(mockCanvas);
      expect(mockCtx.translate).toHaveBeenCalledWith(
        viewport.x + 20,
        viewport.y + 20
      );
      // One path per drawn edge; the arrow heads are drawn without one.
      expect(global.Path2D).toHaveBeenCalledTimes(edges.length);
    });

    it('mounts every node for the capture and unmounts them after', async () => {
      jest
        .spyOn(window, 'requestAnimationFrame')
        .mockImplementation((callback: FrameRequestCallback) => {
          callback(0);

          return 0;
        });
      const { beforeCapture, afterCapture } = getLineagePngExportOptions(
        nodes,
        edges
      );

      await beforeCapture();

      expect(setRenderAllNodes).toHaveBeenLastCalledWith(true);

      afterCapture();

      expect(setRenderAllNodes).toHaveBeenLastCalledWith(false);
    });
  });
});
