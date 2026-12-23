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
import { Edge } from 'reactflow';
import { AddLineage } from '../../generated/api/lineage/addLineage';
import { ColumnLineage } from '../../generated/type/entityLineage';
import { EdgeDetails } from '../../interface/lineage.interface';
import {
  updateCanvasEdgesOfStoredEdge,
  updateLineageEdgesOfStoredEdge,
  withSavedEdgeDetails,
} from './edgeDetailsUpdate.utils';

const COMMENTS = 'svc.db.schema.raw_order.comments';
const CREDITCARD = 'svc.db.schema.raw_order.creditcard';
const ORDER_ID = 'svc.db.schema.fact_order.order_id';

const STALE_COLUMNS: ColumnLineage[] = [
  {
    fromColumns: [COMMENTS, CREDITCARD],
    toColumn: ORDER_ID,
    function: 'INDIRECT/FILTER',
  },
];

const SAVED_COLUMNS: ColumnLineage[] = [
  {
    fromColumns: [CREDITCARD],
    toColumn: ORDER_ID,
    function: 'INDIRECT/FILTER',
  },
  { fromColumns: [COMMENTS], toColumn: ORDER_ID, function: 'CASE WHEN' },
];

const storedEdge = (
  fromId: string,
  toId: string,
  details: Partial<EdgeDetails> = {}
): EdgeDetails => ({
  fromEntity: { id: fromId, type: 'table', fullyQualifiedName: fromId },
  toEntity: { id: toId, type: 'table', fullyQualifiedName: toId },
  ...details,
});

const canvasEdge = (id: string, edge: EdgeDetails): Edge => ({
  id,
  source: edge.fromEntity.id,
  target: edge.toEntity.id,
  data: { edge },
});

const saved: AddLineage['edge'] = {
  fromEntity: { id: 'raw', type: 'table' },
  toEntity: { id: 'fact', type: 'table' },
  lineageDetails: {
    columnsLineage: SAVED_COLUMNS,
    description: 'new description',
    sqlQuery: 'select 1',
  },
};

describe('updateCanvasEdgesOfStoredEdge', () => {
  it('updates the entity edge and every column edge drawn from the stored edge', () => {
    const stale = storedEdge('raw', 'fact', { columns: STALE_COLUMNS });
    const edges = [
      canvasEdge('entity-edge', stale),
      canvasEdge('column-comments', stale),
      canvasEdge('column-creditcard', stale),
    ];

    const result = updateCanvasEdgesOfStoredEdge(
      edges,
      saved,
      withSavedEdgeDetails(saved)
    );

    result.forEach((edge) => {
      expect(edge.data.edge.columns).toEqual(SAVED_COLUMNS);
      expect(edge.data.edge.description).toBe('new description');
      expect(edge.data.edge.sqlQuery).toBe('select 1');
    });
  });

  it('leaves edges of other stored edges and edges without details unchanged', () => {
    const other = canvasEdge(
      'other',
      storedEdge('fact', 'raw', { columns: STALE_COLUMNS })
    );
    const noDetails: Edge = { id: 'plain', source: 'raw', target: 'fact' };

    const [otherResult, noDetailsResult] = updateCanvasEdgesOfStoredEdge(
      [other, noDetails],
      saved,
      withSavedEdgeDetails(saved)
    );

    expect(otherResult).toBe(other);
    expect(noDetailsResult).toBe(noDetails);
  });

  it('keeps the other edge fields and data entries', () => {
    const edge: Edge = {
      ...canvasEdge('column-comments', storedEdge('raw', 'fact')),
      sourceHandle: COMMENTS,
      targetHandle: ORDER_ID,
      data: {
        edge: storedEdge('raw', 'fact'),
        isColumnLineage: true,
      },
    };

    const [result] = updateCanvasEdgesOfStoredEdge(
      [edge],
      saved,
      withSavedEdgeDetails(saved)
    );

    expect(result.sourceHandle).toBe(COMMENTS);
    expect(result.targetHandle).toBe(ORDER_ID);
    expect(result.data.isColumnLineage).toBe(true);
  });
});

describe('updateLineageEdgesOfStoredEdge', () => {
  it('updates only the stored edge in the lineage response', () => {
    const other = storedEdge('fact', 'raw', { columns: STALE_COLUMNS });
    const stale = storedEdge('raw', 'fact', {
      columns: STALE_COLUMNS,
      pipeline: { id: 'p', type: 'pipeline' },
    });

    const [updated, untouched] = updateLineageEdgesOfStoredEdge(
      [stale, other],
      saved,
      withSavedEdgeDetails(saved)
    );

    expect(updated.columns).toEqual(SAVED_COLUMNS);
    expect(updated.pipeline).toEqual({ id: 'p', type: 'pipeline' });
    expect(untouched).toBe(other);
  });
});

describe('withSavedEdgeDetails', () => {
  it('keeps the current column lineage when the save sends none', () => {
    const edge = storedEdge('raw', 'fact', { columns: STALE_COLUMNS });

    const result = withSavedEdgeDetails({
      ...saved,
      lineageDetails: { description: 'only a description' },
    })(edge);

    expect(result.columns).toEqual(STALE_COLUMNS);
    expect(result.description).toBe('only a description');
  });
});
