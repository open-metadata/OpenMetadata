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

import { AxiosError } from 'axios';
import { TFunction } from 'i18next';
import { uniqBy } from 'lodash';
import { EntityType } from '../../../../enums/entity.enum';
import { GlossaryTerm } from '../../../../generated/entity/data/glossaryTerm';
import { Metric } from '../../../../generated/entity/data/metric';
import { Table } from '../../../../generated/entity/data/table';
import {
  EdgeDetails,
  LineageData,
} from '../../../../interface/lineage.interface';
import {
  getCatalogMetric,
  getCatalogTable,
  getCatalogTerm,
} from '../../../../rest/catalogItemAPI';
import { getLineageDataByFQN } from '../../../../rest/lineageAPI';
import { getTestCaseExecutionSummary } from '../../../../rest/testAPI';
import { getTextFromHtmlString } from '../../../../utils/BlockEditorPureUtils';
import { getEntityLinkFromType } from '../../../../utils/EntityLinkUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { getTierTags } from '../../../../utils/TablePureUtils';
import {
  CatalogItemFacts,
  CatalogKind,
  LineageSide,
} from './catalogItem.types';

/** The kind of entity each block points at. */
export const ENTITY_TYPE: Record<CatalogKind, EntityType> = {
  table: EntityType.TABLE,
  metric: EntityType.METRIC,
  term: EntityType.GLOSSARY_TERM,
  lineage: EntityType.TABLE,
  quality: EntityType.TABLE,
};

const getFacts = (item: Table | Metric | GlossaryTerm, kind: CatalogKind) => ({
  name: getEntityName(item),
  fqn: item.fullyQualifiedName ?? '',
  link: getEntityLinkFromType(item.fullyQualifiedName ?? '', ENTITY_TYPE[kind]),
  isDeleted: item.deleted ?? false,
});

const getTier = (tags: Table['tags'] = []) => {
  const tier = getTierTags(tags);

  return tier?.displayName ?? tier?.tagFQN.split('.').pop();
};

const getOwnedSummary = (
  t: TFunction,
  label: string,
  owners: Table['owners']
) =>
  owners?.length
    ? t('message.entity-owned-by', {
        entity: label,
        owner: owners.map(getEntityName).join(', '),
      })
    : label;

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
    isMetric: items[0]?.type === EntityType.METRIC,
    others: Math.max(0, items.length - 1),
  };
};

const getTests = async ({ testSuite }: Table) => {
  const { success = 0, total = 0 } = testSuite?.id
    ? await getTestCaseExecutionSummary(testSuite.id)
    : {};

  return { passed: success, total };
};

const getLineage = async ({ fullyQualifiedName = '' }: Table) => {
  const data: LineageData = await getLineageDataByFQN({
    fqn: fullyQualifiedName,
    entityType: EntityType.TABLE,
  });

  return {
    upstream: getLineageSide(data.upstreamEdges, 'fromEntity'),
    downstream: getLineageSide(data.downstreamEdges, 'toEntity'),
  };
};

const readTable = async (
  id: string,
  kind: CatalogKind,
  t: TFunction
): Promise<CatalogItemFacts> => {
  const table = await getCatalogTable(id);

  return {
    ...getFacts(table, kind),
    summary: getOwnedSummary(t, t('label.table'), table.owners),
    ...(kind === 'table' && { tag: getTier(table.tags) }),
    ...(kind === 'quality' && { tests: await getTests(table) }),
    ...(kind === 'lineage' && { lineage: await getLineage(table) }),
  };
};

/** Reads what a block shows, as the person looking at it is allowed to see it. */
export const readCatalogItem = async (
  kind: CatalogKind,
  id: string,
  t: TFunction
): Promise<CatalogItemFacts> => {
  let facts: CatalogItemFacts;
  if (kind === 'metric') {
    const metric = await getCatalogMetric(id);
    facts = {
      ...getFacts(metric, kind),
      summary: getOwnedSummary(t, t('label.metric'), metric.owners),
      tag: getTier(metric.tags),
    };
  } else if (kind === 'term') {
    const term = await getCatalogTerm(id);
    facts = {
      ...getFacts(term, kind),
      summary: getTextFromHtmlString(term.description ?? ''),
      tag: term.entityStatus,
    };
  } else {
    facts = await readTable(id, kind, t);
  }

  return facts;
};

/** One key for everything that shows an item, so that it is read once. */
export const getCatalogItemQuery = (
  kind: CatalogKind,
  id: string,
  t: TFunction
) => ({
  queryKey: ['catalogItem', kind, id],
  queryFn: () => readCatalogItem(kind, id, t),
  retry: (count: number, error: Error) =>
    !(error as AxiosError).response?.status && count < 2,
});
