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
import { ImportType } from './ImportTeamsPage.interface';

/** The CSV layout each import of the teams page reads. */
export const CSV_ENTITY_TYPE_BY_IMPORT: Record<ImportType, EntityType> = {
  [ImportType.USERS]: EntityType.USER,
  [ImportType.TEAMS]: EntityType.TEAM,
};
