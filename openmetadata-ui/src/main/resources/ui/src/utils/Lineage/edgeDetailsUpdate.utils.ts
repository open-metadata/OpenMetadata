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
import type { Edge } from 'reactflow';
import type { AddLineage } from '../../generated/api/lineage/addLineage';
import type { EdgeDetails } from '../../interface/lineage.interface';

interface StoredEdgeKey {
  fromEntity: { id: string };
  toEntity: { id: string };
}

const isStoredEdge = (edge: EdgeDetails | undefined, key: StoredEdgeKey) =>
  edge?.fromEntity.id === key.fromEntity.id &&
  edge?.toEntity.id === key.toEntity.id;

/**
 * Applies `update` to every canvas edge drawn from one stored lineage edge.
 *
 * One stored edge between two entities is drawn as one entity edge plus one
 * edge per column pair, and each of them carries its own copy of the stored
 * edge. A save from the edge drawer sends the whole lineage details from the
 * copy the user clicked, so every copy must hold what was last saved.
 * Otherwise a later save from a sibling edge sends stale details and
 * overwrites the earlier save.
 */
export const updateCanvasEdgesOfStoredEdge = (
  edges: Edge[],
  key: StoredEdgeKey,
  update: (edgeDetails: EdgeDetails) => EdgeDetails
): Edge[] =>
  edges.map((edge) => {
    const edgeDetails: EdgeDetails | undefined = edge.data?.edge;

    if (!edgeDetails || !isStoredEdge(edgeDetails, key)) {
      return edge;
    }

    return { ...edge, data: { ...edge.data, edge: update(edgeDetails) } };
  });

/**
 * Applies `update` to the stored edge in the lineage response the canvas is
 * rebuilt from, so a re-render does not bring back what a save replaced.
 */
export const updateLineageEdgesOfStoredEdge = (
  edges: EdgeDetails[],
  key: StoredEdgeKey,
  update: (edgeDetails: EdgeDetails) => EdgeDetails
): EdgeDetails[] =>
  edges.map((edge) => (isStoredEdge(edge, key) ? update(edge) : edge));

/**
 * The edge details after an edge-drawer save: its description, SQL query and,
 * when sent, its column lineage.
 */
export const withSavedEdgeDetails =
  (saved: AddLineage['edge']) =>
  (edgeDetails: EdgeDetails): EdgeDetails => {
    const { description, sqlQuery, columnsLineage } =
      saved.lineageDetails ?? {};

    return {
      ...edgeDetails,
      description,
      sqlQuery,
      ...(columnsLineage && { columns: columnsLineage }),
    };
  };
