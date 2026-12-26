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

import { EntityStatus } from '../../../../generated/entity/data/page';
import { EntityReference } from '../../../../generated/entity/type';
import type { CATALOG_ASSETS } from './catalogItem.constants';

export const CATALOG_KINDS = [
  'table',
  'metric',
  'term',
  'lineage',
  'quality',
] as const;

export type CatalogKind = (typeof CATALOG_KINDS)[number];

/** The kinds of entity a data asset or lineage block can show. */
export type AssetType = keyof typeof CATALOG_ASSETS;

/** What a block points at. */
export interface CatalogItemKey {
  kind: CatalogKind;
  id: string;
  /** Unset for a table, which was all a block could show at first. */
  assetType?: AssetType | null;
}

/** What a block says about an item the reader may open. */
export interface CatalogItemFacts {
  name: string;
  fqn: string;
  entityType: string;
  /** Where the item's own page is. */
  link: string;
  isDeleted: boolean;
  /** What it is and where it is, for example "Table · Snowflake › raw_bureau". */
  place: string;
  description: string;
  owners: EntityReference[];
  tier?: string;
  certification?: { name: string; fqn: string };
  /** How far a glossary term is with its approval. */
  status?: EntityStatus;
  tests?: { passed: number; total: number };
  lineage?: { upstream: LineageSide; downstream: LineageSide };
}

/** The first item on one side of another, and how many more there are. */
export interface LineageSide {
  name?: string;
  type?: string;
  others: number;
}

/** An item someone can choose for a block. */
export interface CatalogOption {
  id: string;
  entityType: string;
  name: string;
  /** What tells it from others with the same name. */
  detail: string;
  /** Its tier and its certification. */
  chips: string[];
  /** What the block would show of it, such as how many tests pass. */
  value?: string;
}

export interface CatalogOptions {
  options: CatalogOption[];
  total: number;
}
