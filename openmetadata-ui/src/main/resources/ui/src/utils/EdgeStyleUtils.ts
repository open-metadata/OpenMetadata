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
import type { Edge } from 'reactflow';

export interface EdgeStyle {
  stroke: string;
  opacity: number;
  strokeWidth: number;
}

export interface LineageEdgeColors {
  primary: string;
  columnHighlight: string;
  dqHighlight: string;
  /** Edges that go against the architecture layer order. */
  layerOrderWarning?: string;
  labelBackground: string;
  labelBorder?: string;
  labelText: string;
}

const EDGE_STYLE_CACHE_MAX = 1_000;
const edgeStyleCache = new Map<string, EdgeStyle>();
let cachedColorSignature = '';

function calculateEdgeStyle(
  edge: Edge,
  isNodeTraced: boolean,
  hasTracedContext: boolean,
  dqHighlightedEdges: Set<string>,
  selectedColumn: string | undefined,
  colors: LineageEdgeColors,
  isColumnLineage: boolean,
  isColumnHighlighted: boolean,
  isEdgeHovered?: boolean
): EdgeStyle {
  let stroke = isEdgeHovered ? colors.primary : 'rgba(177, 177, 183)';
  let opacity = 1;
  const strokeWidth = 2;

  if (isNodeTraced) {
    stroke = colors.primary;
  } else if (hasTracedContext) {
    opacity = 0.3;
  }

  if (isColumnLineage && isColumnHighlighted) {
    stroke = selectedColumn ? colors.columnHighlight : colors.primary;
    opacity = 1;
  }

  if (dqHighlightedEdges.has(edge.id)) {
    stroke = colors.dqHighlight;
    opacity = 1;
  }

  return {
    stroke,
    opacity,
    strokeWidth,
  };
}

function isEdgeNodeTraced(edge: Edge, tracedNodes: Set<string>): boolean {
  const fromEntityId = edge.data?.edge?.fromEntity?.id;
  const toEntityId = edge.data?.edge?.toEntity?.id;

  return Boolean(
    fromEntityId &&
      toEntityId &&
      tracedNodes.has(fromEntityId) &&
      tracedNodes.has(toEntityId)
  );
}

function getStyleCacheKey(
  edgeId: string,
  isNodeTraced: boolean,
  hasTracedContext: boolean,
  dqHighlightedEdgesHas: boolean,
  selectedColumn: string | undefined,
  isColumnHighlighted: boolean,
  isHoveredEdge?: boolean
): string {
  return `${edgeId}-${isNodeTraced}-${hasTracedContext}-${dqHighlightedEdgesHas}-${selectedColumn}-${isColumnHighlighted}-${isHoveredEdge}`;
}

export function computeEdgeStyle(
  edge: Edge,
  tracedNodes: Set<string>,
  tracedColumns: Set<string>,
  dqHighlightedEdges: Set<string>,
  selectedColumn: string | undefined,
  colors: LineageEdgeColors,
  isColumnLineage: boolean,
  sourceHandle?: string | null,
  targetHandle?: string | null,
  isEdgeHovered?: boolean
): EdgeStyle {
  // Cache keys don't encode colors, so drop cached styles when the resolved
  // colors change (e.g. the user updates the brand/custom theme) to avoid
  // repainting stale strokes.
  const colorSignature = `${colors.primary}|${colors.columnHighlight}|${colors.dqHighlight}|${colors.labelBackground}|${colors.labelText}`;
  if (colorSignature !== cachedColorSignature) {
    edgeStyleCache.clear();
    cachedColorSignature = colorSignature;
  }

  const isNodeTraced = isEdgeNodeTraced(edge, tracedNodes);

  const isColumnHighlighted =
    isColumnLineage && tracedColumns.size > 0
      ? (() => {
          return (
            tracedColumns.has(sourceHandle ?? '') &&
            tracedColumns.has(targetHandle ?? '')
          );
        })()
      : false;

  const hasTracedContext = tracedNodes.size > 0 || tracedColumns.size > 0;

  const cacheKey = getStyleCacheKey(
    edge.id,
    isNodeTraced,
    hasTracedContext,
    dqHighlightedEdges.has(edge.id),
    selectedColumn,
    isColumnHighlighted,
    isEdgeHovered
  );

  const cachedStyle = edgeStyleCache.get(cacheKey);
  if (cachedStyle) {
    edgeStyleCache.delete(cacheKey);
    edgeStyleCache.set(cacheKey, cachedStyle);

    return cachedStyle;
  }

  const style = calculateEdgeStyle(
    edge,
    isNodeTraced,
    hasTracedContext,
    dqHighlightedEdges,
    selectedColumn,
    colors,
    isColumnLineage,
    isColumnHighlighted,
    isEdgeHovered
  );

  if (edgeStyleCache.size >= EDGE_STYLE_CACHE_MAX) {
    const oldestKey = edgeStyleCache.keys().next().value;
    if (oldestKey !== undefined) {
      edgeStyleCache.delete(oldestKey);
    }
  }
  edgeStyleCache.set(cacheKey, style);

  return style;
}

export function clearEdgeStyleCache(): void {
  edgeStyleCache.clear();
}

export type EdgeVisualState = 'traced' | 'dimmed' | 'hidden' | 'default';

function getColumnLineageEdgeState(
  edge: Edge,
  tracedColumns: Set<string>,
  inColumnMode: boolean,
  inNodeMode: boolean
): EdgeVisualState {
  if (inColumnMode) {
    const isColumnHighlighted =
      tracedColumns.has(edge.sourceHandle ?? '') &&
      tracedColumns.has(edge.targetHandle ?? '');

    return isColumnHighlighted ? 'traced' : 'hidden';
  }
  if (inNodeMode) {
    return 'hidden';
  }

  return 'default';
}

// Node-click and column-click are mutually exclusive tracing modes
// (LineageProvider clears the other set when either fires), so we can key
// off which set is non-empty to decide the current mode.
export function computeEdgeVisualState(
  edge: Edge,
  tracedNodes: Set<string>,
  tracedColumns: Set<string>
): EdgeVisualState {
  const isColumnLineage = Boolean(edge.data?.isColumnLineage);
  const inColumnMode = tracedColumns.size > 0;
  const inNodeMode = tracedNodes.size > 0;

  if (isColumnLineage) {
    return getColumnLineageEdgeState(
      edge,
      tracedColumns,
      inColumnMode,
      inNodeMode
    );
  }

  if (inColumnMode) {
    return 'dimmed';
  }
  if (inNodeMode) {
    return isEdgeNodeTraced(edge, tracedNodes) ? 'traced' : 'dimmed';
  }

  return 'default';
}

export function invalidateEdgeStyles(affectedEdgeIds: string[]): void {
  affectedEdgeIds.forEach((id) => {
    const keysToDelete: string[] = [];
    edgeStyleCache.forEach((_, key) => {
      if (key.startsWith(`${id}-`)) {
        keysToDelete.push(key);
      }
    });
    keysToDelete.forEach((key) => edgeStyleCache.delete(key));
  });
}

/**
 * A layer-order warning is drawn wider as well as in its own colour, so it
 * does not depend on colour alone. Dashes already mean an edge has a pipeline.
 */
export const LAYER_ORDER_WARNING_STROKE_WIDTH = 4;

export interface LayerOrderWarningContext {
  colors: LineageEdgeColors;
  dqHighlightedEdges: Set<string>;
  layerOrderIssueEdges?: Set<string>;
  tracedNodes: Set<string>;
  tracedColumns: Set<string>;
  /** Hovered or selected edges, drawn in their own emphasis colour. */
  emphasisedEdgeIds: (string | undefined)[];
}

/**
 * Restyles an edge that goes against the architecture layer order: wider, and
 * in the warning colour unless the edge is hovered, selected or traced, where
 * the emphasis colour stays. The opacity is kept, so tracing still dims the
 * edge. A failing data quality highlight outranks the warning.
 * See ADR:2026-12-02-lineage-architecture-layers-are-ordered-groups-matched-by-fqn-or-tag.
 */
export const withLayerOrderWarning = (
  style: EdgeStyle,
  edge: Edge,
  context: LayerOrderWarningContext
): EdgeStyle => {
  if (
    !context.layerOrderIssueEdges?.has(edge.id) ||
    context.dqHighlightedEdges.has(edge.id)
  ) {
    return style;
  }

  const isEmphasised =
    context.emphasisedEdgeIds.includes(edge.id) ||
    computeEdgeVisualState(edge, context.tracedNodes, context.tracedColumns) ===
      'traced';

  return {
    ...style,
    stroke: isEmphasised
      ? style.stroke
      : context.colors.layerOrderWarning ?? style.stroke,
    strokeWidth: Math.max(style.strokeWidth, LAYER_ORDER_WARNING_STROKE_WIDTH),
  };
};
