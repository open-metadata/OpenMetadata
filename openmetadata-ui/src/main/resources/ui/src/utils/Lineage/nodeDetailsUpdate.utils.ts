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
import type { SourceType } from '../../components/SearchedData/SearchedData.interface';
import type {
  EntityLineageResponse,
  LineageNodeType,
} from '../../interface/lineage.interface';

/**
 * Applies a save from the entity drawer (tags, owners and so on) to the stored
 * lineage, as well as to the drawn node. The canvas is redrawn from the stored
 * lineage, for example when "Group by layer" or column lineage is toggled, so
 * without this a redraw brings back the values from before the save.
 */
export const applyEntityUpdateToLineage = (
  lineage: EntityLineageResponse,
  entityId: string,
  update: Partial<SourceType>
): EntityLineageResponse => {
  const apply = (node: LineageNodeType) =>
    node.id === entityId ? ({ ...node, ...update } as LineageNodeType) : node;
  const isStored =
    lineage.entity?.id === entityId ||
    (lineage.nodes ?? []).some((node) => node.id === entityId);

  if (!entityId || !isStored) {
    return lineage;
  }

  return {
    ...lineage,
    entity: lineage.entity && apply(lineage.entity),
    nodes: lineage.nodes?.map(apply),
  };
};
