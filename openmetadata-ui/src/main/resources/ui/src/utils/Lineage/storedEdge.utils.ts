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

import type { AxiosError } from 'axios';
import type { AddLineage } from '../../generated/api/lineage/addLineage';
import type { LineageDetails } from '../../generated/type/entityLineage';
import { getLineageEdgeDetails } from '../../rest/lineageAPI';

/** What the server stores for an edge, or undefined when there is none. */
export const getStoredEdgeDetails = async (
  fromId: string,
  toId: string
): Promise<LineageDetails | undefined> => {
  try {
    return await getLineageEdgeDetails(fromId, toId);
  } catch (error) {
    if ((error as AxiosError).response?.status !== 404) {
      throw error;
    }

    return undefined;
  }
};

/**
 * The edge with its stored SQL, when the page had none to show. The server
 * leaves the SQL out of a search document that is too large, and an edit saves
 * the edge whole, so saving it as shown would delete the SQL.
 */
export const withUnseenSql = async (edge: AddLineage): Promise<AddLineage> => {
  const { fromEntity, toEntity, lineageDetails } = edge.edge;
  if (!lineageDetails || lineageDetails.sqlQuery) {
    return edge;
  }
  const stored = await getStoredEdgeDetails(fromEntity.id, toEntity.id);

  return stored?.sqlQuery
    ? {
        edge: {
          ...edge.edge,
          lineageDetails: { ...lineageDetails, sqlQuery: stored.sqlQuery },
        },
      }
    : edge;
};
