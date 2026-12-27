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
import type { Edge, Node } from 'reactflow';
import { NODE_WIDTH } from '../../constants/Lineage.constants';
import type { ArchitectureLayer } from '../../generated/configuration/lineageSettings';
import type {
  ArchitectureLayerMatcher,
  LayerSubject,
} from './architectureLayer.utils';

/**
 * "Group by layer": one column per architecture layer on the lineage canvas.
 * See ADR:2026-12-20-lineage-layered-layout-places-each-architecture-layer-in-its-own-elk-partition.
 */

/** Space between a column's nodes and its edges, in canvas pixels. */
export const ARCHITECTURE_LAYER_BAND_PADDING = 40;
/** Room above a column's top node for the layer name. */
export const ARCHITECTURE_LAYER_BAND_HEADER = 40;

const addTo = (map: Map<string, string[]>, key: string, value: string) => {
  const list = map.get(key);
  if (list) {
    list.push(value);
  } else {
    map.set(key, [value]);
  }
};

/**
 * Gives every node the partition of its nearest seed along `next`, by number
 * of hops. Seeds keep their own partition, and at equal distance the lower
 * partition wins.
 */
const spreadPartitions = (
  seeds: Map<string, number>,
  next: Map<string, string[]>
): Map<string, number> => {
  const reached = new Map(seeds);
  let frontier = [...seeds.entries()];

  while (frontier.length > 0) {
    const candidates = new Map<string, number>();

    frontier.forEach(([id, partition]) =>
      (next.get(id) ?? []).forEach((neighbour) => {
        if (!reached.has(neighbour)) {
          candidates.set(
            neighbour,
            Math.min(candidates.get(neighbour) ?? partition, partition)
          );
        }
      })
    );

    candidates.forEach((partition, id) => reached.set(id, partition));
    frontier = [...candidates.entries()];
  }

  return reached;
};

/**
 * The column of every canvas node when the canvas is grouped by layer. A node
 * with a layer gets its layer's position. A node with none gets the column of
 * its nearest layered upstream node, else of its nearest layered downstream
 * node, else the first column. Column edges are left out: their table edge
 * joins the same nodes.
 */
export const getArchitectureLayerPartitions = (
  nodes: Node[],
  edges: Edge[],
  matchLayer: ArchitectureLayerMatcher
): Map<string, number> => {
  const nodeIds = new Set(nodes.map((node) => node.id));
  const downstream = new Map<string, string[]>();
  const upstream = new Map<string, string[]>();

  edges.forEach((edge) => {
    if (
      edge.data?.isColumnLineage ||
      !nodeIds.has(edge.source) ||
      !nodeIds.has(edge.target)
    ) {
      return;
    }
    addTo(downstream, edge.source, edge.target);
    addTo(upstream, edge.target, edge.source);
  });

  const layered = new Map<string, number>();
  nodes.forEach((node) => {
    const match = matchLayer(node.data?.node);
    if (match) {
      layered.set(node.id, match.index);
    }
  });

  // Spreading downstream from layered nodes finds, for each node, its nearest
  // layered upstream node; spreading upstream finds the nearest downstream one.
  const fromUpstream = spreadPartitions(layered, downstream);
  const fromDownstream = spreadPartitions(layered, upstream);

  return new Map(
    nodes.map((node) => [
      node.id,
      fromUpstream.get(node.id) ?? fromDownstream.get(node.id) ?? 0,
    ])
  );
};

export interface ArchitectureLayerBand {
  /** Position of the layer, and of its column. */
  index: number;
  layer: ArchitectureLayer;
  x: number;
  y: number;
  width: number;
  height: number;
}

/**
 * The column drawn behind each layer, in canvas coordinates. A column spans
 * the nodes the layout put in it, and every column spans the full height of
 * the graph, so they read as columns. A column is drawn only when one of its
 * nodes has its layer: a column holding only unlayered nodes gets none.
 */
export const getArchitectureLayerBands = (
  nodes: Node[],
  partitions: Map<string, number>,
  layers: ArchitectureLayer[],
  matchLayer: ArchitectureLayerMatcher
): ArchitectureLayerBand[] => {
  const placed = nodes.filter((node) => partitions.has(node.id));
  if (placed.length === 0) {
    return [];
  }

  const top = Math.min(...placed.map((node) => node.position.y));
  const bottom = Math.max(
    ...placed.map((node) => node.position.y + (node.height ?? 0))
  );

  const columns = new Map<number, { left: number; right: number }>();
  const withOwnLayer = new Set<number>();

  placed.forEach((node) => {
    const index = partitions.get(node.id) as number;
    const left = node.position.x;
    const right = left + (node.width ?? NODE_WIDTH);
    const column = columns.get(index);

    columns.set(index, {
      left: Math.min(column?.left ?? left, left),
      right: Math.max(column?.right ?? right, right),
    });
    if (matchLayer(node.data?.node)?.index === index) {
      withOwnLayer.add(index);
    }
  });

  return [...columns.entries()]
    .filter(([index]) => withOwnLayer.has(index) && layers[index])
    .sort(([a], [b]) => a - b)
    .map(([index, { left, right }]) => ({
      index,
      layer: layers[index],
      x: left - ARCHITECTURE_LAYER_BAND_PADDING,
      y: top - ARCHITECTURE_LAYER_BAND_PADDING - ARCHITECTURE_LAYER_BAND_HEADER,
      width: right - left + 2 * ARCHITECTURE_LAYER_BAND_PADDING,
      height:
        bottom -
        top +
        2 * ARCHITECTURE_LAYER_BAND_PADDING +
        ARCHITECTURE_LAYER_BAND_HEADER,
    }));
};

/** Each asset's layer position, or -1 when it has no layer, keyed by asset id. */
export const getLayerIndexById = (
  assets: Array<(LayerSubject & { id?: string }) | undefined>,
  matchLayer: ArchitectureLayerMatcher
): Map<string, number> => {
  const byId = new Map<string, number>();
  assets.forEach((asset) => {
    // An empty lineage response has no entity.
    if (asset?.id) {
      byId.set(asset.id, matchLayer(asset)?.index ?? -1);
    }
  });

  return byId;
};

/**
 * Whether an asset in both maps now has another layer, for example after its
 * tags were edited. Assets added or removed do not count: loading more nodes
 * lays the graph out by itself.
 */
export const hasAssetChangedLayer = (
  before: Map<string, number>,
  after: Map<string, number>
): boolean => {
  for (const [id, index] of after) {
    const previous = before.get(id);
    if (previous !== undefined && previous !== index) {
      return true;
    }
  }

  return false;
};
