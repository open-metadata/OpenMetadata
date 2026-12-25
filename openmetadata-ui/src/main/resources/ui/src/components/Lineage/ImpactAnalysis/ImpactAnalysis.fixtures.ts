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
import { EntityType } from '../../../enums/entity.enum';
import {
  ImpactResult,
  type ImpactedColumn,
} from '../../../generated/api/lineage/lineageAnswer';
import type { ImpactRow } from './ImpactAnalysis.types';

export const SCHEMA_FQN = 'warehouse.shop.sales';

/** A row of the answer, for the tests of this screen. */
export const makeRow = (
  name: string,
  depth: number,
  columns: ImpactedColumn[] = [],
  result = ImpactResult.Affected
): ImpactRow => ({
  asset: {
    id: `${name}-id`,
    name,
    fullyQualifiedName: `${SCHEMA_FQN}.${name}`,
    entityType: EntityType.TABLE,
  },
  depth,
  result,
  columns,
});
