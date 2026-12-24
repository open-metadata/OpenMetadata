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
import { LineageDirection } from '../../../generated/api/lineage/lineageQuery';
import { makeRow, SCHEMA_FQN } from './ImpactAnalysis.fixtures';
import { getImpactDrawing, MAX_COLUMNS_IN_NODE } from './ImpactGraph.utils';

const ROOT = {
  id: 'orders-id',
  type: 'table',
  name: 'orders',
  fullyQualifiedName: `${SCHEMA_FQN}.orders`,
};
const DOWNSTREAM = {
  direction: LineageDirection.Downstream,
  byColumn: false,
};
const ORDERS_TO_DAILY = {
  fromEntity: { id: 'orders-id' },
  toEntity: { id: 'daily-id' },
};

describe('getImpactDrawing', () => {
  it('draws the start and every asset of the answer', () => {
    const { nodes } = getImpactDrawing(
      { data: [makeRow('daily', 1)], total: 1 },
      ROOT,
      DOWNSTREAM
    );

    expect(nodes.map(({ id }) => id)).toEqual(['orders-id', 'daily-id']);
  });

  it('places what is upstream to the left', () => {
    const { nodes } = getImpactDrawing(
      { data: [makeRow('raw', 1)], total: 1 },
      ROOT,
      { ...DOWNSTREAM, direction: LineageDirection.Upstream }
    );

    expect(nodes[1].position.x).toBeLessThan(nodes[0].position.x);
  });

  it('starts the next depth after the last column of the one before', () => {
    const wideDepth = Array.from({ length: 60 }, (_, index) =>
      makeRow(`copy_${index}`, 1)
    );
    const { nodes } = getImpactDrawing(
      { data: [...wideDepth, makeRow('report', 2)], total: 61 },
      ROOT,
      DOWNSTREAM
    );
    const lastCopy = Math.max(...nodes.slice(1, -1).map((n) => n.position.x));

    expect(nodes[nodes.length - 1].position.x).toBeGreaterThan(lastCopy);
  });

  it('draws the edges among the assets', () => {
    const { edges } = getImpactDrawing(
      { data: [makeRow('daily', 1)], total: 1, edges: [ORDERS_TO_DAILY] },
      ROOT,
      DOWNSTREAM
    );

    expect(edges.map(({ id }) => id)).toEqual(['orders-id-daily-id']);
  });

  it('draws lines between columns instead, where they are recorded', () => {
    const { edges } = getImpactDrawing(
      {
        data: [
          makeRow('daily', 1, [
            {
              name: `${SCHEMA_FQN}.daily.total`,
              from: [`${SCHEMA_FQN}.orders.amount`],
            },
          ]),
        ],
        total: 1,
        edges: [ORDERS_TO_DAILY],
      },
      ROOT,
      { ...DOWNSTREAM, byColumn: true }
    );

    expect(
      edges.map(({ sourceHandle, targetHandle }) => [
        sourceHandle,
        targetHandle,
      ])
    ).toEqual([[`${SCHEMA_FQN}.orders.amount`, `${SCHEMA_FQN}.daily.total`]]);
  });

  it('keeps the line between assets when no columns are recorded', () => {
    const { edges } = getImpactDrawing(
      { data: [makeRow('daily', 1)], total: 1, edges: [ORDERS_TO_DAILY] },
      ROOT,
      { ...DOWNSTREAM, byColumn: true }
    );

    expect(edges).toHaveLength(1);
  });

  it('shows the first columns of a wide asset and counts them all', () => {
    const columns = Array.from({ length: 40 }, (_, index) => ({
      name: `${SCHEMA_FQN}.wide.c${index}`,
    }));
    const { nodes } = getImpactDrawing(
      { data: [makeRow('wide', 1, columns)], total: 1 },
      ROOT,
      { ...DOWNSTREAM, byColumn: true }
    );

    expect([nodes[1].data.columns.length, nodes[1].data.columnCount]).toEqual([
      MAX_COLUMNS_IN_NODE,
      40,
    ]);
  });
});
