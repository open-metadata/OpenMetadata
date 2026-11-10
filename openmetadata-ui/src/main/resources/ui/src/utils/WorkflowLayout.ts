/*
 *  Copyright 2025 Collate.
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

import dagre from '@dagrejs/dagre';
import { Edge, Node, Position } from 'reactflow';

const NODE_WIDTH = 264;
const NODE_HEIGHT = 100;

export interface NodeSize {
  width: number;
  height: number;
}

export const applyFlowchartLayout = (
  nodes: Node[],
  edges: Edge[],
  getNodeSize: (node: Node) => NodeSize = () => ({
    width: NODE_WIDTH,
    height: NODE_HEIGHT,
  })
): { nodes: Node[]; edges: Edge[] } => {
  if (nodes.length === 0) {
    return { nodes, edges };
  }

  const dagreGraph = new dagre.graphlib.Graph();
  dagreGraph.setDefaultEdgeLabel(() => ({}));
  dagreGraph.setGraph({
    rankdir: 'LR',
    nodesep: 100,
    ranksep: 150,
    edgesep: 40,
  });

  nodes.forEach((node) => {
    // dagre writes x/y/rank into the label it is given
    dagreGraph.setNode(node.id, { ...getNodeSize(node) });
  });

  edges.forEach((edge) => {
    dagreGraph.setEdge(edge.source, edge.target);
  });

  dagre.layout(dagreGraph);

  const layoutedNodes = nodes.map((node) => {
    const dagreNode = dagreGraph.node(node.id);
    const { width, height } = getNodeSize(node);

    return {
      ...node,
      position: {
        x: dagreNode.x - width / 2,
        y: dagreNode.y - height / 2,
      },
      sourcePosition: Position.Right,
      targetPosition: Position.Left,
    };
  });

  return { nodes: layoutedNodes, edges };
};
