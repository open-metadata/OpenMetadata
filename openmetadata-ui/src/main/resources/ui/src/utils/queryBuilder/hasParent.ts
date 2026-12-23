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
import type { SelectFieldSettings } from '@react-awesome-query-builder/ui';

// Kept out of JSONLogicSearchClassBase: Collate's build swaps every *ClassBase import for its
// override, so a named export there is missing in Collate unless the override re-exports it.

// Custom op evaluated by the server's LogicOps: the element sits under a picked parent, each saved as its entity link.
export const HAS_PARENT_OPERATOR = 'hasParent';

// Where a field that offers "Has parent" lists its parents (Tags: classifications and glossaries).
export interface ParentFieldSettings {
  parentAsyncFetch?: SelectFieldSettings['asyncFetch'];
}

// Spread into a field's `fieldSettings`, which RAQB types without room for the parent list.
export const withParentFetch = (
  parentAsyncFetch: SelectFieldSettings['asyncFetch']
): ParentFieldSettings => ({ parentAsyncFetch });
