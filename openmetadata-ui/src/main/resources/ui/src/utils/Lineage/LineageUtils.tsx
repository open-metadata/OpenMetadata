/*
 *  Copyright 2025 Collate.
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
  BreadcrumbItemType,
  Breadcrumbs,
} from '@openmetadata/ui-core-components';
import {
  ArrowLeft,
  ArrowRight,
  Column,
  Table,
} from '@openmetadata/ui-core-components/icons';
import { EImpactLevel } from '../../components/LineageTable/LineageTable.interface';
import { DEFAULT_DOMAIN_VALUE } from '../../constants/constants';
import { EntityType } from '../../enums/entity.enum';
import { NodeData } from '../../interface/lineage.interface';
import i18n from '../i18next/LocalUtil';

export const LINEAGE_IMPACT_OPTIONS = [
  {
    label: i18n.t('label.asset-level'),
    key: EImpactLevel.TableLevel,
    icon: Table,
    entityType: EntityType.TABLE,
  },
  {
    label: i18n.t('label.column-level'),
    key: EImpactLevel.ColumnLevel,
    icon: Column,
    entityType: EntityType.TABLE_COLUMN,
  },
];

export const LINEAGE_DEPENDENCY_OPTIONS = [
  {
    label: 'Direct',
    key: 'direct',
    icon: <ArrowRight className="tw:shrink-0" size={14} />,
  },
  {
    label: 'Indirect',
    key: 'indirect',
    icon: <ArrowLeft className="tw:shrink-0" size={14} />,
  },
];

export const renderTruncatedPath = (path: string) => {
  if (!path) {
    return path;
  }

  const items: BreadcrumbItemType[] = path
    .split('>')
    .map((label, index) => ({ id: String(index), label: label.trim() }));

  return (
    // first + … + last at 80px each fits the summary panel's lineage card.
    <Breadcrumbs
      items={items}
      maxItemWidth={80}
      maxItems={2}
      size="xs"
      type="text"
    />
  );
};

/**
 * The domain the lineage graph is scoped to: the active domain of a
 * domain-restricted user, or none.
 */
export const getLineageDomainScope = (
  isDomainRestricted: boolean,
  activeDomain: string
): string | undefined =>
  isDomainRestricted && activeDomain !== DEFAULT_DOMAIN_VALUE
    ? activeDomain
    : undefined;

export const addBaseNodeDepthToNodes = (
  baseNodeDepth: number,
  nodes: Record<string, NodeData>
): Record<string, NodeData> => {
  return Object.fromEntries(
    Object.entries(nodes).map(([key, nodeData]) => [
      key,
      { ...nodeData, nodeDepth: (nodeData.nodeDepth ?? 0) + baseNodeDepth },
    ])
  );
};
