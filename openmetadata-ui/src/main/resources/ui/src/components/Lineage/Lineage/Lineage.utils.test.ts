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
import type { Node, ReactFlowInstance } from 'reactflow';
import { getTracedNodeIds, recenterLineage } from './Lineage.utils';

const nodes = ['a', 'b', 'c', 'd', 'e', 'x'].map((id) => ({ id }));

describe('getTracedNodeIds', () => {
  it('collects upstream and downstream chains but not siblings', () => {
    // a -> b -> c -> d, and e -> c: tracing b reaches a, c, d, not e.
    const edges = [
      { source: 'a', target: 'b' },
      { source: 'b', target: 'c' },
      { source: 'c', target: 'd' },
      { source: 'e', target: 'c' },
    ];

    expect(getTracedNodeIds('b', nodes, edges)).toEqual(
      new Set(['a', 'b', 'c', 'd'])
    );
  });

  it('terminates on cycles and tolerates duplicate edges', () => {
    const edges = [
      { source: 'a', target: 'b' },
      { source: 'a', target: 'b' },
      { source: 'b', target: 'c' },
      { source: 'c', target: 'a' },
    ];

    expect(getTracedNodeIds('a', nodes, edges)).toEqual(
      new Set(['a', 'b', 'c'])
    );
  });

  it('walks downstream past nodes the upstream walk already reached', () => {
    // a -> b -> c -> a is a cycle; b -> d hangs off it downstream of a.
    const edges = [
      { source: 'a', target: 'b' },
      { source: 'b', target: 'c' },
      { source: 'c', target: 'a' },
      { source: 'b', target: 'd' },
    ];

    expect(getTracedNodeIds('a', nodes, edges)).toEqual(
      new Set(['a', 'b', 'c', 'd'])
    );
  });

  it('ignores edges to nodes that are not drawn', () => {
    const edges = [
      { source: 'a', target: 'missing' },
      { source: 'missing', target: 'd' },
    ];

    expect(getTracedNodeIds('a', nodes, edges)).toEqual(new Set(['a']));
  });
});

describe('recenterLineage fitting the whole graph', () => {
  const drawn = [{ id: 'a', position: { x: 0, y: 0 }, data: {} }] as Node[];

  // React Flow holds `applied` for node `a` once it has taken the redraw.
  const flowShowing = (applied: { x: number; y: number }) => {
    const fitView = jest.fn();
    const instance = {
      fitView,
      getNode: () => ({ id: 'a', position: applied }),
    } as unknown as ReactFlowInstance;

    return { instance, fitView };
  };

  beforeAll(() => {
    jest.useRealTimers();
  });

  afterAll(() => {
    jest.useFakeTimers();
  });

  it('fits once React Flow has the drawn positions', async () => {
    const { instance, fitView } = flowShowing({ x: 0, y: 0 });

    await recenterLineage(true, drawn, instance, 0.65, () => true);

    expect(fitView).toHaveBeenCalledWith(
      expect.objectContaining({ maxZoom: 0.65 })
    );
  });

  it('does not fit a drawing a newer redraw replaced', async () => {
    const { instance, fitView } = flowShowing({ x: 0, y: 0 });

    await recenterLineage(true, drawn, instance, 0.65, () => false);

    expect(fitView).not.toHaveBeenCalled();
  });

  it('does not fit while React Flow still shows other positions', async () => {
    const { instance, fitView } = flowShowing({ x: 680, y: 0 });

    await recenterLineage(true, drawn, instance, 0.65, () => true);

    expect(fitView).not.toHaveBeenCalled();
  });
});

describe('recenterLineage focusing a node', () => {
  const drawn = [
    {
      id: 'a',
      position: { x: 0, y: 0 },
      data: { node: { fullyQualifiedName: 'svc.db.a' } },
    },
  ] as Node[];

  it("centres on the node while the view is the redraw's own", async () => {
    const setCenter = jest.fn();

    await recenterLineage(
      'svc.db.a',
      drawn,
      { setCenter } as unknown as ReactFlowInstance,
      0.65,
      () => true
    );

    expect(setCenter).toHaveBeenCalled();
  });

  it('leaves a view the user moved since the redraw started', async () => {
    const setCenter = jest.fn();

    await recenterLineage(
      'svc.db.a',
      drawn,
      { setCenter } as unknown as ReactFlowInstance,
      0.65,
      () => false
    );

    expect(setCenter).not.toHaveBeenCalled();
  });
});
