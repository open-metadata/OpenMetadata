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
} from 'elkjs/lib/elk-api.js';
import { createElkWorker } from './ELKWorker';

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

/** A layout that a newer `layoutLatestGraph` call replaced before it finished. */
export class LayoutCancelledError extends Error {
  constructor() {
    super('ELK layout replaced by a newer one');
    this.name = 'LayoutCancelledError';
  }
}

class ELKLayout {
  static elk: ELK;
  static latestElk?: ELK;
  static cancelLatest?: () => void;
  static layoutOptions: LayoutOptions = {
    'elk.algorithm': 'layered',
    'elk.direction': 'RIGHT',
    // React Flow draws the edges and reads only node positions from ELK.
    // Orthogonal routing (the default) spends about half of a dense graph's
    // layout time on edge bends nobody sees.
    'elk.edgeRouting': 'POLYLINE',
    'elk.spacing.componentComponent': '180',
    'elk.spacing.edgeEdge': '24',
    'elk.spacing.edgeNode': '48',
    'elk.spacing.nodeNode': '110',
    'elk.layered.crossingMinimization.strategy': 'LAYER_SWEEP',
    'elk.layered.crossingMinimization.semiInteractive': 'true',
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
      this.elk = new ELKGraph({ workerFactory: createElkWorker });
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
    return ELKLayout.getElk().layout(
      ELKLayout.toGraph(nodes, edges, layoutOptions)
    );
  }

  /** Rejects the running `layoutLatestGraph` call and ends its worker. */
  static cancelRunning() {
    if (ELKLayout.cancelLatest) {
      ELKLayout.cancelLatest();
      ELKLayout.cancelLatest = undefined;
      ELKLayout.latestElk?.terminateWorker();
      ELKLayout.latestElk = undefined;
    }
  }

  /**
   * Like `layoutGraph`, but only the newest call is wanted: a call made while
   * an older one is still running rejects the older one with
   * `LayoutCancelledError` and ends its worker, so the newer layout starts at
   * once instead of queueing behind work nobody will draw. Runs on its own
   * worker, so it never ends a `layoutGraph` call.
   */
  static async layoutLatestGraph(
    nodes: ElkNode[],
    edges: ElkExtendedEdge[],
    layoutOptions?: LayoutOptions
  ) {
    ELKLayout.cancelRunning();
    ELKLayout.latestElk ??= new ELKGraph({ workerFactory: createElkWorker });

    let cancel = () => undefined as void;
    const cancelled = new Promise<never>((_, reject) => {
      cancel = () => reject(new LayoutCancelledError());
    });
    ELKLayout.cancelLatest = cancel;

    try {
      return await Promise.race([
        ELKLayout.latestElk.layout(
          ELKLayout.toGraph(nodes, edges, layoutOptions)
        ),
        cancelled,
      ]);
    } finally {
      if (ELKLayout.cancelLatest === cancel) {
        ELKLayout.cancelLatest = undefined;
      }
    }
  }

  private static toGraph(
    nodes: ElkNode[],
    edges: ElkExtendedEdge[],
    layoutOptions?: LayoutOptions
  ): ElkNode {
    return {
      id: 'root',
      layoutOptions: layoutOptions
        ? { ...ELKLayout.layoutOptions, ...layoutOptions }
        : ELKLayout.layoutOptions,
      children: nodes,
      edges: collapseParallelEdges(edges),
    };
  }
}

export default ELKLayout;
