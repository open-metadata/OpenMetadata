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
import { AxiosError } from 'axios';
import { TFunction } from 'i18next';
import { uniqBy } from 'lodash';
import { EntityType } from '../../../../enums/entity.enum';
import { TestSuite } from '../../../../generated/tests/testCase';
import { AssetCertification } from '../../../../generated/type/assetCertification';
import { EntityReference } from '../../../../generated/entity/type';
import { TagLabel } from '../../../../generated/type/tagLabel';
import {
  EdgeDetails,
  LineageData,
} from '../../../../interface/lineage.interface';
import { getCatalogItem } from '../../../../rest/catalogItemAPI';
import { getLineageDataByFQN } from '../../../../rest/lineageAPI';
import { getTestCaseExecutionSummary } from '../../../../rest/testAPI';
import { getTextFromHtmlString } from '../../../../utils/BlockEditorPureUtils';
import { getEntityLinkFromType } from '../../../../utils/EntityLinkUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { getTierTags } from '../../../../utils/TablePureUtils';
import {
  getEntityRowMeta,
  getFqnParents,
} from '../../../platform/ai-shell/GlobalSearch/useGlobalSearchResults';
import { CATALOG_ASSETS } from './catalogItem.constants';
import {
  AssetType,
  CatalogItemFacts,
  CatalogItemKey,
  LineageSide,
} from './catalogItem.types';

/** The parts of any kind of entity that a block shows. */
interface CatalogEntity {
  name: string;
  displayName?: string;
  fullyQualifiedName?: string;
  description?: string;
  deleted?: boolean;
  owners?: EntityReference[];
  tags?: TagLabel[];
  certification?: AssetCertification;
  entityStatus?: EntityStatus;
  testSuite?: TestSuite;
}

export const isAssetType = (type?: string | null): type is AssetType =>
  Object.keys(CATALOG_ASSETS).some((known) => known === type);

/** The kind of entity a block points at. */
export const getItemType = ({
  kind,
  assetType,
}: Pick<CatalogItemKey, 'assetType' | 'kind'>): EntityType => {
  let type: EntityType = assetType ?? EntityType.TABLE;
  if (kind === 'metric') {
    type = EntityType.METRIC;
  } else if (kind === 'term') {
    type = EntityType.GLOSSARY_TERM;
  }

  return type;
};

/** Where the API has the entities of a type. */
export const getItemPath = (type: EntityType): string => {
  let path = type === EntityType.METRIC ? 'metrics' : 'glossaryTerms';
  if (isAssetType(type)) {
    path = CATALOG_ASSETS[type].path;
  }

  return path;
};

const getFields = ({ kind }: CatalogItemKey) => {
  let fields = 'owners,tags,certification';
  if (kind === 'term') {
    // Terms have no certification, and the API refuses fields it does not know.
    fields = 'owners,tags';
  } else if (kind === 'quality') {
    fields = 'owners,tags,certification,testSuite';
  }

  return fields;
};

export const getTagName = (tag?: TagLabel) =>
  tag?.displayName ?? tag?.name ?? tag?.tagFQN.split('.').pop();

const getCertification = ({ certification }: CatalogEntity) => {
  const label = certification?.tagLabel;
  const name = getTagName(label);

  return label && name ? { name, fqn: label.tagFQN } : undefined;
};

export const getLineageSide = (
  edges: Record<string, EdgeDetails>,
  end: 'fromEntity' | 'toEntity'
): LineageSide => {
  const items = uniqBy(
    Object.values(edges).map((edge) => edge[end]),
    'fullyQualifiedName'
  );

  return {
    name: items[0]?.fullyQualifiedName,
    type: items[0]?.type,
    others: Math.max(0, items.length - 1),
  };
};

const getTests = async ({ testSuite }: CatalogEntity) => {
  const { success = 0, total = 0 } = testSuite?.id
    ? await getTestCaseExecutionSummary(testSuite.id)
    : {};

  return { passed: success, total };
};

const getLineage = async (
  { fullyQualifiedName = '' }: CatalogEntity,
  entityType: EntityType
) => {
  const data: LineageData = await getLineageDataByFQN({
    fqn: fullyQualifiedName,
    entityType,
  });

  return {
    upstream: getLineageSide(data.upstreamEdges, 'fromEntity'),
    downstream: getLineageSide(data.downstreamEdges, 'toEntity'),
  };
};

/** Reads what a block shows, as the person looking at it is allowed to see it. */
export const readCatalogItem = async (
  item: CatalogItemKey
): Promise<CatalogItemFacts> => {
  const type = getItemType(item);
  const entity = await getCatalogItem<CatalogEntity>(
    getItemPath(type),
    item.id,
    getFields(item)
  );
  const fqn = entity.fullyQualifiedName ?? '';

  return {
    name: getEntityName(entity),
    fqn,
    entityType: type,
    link: getEntityLinkFromType(fqn, type),
    isDeleted: entity.deleted ?? false,
    place: getEntityRowMeta(type, getFqnParents(fqn)),
    description: getTextFromHtmlString(entity.description),
    owners: entity.owners ?? [],
    tier: getTagName(getTierTags(entity.tags ?? [])),
    certification: getCertification(entity),
    status: item.kind === 'term' ? entity.entityStatus : undefined,
    ...(item.kind === 'quality' && { tests: await getTests(entity) }),
    ...(item.kind === 'lineage' && {
      lineage: entity.deleted ? undefined : await getLineage(entity, type),
    }),
  };
};

/** One key for everything that shows an item, so that it is read once. */
export const getCatalogItemQuery = (item: CatalogItemKey) => ({
  queryKey: ['catalogItem', item.kind, getItemType(item), item.id],
  queryFn: () => readCatalogItem(item),
  retry: (count: number, error: Error) =>
    !(error as AxiosError).response?.status && count < 2,
});

/** For example "9 of 9 tests pass". */
export const getTestWords = (
  t: TFunction,
  { passed, total }: { passed: number; total: number }
): string =>
  total > 0
    ? t('message.tests-passing', { passed, total })
    : t('message.no-tests-yet');
