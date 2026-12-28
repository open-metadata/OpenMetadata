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
import {
  BULK_ENTITY_LABEL_KEYS,
  SUPPORTED_BULK_IMPORT_EDIT_ENTITY,
} from './BulkImport.constant';

describe('BULK_ENTITY_LABEL_KEYS', () => {
  it('labels every entity type bulk import and edit support', () => {
    const unlabelled = SUPPORTED_BULK_IMPORT_EDIT_ENTITY.filter(
      (entityType) => !BULK_ENTITY_LABEL_KEYS[entityType]
    );

    expect(unlabelled).toEqual([]);
  });
});
