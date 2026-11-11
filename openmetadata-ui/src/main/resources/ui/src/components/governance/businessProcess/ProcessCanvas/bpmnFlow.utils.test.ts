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

import { BpmnModel } from './bpmn.types';
import { toFlowGraph } from './bpmnFlow.utils';
import { parseBpmnXml } from './bpmnParse.utils';
import { COLLABORATION_XML } from './ProcessCanvas.mock';

const collaboration = (): BpmnModel => {
  const result = parseBpmnXml(COLLABORATION_XML);
  if (!result.ok) {
    throw new Error(result.error);
  }

  return result.model;
};

describe('toFlowGraph', () => {
  it('lists parents before children with positions relative to the parent', () => {
    const model = collaboration();
    const { nodes } = toFlowGraph(model, model.diagrams[0]);

    expect(
      nodes.map((n) => [n.id, n.parentNode, n.position.x, n.position.y])
    ).toEqual([
      ['poolA', undefined, 0, 0],
      ['poolB', undefined, 0, 340],
      ['laneBottom', 'poolA', 30, 100],
      ['laneTop', 'poolA', 30, 0],
      ['taskB', 'poolB', 200, 20],
      ['sub', 'laneBottom', 110, 30],
      ['startA', 'laneTop', 30, 32],
      ['taskA', 'laneTop', 110, 20],
      ['innerStart', 'sub', 20, 70],
      ['innerTask', 'sub', 80, 50],
    ]);

    nodes.forEach((n, i) => {
      if (n.parentNode) {
        expect(nodes.findIndex((p) => p.id === n.parentNode)).toBeLessThan(i);
      }
    });
  });

  it('draws every flow above the pools, lanes and open activities and below the other shapes', () => {
    const model = collaboration();
    const { nodes, edges } = toFlowGraph(model, model.diagrams[0]);

    expect(Object.fromEntries(nodes.map((n) => [n.id, n.zIndex]))).toEqual({
      poolA: 0,
      poolB: 0,
      laneBottom: 2,
      laneTop: 2,
      sub: 4,
      taskA: 7,
      taskB: 7,
      startA: 7,
      innerStart: 7,
      innerTask: 7,
    });
    expect(edges.map((e) => e.zIndex)).toEqual([6, 6, 6, 6]);
  });

  it('sizes nodes from the DI bounds and keeps edge waypoints absolute', () => {
    const model = collaboration();
    const { nodes, edges } = toFlowGraph(model, model.diagrams[0]);

    expect(nodes.find((n) => n.id === 'sub')?.style).toEqual({
      width: 300,
      height: 150,
    });
    expect(edges.map((e) => [e.id, e.source, e.target])).toEqual([
      ['f1', 'startA', 'taskA'],
      ['f2', 'taskA', 'sub'],
      ['innerFlow', 'innerStart', 'innerTask'],
      ['mf1', 'taskA', 'taskB'],
    ]);
    expect(edges.find((e) => e.id === 'innerFlow')?.data?.points).toEqual([
      { x: 196, y: 218 },
      { x: 220, y: 218 },
    ]);
  });

  it('counts the links of the elements that carry one', () => {
    const model = collaboration();
    const { nodes } = toFlowGraph(model, model.diagrams[0], { taskA: 3 });

    expect(
      nodes
        .filter((n) => n.data.linkCount > 0)
        .map((n) => [n.id, n.data.linkCount])
    ).toEqual([['taskA', 3]]);
  });
});
