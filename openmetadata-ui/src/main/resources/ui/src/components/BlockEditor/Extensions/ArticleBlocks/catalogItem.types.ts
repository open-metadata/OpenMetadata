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

export const CATALOG_KINDS = [
  'table',
  'metric',
  'term',
  'lineage',
  'quality',
] as const;

export type CatalogKind = (typeof CATALOG_KINDS)[number];

/** What a block says about an item the reader may open. */
export interface CatalogItemFacts {
  name: string;
  fqn: string;
  /** Where the item's own page is. */
  link: string;
  isDeleted: boolean;
  summary: string;
  tag?: string;
  tests?: { passed: number; total: number };
  lineage?: { upstream: LineageSide; downstream: LineageSide };
}

/** The first item on one side of another, and how many more there are. */
export interface LineageSide {
  name?: string;
  isMetric: boolean;
  others: number;
}
