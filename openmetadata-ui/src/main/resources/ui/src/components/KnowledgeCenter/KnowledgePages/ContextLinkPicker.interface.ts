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

import { TreeSelectNode } from '@openmetadata/ui-core-components';
import { SearchIndex } from '../../../enums/search.enum';

export interface ContextLinkPickerProps<T> {
  /** Translated plural name of what is linked, e.g. "Articles". */
  entityLabel: string;
  searchIndex: SearchIndex;
  /** The items linked now; the picker opens with them selected. */
  value: TreeSelectNode<T>[];
  toNode: (item: T) => TreeSelectNode<T>;
  onChange: (selectedIds: Set<string>) => Promise<void>;
  dataTestId: string;
  triggerDataTestId: string;
  popoverClassName: string;
}
