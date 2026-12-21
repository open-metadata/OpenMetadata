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

type GraphNode = { id: string };
type GraphEdge = { source: string; target: string };

const appendAdjacency = (
  map: Map<string, string[]>,
  key: string,
  neighbor: string
): void => {
  const list = map.get(key);
  if (list) {
    list.push(neighbor);
  } else {
    map.set(key, [neighbor]);
  }
};

const collectReachableNodeIds = (
  startId: string,
  adjacency: Map<string, string[]>,
  visited: Set<string>
): void => {
  const queue = [startId];
  let index = 0;

  while (index < queue.length) {
    const neighbors = adjacency.get(queue[index++]);
    for (const neighborId of neighbors ?? []) {
      if (!visited.has(neighborId)) {
        visited.add(neighborId);
        queue.push(neighborId);
      }
    }
  }
};

/**
 * Ids of every drawn node upstream or downstream of `selectedId`, itself
 * included, in O(N + E). Edges touching a node that is not drawn are ignored.
 */
export const getTracedNodeIds = (
  selectedId: string,
  nodes: GraphNode[],
  edges: GraphEdge[]
): Set<string> => {
  const nodeIds = new Set(nodes.map((node) => node.id));
  const incomingByTarget = new Map<string, string[]>();
  const outgoingBySource = new Map<string, string[]>();

  for (const edge of edges) {
    if (nodeIds.has(edge.source) && nodeIds.has(edge.target)) {
      appendAdjacency(incomingByTarget, edge.target, edge.source);
      appendAdjacency(outgoingBySource, edge.source, edge.target);
    }
  }

  // Each direction keeps its own visited set: in a cycle the upstream walk
  // reaches downstream nodes too, and a shared set would stop the downstream
  // walk from expanding them.
  const upstream = new Set<string>([selectedId]);
  const downstream = new Set<string>([selectedId]);
  collectReachableNodeIds(selectedId, incomingByTarget, upstream);
  collectReachableNodeIds(selectedId, outgoingBySource, downstream);

  return new Set([...upstream, ...downstream]);
};
