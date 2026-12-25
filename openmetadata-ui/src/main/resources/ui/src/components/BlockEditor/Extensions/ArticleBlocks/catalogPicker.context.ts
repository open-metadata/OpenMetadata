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

import { createContext } from 'react';

interface CatalogPickerValue {
  /** Whether the person may change what blocks show. */
  canPick: boolean;
  /** Assets linked to the text that no block has to show, offered first. */
  linkedIds: string[];
}

/** What the page around a text says about its catalog blocks. Without a page they are only read. */
export const CatalogPickerContext = createContext<CatalogPickerValue>({
  canPick: false,
  linkedIds: [],
});
