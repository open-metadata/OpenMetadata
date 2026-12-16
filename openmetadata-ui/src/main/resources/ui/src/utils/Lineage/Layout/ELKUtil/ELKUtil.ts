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
import ELKGraph, {
  ELK,
  ElkExtendedEdge,
  ElkNode,
  LayoutOptions,
} from 'elkjs/lib/elk.bundled.js';

const collapseParallelEdges = (edges: ElkExtendedEdge[]) => {
  const seen = new Set<string>();

  return edges.filter((edge) => {
    const key = `${edge.sources.join(',')}->${edge.targets.join(',')}`;
    if (seen.has(key)) {
      return false;
    }
    seen.add(key);

    return true;
  });
};

// ELK's model-order pass grows about cubically with the nodes in a layer and
// elk.bundled.js runs on the main thread: PREFER_NODES takes 0.65 s at 241
// nodes, 38 s at 931 and minutes at 2,551, freezing the tab. Above this size the
// name order of ADR:2026-12-15-lineage-children-page-and-draw-in-name-then-fqnhash-order
// is dropped.
// ponytail: big graphs lose name order; sort siblings after layout, or run ELK
// in a worker, if that matters.
export const MAX_NODES_FOR_MODEL_ORDER = 250;

const LARGE_GRAPH_LAYOUT_OPTIONS: LayoutOptions = {
  'elk.layered.considerModelOrder.strategy': 'NONE',
  'elk.layered.crossingMinimization.semiInteractive': 'true',
};

class ELKLayout {
  static elk: ELK;
  static layoutOptions: LayoutOptions = {
    'elk.algorithm': 'layered',
    'elk.direction': 'RIGHT',
    'elk.spacing.componentComponent': '180',
    'elk.spacing.edgeEdge': '24',
    'elk.spacing.edgeNode': '48',
    'elk.spacing.nodeNode': '110',
    'elk.layered.crossingMinimization.strategy': 'LAYER_SWEEP',
    'elk.layered.considerModelOrder.strategy': 'PREFER_NODES',
    'elk.layered.mergeEdges': 'false',
    'elk.layered.nodePlacement.bk.fixedAlignment': 'BALANCED',
    'elk.layered.nodePlacement.strategy': 'BRANDES_KOEPF',
    'elk.layered.spacing.edgeEdgeBetweenLayers': '32',
    'elk.layered.spacing.edgeNodeBetweenLayers': '56',
    'elk.layered.spacing.nodeNodeBetweenLayers': '280',
    'elk.layered.thoroughness': '8',
    'elk.partitioning.activate': 'false',
  };

  constructor() {}

  static getElk() {
    if (!this.elk) {
      this.elk = new ELKGraph();
    }

    return this.elk;
  }

  /**
   * Lays out `nodes` with at most one ELK edge per source/target pair.
   *
   * Column-level lineage arrives as one edge per column mapping, so two wide
   * tables can share hundreds of parallel edges. Node placement only needs to
   * know that the two nodes are connected, while ELK routes every parallel
   * edge separately: 151 tables with 50 mapped columns per link exhausted a
   * 4 GB heap (#34904). Callers read node positions only, so the returned
   * graph's `edges` are the collapsed set.
   */
  static async layoutGraph(
    nodes: ElkNode[],
    edges: ElkExtendedEdge[],
    layoutOptions?: LayoutOptions
  ) {
    const sizeOptions =
      nodes.length > MAX_NODES_FOR_MODEL_ORDER
        ? LARGE_GRAPH_LAYOUT_OPTIONS
        : {};

    return ELKLayout.getElk().layout({
      id: 'root',
      layoutOptions: {
        ...this.layoutOptions,
        ...layoutOptions,
        ...sizeOptions,
      },
      children: nodes,
      edges: collapseParallelEdges(edges),
    });
  }
}

export default ELKLayout;
