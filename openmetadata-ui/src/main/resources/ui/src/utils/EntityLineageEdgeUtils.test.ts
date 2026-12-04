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
import { Connection, Edge, Position } from 'reactflow';
import { ColumnLineage } from '../generated/type/entityLineage';
import { EdgeDetails } from '../interface/lineage.interface';
import {
  getColumnLineageData,
  getEdgePathData,
  getUpdatedColumnsFromEdge,
  updateColumnLineageFunction,
} from './EntityLineageEdgeUtils';

const COL_A = 'db.s.from.col_a';
const COL_B = 'db.s.from.col_b';
const COL_C = 'db.s.from.col_c';
const COL_X = 'db.t.to.col_x';
const COL_Y = 'db.t.to.col_y';

// React Flow puts the column FQNs used to identify a column edge on the
// TOP LEVEL of the edge object as `sourceHandle` / `targetHandle`. Column
// edges are constructed that way in createColumnEdgesAndMaps
// (EntityLineageEdgeUtils.ts). Building a minimal fake here mirrors that
// shape — the earlier bug was reading these handles from `edge.data`,
// where they don't exist, so the filter never matched and every column
// pair survived the "removal".
const buildColumnEdge = (sourceHandle: string, targetHandle: string): Edge =>
  ({
    id: `column-${sourceHandle}-${targetHandle}-edge-s-t`,
    source: 's',
    target: 't',
    sourceHandle,
    targetHandle,
    data: { isColumnLineage: true },
  } as unknown as Edge);

describe('getColumnLineageData', () => {
  it('drops the only fromColumn on a lineage entry and removes the entry', () => {
    const columns: ColumnLineage[] = [
      { fromColumns: [COL_A], toColumn: COL_X },
    ];
    const edge = buildColumnEdge(COL_A, COL_X);

    const result = getColumnLineageData(columns, edge);

    expect(result).toEqual([]);
  });

  it('keeps the entry when there are still other fromColumns after removal', () => {
    const columns: ColumnLineage[] = [
      { fromColumns: [COL_A, COL_B], toColumn: COL_X },
    ];
    const edge = buildColumnEdge(COL_A, COL_X);

    const result = getColumnLineageData(columns, edge);

    expect(result).toEqual([{ fromColumns: [COL_B], toColumn: COL_X }]);
  });

  it('leaves other toColumn entries untouched', () => {
    const columns: ColumnLineage[] = [
      { fromColumns: [COL_A], toColumn: COL_X },
      { fromColumns: [COL_C], toColumn: COL_Y },
    ];
    const edge = buildColumnEdge(COL_A, COL_X);

    const result = getColumnLineageData(columns, edge);

    expect(result).toEqual([{ fromColumns: [COL_C], toColumn: COL_Y }]);
  });

  it('reads sourceHandle/targetHandle from the top level of the edge, not edge.data', () => {
    // Regression: previously the function read `data.data?.sourceHandle`
    // (always undefined for React Flow edges), so the filter matched
    // nothing and the "removed" pair stayed in the returned array. The
    // fake edge here intentionally leaves `data` without `sourceHandle`
    // /`targetHandle` — the function must still drop the entry.
    const columns: ColumnLineage[] = [
      { fromColumns: [COL_A], toColumn: COL_X },
    ];
    const edge = buildColumnEdge(COL_A, COL_X);

    const result = getColumnLineageData(columns, edge);

    expect(result).toEqual([]);
  });
});

// OpenLineage writes one mapping per (target column, transformation label),
// so a target column can have several labelled mappings
// (ADR:2026-11-25-openlineage-input-transformations-use-column-function).
const AGGREGATION = 'DIRECT/AGGREGATION (SUM(amount))';
const FILTER = 'INDIRECT/FILTER';

const buildEdgeDetails = (columns: ColumnLineage[]): EdgeDetails => ({
  fromEntity: { id: 's', type: 'table', fullyQualifiedName: 'db.s.from' },
  toEntity: { id: 't', type: 'table', fullyQualifiedName: 'db.t.to' },
  columns,
});

const buildConnection = (
  sourceHandle: string,
  targetHandle: string
): Connection => ({ source: 's', target: 't', sourceHandle, targetHandle });

describe('getUpdatedColumnsFromEdge', () => {
  it('adds the source to the single unlabelled mapping of the target column', () => {
    const result = getUpdatedColumnsFromEdge(
      buildConnection(COL_B, COL_X),
      buildEdgeDetails([{ fromColumns: [COL_A], toColumn: COL_X }])
    );

    expect(result).toEqual([{ fromColumns: [COL_A, COL_B], toColumn: COL_X }]);
  });

  it('keeps a user-entered function and adds the source to it, as before', () => {
    const result = getUpdatedColumnsFromEdge(
      buildConnection(COL_B, COL_X),
      buildEdgeDetails([
        { fromColumns: [COL_A], toColumn: COL_X, function: 'CONCAT' },
      ])
    );

    expect(result).toEqual([
      { fromColumns: [COL_A, COL_B], toColumn: COL_X, function: 'CONCAT' },
    ]);
  });

  it('does not add the source to OpenLineage-labelled mappings', () => {
    const columns: ColumnLineage[] = [
      { fromColumns: [COL_A], toColumn: COL_X, function: AGGREGATION },
      { fromColumns: [COL_B], toColumn: COL_X, function: FILTER },
    ];

    const result = getUpdatedColumnsFromEdge(
      buildConnection(COL_C, COL_X),
      buildEdgeDetails(columns)
    );

    expect(result).toEqual([
      ...columns,
      { fromColumns: [COL_C], toColumn: COL_X },
    ]);
  });

  it('adds the source to the unlabelled mapping beside labelled ones', () => {
    const result = getUpdatedColumnsFromEdge(
      buildConnection(COL_C, COL_X),
      buildEdgeDetails([
        { fromColumns: [COL_A], toColumn: COL_X, function: AGGREGATION },
        { fromColumns: [COL_B], toColumn: COL_X },
      ])
    );

    expect(result).toEqual([
      { fromColumns: [COL_A], toColumn: COL_X, function: AGGREGATION },
      { fromColumns: [COL_B, COL_C], toColumn: COL_X },
    ]);
  });

  it('adds a new mapping for a target column that has none', () => {
    const result = getUpdatedColumnsFromEdge(
      buildConnection(COL_A, COL_Y),
      buildEdgeDetails([{ fromColumns: [COL_A], toColumn: COL_X }])
    );

    expect(result).toEqual([
      { fromColumns: [COL_A], toColumn: COL_X },
      { fromColumns: [COL_A], toColumn: COL_Y },
    ]);
  });

  it('does not modify the current edge columns', () => {
    const columns: ColumnLineage[] = [
      { fromColumns: [COL_A], toColumn: COL_X },
    ];

    getUpdatedColumnsFromEdge(
      buildConnection(COL_B, COL_X),
      buildEdgeDetails(columns)
    );

    expect(columns).toEqual([{ fromColumns: [COL_A], toColumn: COL_X }]);
  });
});

describe('updateColumnLineageFunction', () => {
  it('edits a mapping with a single source in place', () => {
    const result = updateColumnLineageFunction(
      [
        { fromColumns: [COL_A], toColumn: COL_X, function: AGGREGATION },
        { fromColumns: [COL_B], toColumn: COL_X, function: FILTER },
      ],
      COL_A,
      COL_X,
      'SUM'
    );

    expect(result).toEqual([
      { fromColumns: [COL_A], toColumn: COL_X, function: 'SUM' },
      { fromColumns: [COL_B], toColumn: COL_X, function: FILTER },
    ]);
  });

  it('moves the edited source out of a labelled mapping it shares', () => {
    const result = updateColumnLineageFunction(
      [
        { fromColumns: [COL_A, COL_B], toColumn: COL_X, function: FILTER },
        { fromColumns: [COL_C], toColumn: COL_Y },
      ],
      COL_A,
      COL_X,
      'CASE WHEN'
    );

    expect(result).toEqual([
      { fromColumns: [COL_B], toColumn: COL_X, function: FILTER },
      { fromColumns: [COL_A], toColumn: COL_X, function: 'CASE WHEN' },
      { fromColumns: [COL_C], toColumn: COL_Y },
    ]);
  });

  it('edits a user-entered function over several sources in place, as before', () => {
    const result = updateColumnLineageFunction(
      [{ fromColumns: [COL_A, COL_B], toColumn: COL_X, function: 'CONCAT' }],
      COL_A,
      COL_X,
      'COALESCE'
    );

    expect(result).toEqual([
      { fromColumns: [COL_A, COL_B], toColumn: COL_X, function: 'COALESCE' },
    ]);
  });

  it('returns the same array when the column edge is not mapped', () => {
    const columns: ColumnLineage[] = [
      { fromColumns: [COL_A], toColumn: COL_X },
    ];

    expect(updateColumnLineageFunction(columns, COL_B, COL_X, 'SUM')).toBe(
      columns
    );
  });
});

describe('getEdgePathData', () => {
  const positions = {
    sourcePosition: Position.Right,
    targetPosition: Position.Left,
  };

  it('loops a column edge inside one node out to the right and back in', () => {
    const { edgePath, edgeCenterX, edgeCenterY } = getEdgePathData('n1', 'n1', {
      ...positions,
      sourceX: 400,
      sourceY: 120,
      targetX: 400,
      targetY: 180,
    });

    expect(edgePath).toBe('M 400 120 C 440 120 440 180 400 180');
    expect(edgeCenterX).toBeGreaterThan(400);
    expect(edgeCenterY).toBe(150);
  });

  it('keeps the arc over the node for a node-level self edge', () => {
    const { edgePath } = getEdgePathData('n1', 'n1', {
      ...positions,
      sourceX: 400,
      sourceY: 58,
      targetX: 0,
      targetY: 58,
    });

    expect(edgePath).toContain(' A ');
  });
});
