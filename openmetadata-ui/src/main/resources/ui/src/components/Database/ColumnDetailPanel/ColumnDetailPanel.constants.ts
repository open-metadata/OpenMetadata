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
import { ENTITY_PATH } from '../../../constants/constants';
import { EntityType, TabSpecificField } from '../../../enums/entity.enum';

/**
 * Child types the panel reloads from `/columns/name/{fqn}`: the fields to load and the
 * custom-property type their values follow.
 */
export const CHILD_FIELD_CONFIG: Partial<
  Record<EntityType, { typePath: string; fields: string }>
> = {
  [EntityType.TABLE]: {
    typePath: ENTITY_PATH.column,
    fields: [
      TabSpecificField.TAGS,
      TabSpecificField.CUSTOM_METRICS,
      TabSpecificField.EXTENSION,
      TabSpecificField.PROFILE,
    ].join(','),
  },
  [EntityType.TOPIC]: {
    typePath: ENTITY_PATH.topicFields,
    fields: [TabSpecificField.TAGS, TabSpecificField.EXTENSION].join(','),
  },
};
