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
  ArticleAgent,
  ArticleBlockLineage,
  ArticleDashboard,
  ArticleDataAsset,
  ArticleMetric,
  ArticleQuality,
  ArticleTerm,
  IconProps,
} from '@openmetadata/ui-core-components/icons';
import { FC } from 'react';
import { ENTITY_ICON_MAPPER } from '../../../../constants/Assets.constants';
import { EntityType } from '../../../../enums/entity.enum';
import { CatalogKind } from './catalogItem.types';

/** Those the design draws its own way. The others look as they do everywhere else. */
const TYPE_ICONS: Partial<Record<string, FC<IconProps>>> = {
  [EntityType.TABLE]: ArticleDataAsset,
  [EntityType.DASHBOARD]: ArticleDashboard,
  [EntityType.PIPELINE]: ArticleBlockLineage,
  [EntityType.MLMODEL]: ArticleAgent,
  [EntityType.METRIC]: ArticleMetric,
  [EntityType.GLOSSARY_TERM]: ArticleTerm,
};

export const KIND_ICONS: Record<CatalogKind, FC<IconProps>> = {
  table: ArticleDataAsset,
  metric: ArticleMetric,
  term: ArticleTerm,
  lineage: ArticleBlockLineage,
  quality: ArticleQuality,
};

const CatalogItemIcon: FC<{ type?: string; size: number }> = ({
  type = '',
  size,
}) => {
  const Icon =
    TYPE_ICONS[type] ?? ENTITY_ICON_MAPPER[type]?.icon ?? ArticleDataAsset;

  return <Icon aria-hidden="true" className="tw:flex-none" size={size} />;
};

export default CatalogItemIcon;
