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

import type {
  ElkExtendedEdge,
  ElkNode,
  LayoutOptions,
} from 'elkjs/lib/elk.bundled.js';
import type { Edge, Node } from 'reactflow';
import { NODE_WIDTH } from '../../../constants/Lineage.constants';
import { EntityLineageNodeType } from '../../../enums/entity.enum';
import { LineageLayer } from '../../../generated/settings/settings';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useLineageStore } from '../../../hooks/useLineageStore';
import { getNodeHeight } from '../../CanvasUtils';
import { getArchitectureLayerMatcher } from '../architectureLayer.utils';
import { getArchitectureLayerPartitions } from '../architectureLayerLayout.utils';

/**
 * Lazy boundary for the ELK engine.
 *
 * elkjs is ~1.37MB in the built bundle and this is the only module that needs
 * it. Loading it here — rather than at module scope — keeps it out of whatever
 * chunk imports this file. `LineageProvider` is statically imported by eight
 * lineage components, so a top-level import would put the engine in the shared
 * chunk that every authenticated route pulls, including glossary pages that
 * render with G6/antv-dagre and never call ELK.
 */
const loadElkLayout = async () => (await import('./ELKUtil/ELKUtil')).default;

const isLoadMoreNode = (node: Node) =>
  node.type === EntityLineageNodeType.LOAD_MORE;

// Binary order, like the server's keyword sort; localeCompare would disagree
// with it on accented and other non-ASCII names.
const compareCodePoints = (a: string, b: string) =>
  a < b ? -1 : Number(a > b);

/**
 * ELK keeps this input order among nodes it can place equally well (it still
 * minimises crossings first). It matches how the server pages a node's children
 * (lower-cased name, then fqnHash), so a "Load more" page lands after the
 * children already shown, and each parent's "Load more" ends its group
 * (ADR:2026-12-15-lineage-children-page-and-draw-in-name-then-fqnhash-order).
 */
const compareNodesForLayout = (a: Node, b: Node) =>
  Number(isLoadMoreNode(a)) - Number(isLoadMoreNode(b)) ||
  compareCodePoints(
    (a.data?.node?.name ?? '').toLowerCase(),
    (b.data?.node?.name ?? '').toLowerCase()
  ) ||
  compareCodePoints(
    a.data?.node?.fqnHash ?? a.data?.node?.fullyQualifiedName ?? '',
    b.data?.node?.fqnHash ?? b.data?.node?.fullyQualifiedName ?? ''
  );

const NO_PARTITIONS = new Map<string, number>();

/**
 * Each node's column when the canvas is grouped by architecture layer, or
 * `undefined` when it is not: grouping needs the toggle, the Architecture
 * Layer overlay and at least one configured layer.
 */
const getGroupingPartitions = (nodes: Node[], edges: Edge[]) => {
  const { isGroupedByArchitectureLayer, activeLayer } =
    useLineageStore.getState();
  const layers =
    useApplicationStore.getState().appPreferences?.lineageConfig
      ?.architectureLayers ?? [];

  if (
    !isGroupedByArchitectureLayer ||
    !activeLayer.includes(LineageLayer.ArchitectureLayer) ||
    layers.length === 0
  ) {
    return undefined;
  }

  return getArchitectureLayerPartitions(
    nodes,
    edges,
    getArchitectureLayerMatcher(layers)
  );
};

// ELK options for a grouped layout: partitions run left to right.
// Partitions make ELK's default network-simplex layering and its crossing
// minimization much slower: on a 500-node lineage graph the grouped layout
// took about 7 times as long as the plain one. Longest-path layering and a
// lower thoroughness bring it to about 2 times; partitions still keep the
// layers in order. Measurements:
// ADR:2026-12-20-lineage-layered-layout-places-each-architecture-layer-in-its-own-elk-partition
const GROUPED_LAYOUT_OPTIONS: LayoutOptions = {
  'elk.partitioning.activate': 'true',
  'elk.layered.layering.strategy': 'LONGEST_PATH',
  'elk.layered.thoroughness': '2',
};

export const getELKLayoutedElements = async (
  nodes: Node[],
  edges: Edge[],
  columnsHavingLineage: Map<string, Set<string>> = new Map()
) => {
  const { nodeFilterState, isColumnLevelLineage } = useLineageStore.getState();
  const partitions = getGroupingPartitions(nodes, edges);
  const elkNodes: ElkNode[] = [...nodes]
    .sort(compareNodesForLayout)
    .map((node) => {
      const isColumnOnlyFilterActive =
        (isColumnLevelLineage || nodeFilterState.get(node.id)) ?? false;
      const columns = columnsHavingLineage.get(node.id)?.size ?? 0;

      const nodeHeight = getNodeHeight(node, isColumnOnlyFilterActive, columns);

      return {
        id: node.id,
        width: NODE_WIDTH,
        height: nodeHeight,
        ...(partitions && {
          layoutOptions: {
            'elk.partitioning.partition': String(partitions.get(node.id) ?? 0),
          },
        }),
      };
    });

  const elkEdges: ElkExtendedEdge[] = edges.map((edge) => ({
    id: edge.id,
    sources: [edge.source],
    targets: [edge.target],
  }));

  try {
    const ELKLayout = await loadElkLayout();
    const layoutedGraph = await ELKLayout.layoutGraph(
      elkNodes,
      elkEdges,
      partitions ? GROUPED_LAYOUT_OPTIONS : undefined
    );
    useLineageStore
      .getState()
      .setArchitectureLayerPartitions(partitions ?? NO_PARTITIONS);
    const layoutedMap = new Map(
      (layoutedGraph?.children ?? []).map((n) => [n.id, n])
    );
    const updatedNodes: Node[] = nodes.map((node) => {
      const layoutedNode = layoutedMap.get(node.id);

      return {
        ...node,
        position: { x: layoutedNode?.x ?? 0, y: layoutedNode?.y ?? 0 },
        height: layoutedNode?.height ?? node.height,
        hidden: false,
      };
    });

    return { nodes: updatedNodes, edges: edges ?? [] };
  } catch (error) {
    // eslint-disable-next-line no-console
    console.error('Error occurred while layouting graph:', error);
    // Nothing is drawn, so no layer columns either.
    useLineageStore.getState().setArchitectureLayerPartitions(NO_PARTITIONS);

    return { nodes: [], edges: [] };
  }
};

export const positionNodesUsingElk = async (
  nodes: Node[],
  edges: Edge[],
  columnsHavingLineage: Map<string, Set<string>>
) => {
  const obj = await getELKLayoutedElements(nodes, edges, columnsHavingLineage);

  return obj;
};
