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

import type { EntityReference } from '../../../generated/type/entityReference';

export type RegistryValue =
  | string
  | number
  | { fileCount: number; entryFile?: string }
  | string[]
  | EntityReference[]
  | undefined;
export type RegistryRow = [label: string, value: RegistryValue];
export interface RegistryBlock {
  title: string;
  subtitle?: string;
  annotation?: string;
  rows?: RegistryRow[];
  rowEditors?: Record<string, string>;
  content?: string;
  columns?: string[];
  records?: RegistryValue[][];
  editField?: string;
  // 'fields' draws rows as an icon grid, 'metrics' as a row of large numbers.
  layout?: 'fields' | 'metrics';
  showTotal?: boolean;
}
export interface RegistrySection {
  id: string;
  label: string;
  count?: number;
  blocks?: RegistryBlock[];
  references?: EntityReference[];
}

export const usedBySection = (
  references: EntityReference[] = []
): RegistrySection => ({
  id: 'used-by',
  label: 'label.used-by-tab',
  references,
  count: references.length,
});
