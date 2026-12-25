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

import { TFunction } from 'i18next';
import { compact, get } from 'lodash';
import { EntityType } from '../../../../enums/entity.enum';
import { SearchIndex } from '../../../../enums/search.enum';
import { TestSuiteType } from '../../../../enums/TestSuite.enum';
import { TestSuite } from '../../../../generated/tests/testSuite';
import { TagLabel } from '../../../../generated/type/tagLabel';
import { SearchSourceAlias } from '../../../../interface/search.interface';
import {
  searchEntityTypeCounts,
  searchQuery,
} from '../../../../rest/searchAPI';
import { getListTestSuitesBySearch } from '../../../../rest/testAPI';
import { getTextFromHtmlString } from '../../../../utils/BlockEditorPureUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import {
  BREADCRUMB_SEPARATOR,
  UNUSED_SOURCE_FIELDS,
} from '../../../platform/ai-shell/GlobalSearch/GlobalSearch.constants';
import {
  getEntityRowMeta,
  getFqnParents,
} from '../../../platform/ai-shell/GlobalSearch/useGlobalSearchResults';
import { CATALOG_ASSETS } from './catalogItem.constants';
import {
  AssetType,
  CatalogKind,
  CatalogOption,
  CatalogOptions,
} from './catalogItem.types';
import { getTagName, getTestWords, isAssetType } from './catalogItem.utils';

export const CATALOG_PAGE_SIZE = 20;
const ASSET_TYPES = Object.keys(CATALOG_ASSETS).filter(isAssetType);
const SEPARATOR = ' · ';
const EVERYTHING = '*';

interface CatalogSearch {
  kind: CatalogKind;
  query: string;
  /** One type of data asset, or all of them. */
  type?: AssetType;
  /** Counted from 1. */
  page: number;
}

/** Whether a block shows any kind of data asset, and so has a tab for each. */
export const hasAssetTypes = (kind: CatalogKind) =>
  kind === 'table' || kind === 'lineage';

const decodePart = (part: string) => {
  try {
    return decodeURIComponent(part);
  } catch {
    return part;
  }
};

/** The parts of an address, or none when it cannot be read as one. */
const readAddress = (text: string): string[] | undefined => {
  try {
    return new URL(text).pathname.split('/').filter(Boolean).map(decodePart);
  } catch {
    return undefined;
  }
};

/** What someone looks for. The address of an item's page looks for that item. */
export const toCatalogQuery = (text: string): string => {
  const typed = text.trim();
  const parts = /^https?:\/\/\S+$/.test(typed) ? readAddress(typed) : undefined;

  // A page can have a tab after the name, such as /table/a.b.c/lineage.
  return parts
    ? parts.find((part) => part.includes('.')) ?? parts.at(-1) ?? ''
    : typed;
};

const join = (parts: Array<string | undefined>) =>
  compact(parts).join(SEPARATOR);

export const toCatalogOption = (source: SearchSourceAlias): CatalogOption => {
  const entityType = source.entityType ?? '';
  const parents = getFqnParents(source.fullyQualifiedName ?? '');
  const description = getTextFromHtmlString(source.description);
  const owners = source.owners?.map(getEntityName).join(', ');
  let detail = join([getEntityRowMeta(entityType, parents), owners]);
  if (entityType === EntityType.METRIC) {
    detail = description || join([owners]);
  } else if (entityType === EntityType.GLOSSARY_TERM) {
    detail = join([parents.join(BREADCRUMB_SEPARATOR), description]);
  }

  return {
    id: source.id ?? '',
    entityType,
    name: getEntityName(source),
    detail,
    chips: compact([
      getTagName(get(source, 'tier') as TagLabel | undefined),
      getTagName(get(source, 'certification.tagLabel') as TagLabel | undefined),
    ]),
  };
};

const toTableWithTests = (suite: TestSuite, t: TFunction): CatalogOption => {
  const { id = '', fullyQualifiedName = '' } = suite.basicEntityReference ?? {};
  const { success = 0, total = 0 } = suite.summary ?? {};
  const parents = getFqnParents(fullyQualifiedName);

  return {
    id,
    entityType: EntityType.TABLE,
    name: getEntityName(suite.basicEntityReference),
    detail: join([
      getEntityRowMeta(EntityType.TABLE, parents),
      suite.owners?.map(getEntityName).join(', '),
    ]),
    chips: [],
    value: getTestWords(t, { passed: success, total }),
  };
};

const searchTablesWithTests = async (
  { query, page }: CatalogSearch,
  t: TFunction
): Promise<CatalogOptions> => {
  const { data, paging } = await getListTestSuitesBySearch({
    q: query ? `*${query}*` : undefined,
    fields: 'owners,summary',
    testSuiteType: TestSuiteType.basic,
    includeEmptyTestSuites: false,
    limit: CATALOG_PAGE_SIZE,
    offset: (page - 1) * CATALOG_PAGE_SIZE,
  });

  return {
    options: data
      .filter(({ basicEntityReference }) => basicEntityReference)
      .map((suite) => toTableWithTests(suite, t)),
    total: paging.total,
  };
};

const getIndex = (kind: CatalogKind) => {
  let index = SearchIndex.DATA_ASSET;
  if (kind === 'metric') {
    index = SearchIndex.METRIC;
  } else if (kind === 'term') {
    index = SearchIndex.GLOSSARY_TERM;
  }

  return index;
};

const searchItems = async (
  { kind, query, type, page }: CatalogSearch,
  ids?: string[]
): Promise<CatalogOptions> => {
  const types = type ? [type] : ASSET_TYPES;
  const { hits } = await searchQuery({
    query: query || EVERYTHING,
    searchIndex: getIndex(kind),
    pageNumber: page,
    pageSize: CATALOG_PAGE_SIZE,
    trackTotalHits: true,
    includeAggregations: false,
    excludeSourceFields: UNUSED_SOURCE_FIELDS,
    queryFilter: {
      query: {
        bool: {
          filter: compact([
            hasAssetTypes(kind) && { terms: { entityType: types } },
            ids && { terms: { 'id.keyword': ids } },
          ]),
        },
      },
    },
  });

  return {
    options: hits.hits.map(({ _source }) =>
      toCatalogOption(_source as SearchSourceAlias)
    ),
    total: hits.total.value,
  };
};

/** The items a block of a kind can show, as far as the person may see them. */
export const searchCatalog = (
  search: CatalogSearch,
  t: TFunction
): Promise<CatalogOptions> =>
  search.kind === 'quality'
    ? searchTablesWithTests(search, t)
    : searchItems(search);

/** Those of some items that a block of a kind can show. */
export const findCatalogOptions = async (
  kind: CatalogKind,
  ids: string[],
  type?: AssetType
): Promise<CatalogOption[]> =>
  (await searchItems({ kind, query: '', type, page: 1 }, ids)).options;

/** The types of data asset that match, in the order of their tabs. */
export const findAssetTypes = async (query: string): Promise<AssetType[]> => {
  const response = await searchEntityTypeCounts({
    query: query || EVERYTHING,
    searchIndex: [SearchIndex.DATA_ASSET],
  });
  const buckets: Array<{ key: string; doc_count: number }> = get(
    response,
    ['aggregations', 'entityType', 'buckets'],
    []
  );
  const found = new Set(
    buckets.filter(({ doc_count }) => doc_count > 0).map(({ key }) => key)
  );

  return ASSET_TYPES.filter((type) => found.has(type));
};
