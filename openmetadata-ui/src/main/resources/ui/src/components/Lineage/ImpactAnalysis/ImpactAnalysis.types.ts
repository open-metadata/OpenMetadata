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
import type { EntityType } from '../../../enums/entity.enum';
import type {
  ImpactedAsset,
  ImpactedColumn,
  LineageAnswer,
} from '../../../generated/api/lineage/lineageAnswer';
import type {
  ImpactGroup,
  ImpactResult,
  ImpactSort,
  LineageChange,
  LineageDirection,
  LineageRoot,
  UnmappedEdges,
} from '../../../generated/api/lineage/lineageQuery';
import type { EntityReference } from '../../../generated/type/entityReference';
import type { TagLabel } from '../../../generated/type/tagLabel';
import type { EImpactLevel } from '../../LineageTable/LineageTable.interface';
import type { SourceType } from '../../SearchedData/SearchedData.interface';

export enum ImpactView {
  Table = 'table',
  Graph = 'graph',
}

/** One of the counted groups, which the rows are narrowed to. */
export interface ChosenGroup {
  field: string;
  value: string;
  label: string;
}

/**
 * Everything a person can choose for an analysis. The graph and the table read
 * the same options, and the link carries those that are not the default.
 */
export interface ImpactOptions {
  view: ImpactView;
  /** One row for each affected asset, or for each affected column. */
  level: EImpactLevel;
  direction: LineageDirection;
  change: LineageChange;
  /** Fully qualified names. Empty stands for the whole asset. */
  columns: string[];
  toDepth?: number;
  sort: ImpactSort;
  groupBy: ImpactGroup;
  group?: ChosenGroup;
  results: ImpactResult[];
  endpointsOnly: boolean;
  failingTests: boolean;
  includeDeleted: boolean;
  withoutColumns: UnmappedEdges;
  sources: string[];
  stopAt: string[];
  passThrough: string[];
  through?: LineageRoot;
  avoiding?: LineageRoot;
  /** The filter of an analysis that was saved, which has no place in the filter bar. */
  savedFilter?: string;
}

/** What a row knows of its asset, out of the search document it is read from. */
export interface ImpactedAssetDocument {
  id: string;
  name: string;
  displayName?: string;
  fullyQualifiedName: string;
  entityType: EntityType;
  serviceType?: string;
  owners?: EntityReference[];
  domains?: EntityReference[];
  tier?: TagLabel;
  tags?: TagLabel[];
}

export interface ImpactRow extends ImpactedAsset {
  asset: ImpactedAssetDocument;
}

/** A row of the table: an asset, or one of its columns. */
export interface ImpactTableRow extends ImpactRow {
  key: string;
  column?: ImpactedColumn;
}

export interface ImpactAnswer
  extends Omit<LineageAnswer, 'results' | 'truncatedBy'> {
  data: ImpactRow[];
  results?: Partial<Record<ImpactResult, number>>;
  truncatedBy?: string;
}

export interface ImpactAnalysisProps {
  entity: SourceType;
  entityType: EntityType;
}
