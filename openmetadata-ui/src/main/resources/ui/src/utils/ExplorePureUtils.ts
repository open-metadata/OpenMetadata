/*
 *  Copyright 2023 Collate.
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
import type { OldJsonTree } from '@react-awesome-query-builder/ui';
import type { AxiosError } from 'axios';
import {
  castArray,
  get,
  isEmpty,
  isObject,
  isString,
  isUndefined,
  omit,
} from 'lodash';
import type { Bucket } from 'Models';
import Qs, { ParsedQs } from 'qs';
import type { Key } from 'react';
import type {
  ExploreQuickFilterField,
  SearchHitCounts,
} from '../components/Explore/ExplorePage.interface';
import type {
  DatabaseFields,
  ExploreTreeNode,
} from '../components/Explore/ExploreTree/ExploreTree.interface';
import type { SearchDropdownOption } from '../components/SearchDropdown/SearchDropdown.interface';
import { NULL_OPTION_KEY } from '../constants/AdvancedSearch.constants';
import {
  ES_EXCEPTION_SHARDS_FAILED,
  FAILED_TO_FIND_INDEX_ERROR,
  INITIAL_SORT_FIELD,
} from '../constants/explore.constants';
import { EntityFields } from '../enums/AdvancedSearch.enum';
import { SORT_ORDER } from '../enums/common.enum';
import { EntityType } from '../enums/entity.enum';
import type { ExploreSearchIndex } from '../interface/discovery/explore.interface';
import type { Aggregations } from '../interface/search.interface';
import type {
  EsBoolQuery,
  QueryFieldInterface,
  QueryFilterInterface,
  TabsInfoData,
} from '../pages/ExplorePage/ExplorePage.interface';
import { t, translateWithNestedKeys } from './i18next/LocalUtil';

export const getParseValueFromLocation = (
  filters: Array<QueryFieldInterface>,
  dataLookUp: SearchDropdownOption[]
): Record<string, SearchDropdownOption[]> => {
  const dataLookupMap = new Map(
    dataLookUp.map((option) => [option.key, option])
  );
  const result: Record<string, SearchDropdownOption[]> = {};

  for (const filter of filters) {
    let key = '';
    let value = '';
    let customLabel = false;
    if (filter.term) {
      key = Object.keys(filter.term)[0];
      value = filter.term[key] as string;
    } else {
      key =
        (filter?.bool?.must_not as QueryFieldInterface)?.exists?.field ?? '';
      value = NULL_OPTION_KEY;
      customLabel = true;
    }

    const dataCategory = dataLookupMap.get(key);

    if (dataCategory) {
      result[dataCategory.label] = result[dataCategory.label] || [];
      result[dataCategory.label].push({
        key: value,
        label: !customLabel
          ? value
          : t('label.no-entity', {
              entity: translateWithNestedKeys(
                dataCategory.label,
                dataCategory.labelKeyOptions
              ),
            }),
      });
    }
  }

  return result;
};

/**
 * The values a `must` clause can offer the chips: its `should` options, or
 * itself when it is a plain `term`. A chip edit rebuilds the clause as a bare
 * `should`, so a `bool` that carries anything else (`must_not`, `filter`, a
 * `minimum_should_match` other than 1) offers none and stays whole.
 */
const getChipCandidates = (
  clause: QueryFieldInterface
): QueryFieldInterface[] => {
  const { bool } = clause;

  if (bool?.should) {
    const rebuildsUnchanged =
      isEmpty(omit(bool, ['should', 'minimum_should_match'])) &&
      (bool.minimum_should_match ?? 1) === 1;

    return rebuildsUnchanged
      ? castArray(bool.should as QueryFieldInterface | QueryFieldInterface[])
      : [];
  }

  return clause.term ? [clause] : [];
};

export const getSelectedValuesFromQuickFilter = (
  dropdownItems: SearchDropdownOption[],
  queryFilter?: QueryFilterInterface
) => {
  if (!queryFilter) {
    return null;
  }

  const mustFilters: Array<QueryFieldInterface> = (
    get(queryFilter, 'query.bool.must', []) as QueryFieldInterface[]
  ).flatMap(getChipCandidates);
  const combinedData: Record<string, SearchDropdownOption[]> = {};

  dropdownItems.forEach((item) => {
    const data = getParseValueFromLocation(mustFilters, [item]);
    combinedData[item.label] = data[item.label] || [];
  });

  return combinedData;
};

export const findActiveSearchIndex = (
  obj: SearchHitCounts,
  tabsData: Record<ExploreSearchIndex, TabsInfoData>,
  topHitIndex?: ExploreSearchIndex
): ExploreSearchIndex | null => {
  const keysInOrder = Object.keys(tabsData) as ExploreSearchIndex[];
  const keysWithHits = keysInOrder.filter((key) => obj[key] > 0);

  if (topHitIndex && keysWithHits.includes(topHitIndex)) {
    return topHitIndex;
  }

  return keysWithHits.reduce<ExploreSearchIndex | null>(
    (activeKey, key) =>
      activeKey === null || obj[key] > obj[activeKey] ? key : activeKey,
    null
  );
};

export const getAggregations = (data: Aggregations) => {
  return Object.fromEntries(
    Object.entries(data).map(([key, value]) => [
      key.replace('sterms#', ''),
      value,
    ])
  ) as Aggregations;
};

export const getQuickFilterQuery = (data: ExploreQuickFilterField[]) => {
  const must: QueryFieldInterface[] = [];
  data.forEach((filter) => {
    if (!isEmpty(filter.value)) {
      const should: QueryFieldInterface[] = [];
      if (filter.value) {
        filter.value.forEach((filterValue) => {
          const term: Record<string, string> = {};
          term[filter.key] = filterValue.key;
          should.push({ term });
        });
      }

      must.push({
        bool: { should },
      });
    }
  });

  const quickFilterQuery = isEmpty(must)
    ? undefined
    : {
        query: { bool: { must } },
      };

  return quickFilterQuery;
};

export const extractTermKeys = (objects: QueryFieldInterface[]): string[] => {
  const termKeys: string[] = [];

  objects.forEach((obj: QueryFieldInterface) => {
    if (obj.term) {
      const keys = Object.keys(obj.term);
      termKeys.push(...keys);
    }
  });

  return termKeys;
};

export const getExploreQueryFilterMust = (data: ExploreQuickFilterField[]) => {
  const must = [] as Array<QueryFieldInterface>;

  data.forEach((filter) => {
    if (!isEmpty(filter.value)) {
      const should = [] as Array<QueryFieldInterface>;

      const queryFieldKey =
        filter.key === EntityFields.ENTITY_TYPE
          ? EntityFields.ENTITY_TYPE_KEYWORD
          : filter.key;

      const shouldLowerCase = filter.key === EntityFields.ENTITY_TYPE;

      filter.value?.forEach((filterValue) => {
        const termValue = shouldLowerCase
          ? filterValue.key.toLowerCase()
          : filterValue.key;

        const term = {
          [queryFieldKey]: termValue,
        };

        if (filterValue.key === NULL_OPTION_KEY) {
          should.push({
            bool: {
              must_not: { exists: { field: queryFieldKey } },
            },
          });
        } else {
          should.push({ term });
        }
      });

      if (should.length > 0) {
        must.push({ bool: { should } });
      }
    }
  });

  return must;
};

export const getSubLevelHierarchyKey = (
  isDatabaseHierarchy = false,
  filterField?: ExploreQuickFilterField[],
  key?: EntityFields,
  value?: string
) => {
  const queryFilter = {
    query: { bool: {} },
  };

  if ((key && value) || filterField) {
    (queryFilter.query.bool as EsBoolQuery).must = isUndefined(filterField)
      ? { term: { [key ?? '']: value } }
      : getExploreQueryFilterMust(filterField);
  }

  const bucketMapping = isDatabaseHierarchy
    ? {
        [EntityFields.SERVICE_TYPE]: EntityFields.SERVICE,
        [EntityFields.SERVICE]: EntityFields.DATABASE_DISPLAY_NAME,
        [EntityFields.DATABASE_DISPLAY_NAME]:
          EntityFields.DATABASE_SCHEMA_DISPLAY_NAME,
        [EntityFields.DATABASE_SCHEMA_DISPLAY_NAME]: EntityFields.ENTITY_TYPE,
      }
    : {
        [EntityFields.SERVICE_TYPE]: EntityFields.SERVICE,
        [EntityFields.SERVICE]: EntityFields.ENTITY_TYPE,
      };

  return {
    bucket: bucketMapping[key as DatabaseFields] ?? EntityFields.SERVICE_TYPE,
    queryFilter,
  };
};

export const updateTreeData = (
  list: ExploreTreeNode[],
  key: Key,
  children: ExploreTreeNode[]
): ExploreTreeNode[] =>
  list.map((node) => {
    if (node.key === key) {
      return {
        ...node,
        children,
      };
    }
    if (node.children) {
      return {
        ...node,
        children: updateTreeData(node.children, key, children),
      };
    }

    return node;
  });

export const updateCountsInTreeData = (
  list: ExploreTreeNode[],
  key: Key,
  count: number
): ExploreTreeNode[] =>
  list.map((node) => {
    if (node.key === key) {
      return {
        ...node,
        count: count ?? 0,
      };
    }
    if (node.children) {
      return {
        ...node,
        children: updateCountsInTreeData(node.children, key, count),
      };
    }

    return node;
  });

export const getQuickFilterObject = (
  bucketKey: EntityFields,
  bucketValue: string
) => {
  return {
    label: bucketKey,
    key: bucketKey,
    value: [
      {
        key: bucketValue,
        label: bucketValue,
      },
    ],
  };
};

export const getQuickFilterObjectForEntities = (
  bucketKey: EntityFields,
  bucketValues: EntityType[]
) => {
  return {
    label: bucketKey,
    key: bucketKey,
    value: bucketValues.map((value) => ({
      key: value,
      label: value,
    })),
  };
};

export const updateTreeDataWithCounts = (
  exploreTreeNodes: ExploreTreeNode[],
  entityCounts: Bucket[]
) => {
  return exploreTreeNodes.map((node) => {
    if ((node.data?.childEntities ?? []).length > 0) {
      let totalCount = 0;
      node.data?.childEntities?.forEach((child) => {
        const count = entityCounts.find(
          (count) => count.key === child
        )?.doc_count;
        totalCount += count ?? 0;
      });
      node.totalCount = totalCount;
    }

    if (node.children) {
      let totalCount = 0;
      node.children.forEach((child) => {
        const count = entityCounts.find(
          (count) => count.key === child.key
        )?.doc_count;
        child.count = count ?? 0;
        totalCount += child.count;
      });
      node.totalCount = totalCount;
    }

    return node;
  });
};

/**
 * Refresh the category-level counts on the given tree without discarding the
 * lazily-loaded children the user has expanded. A filter or browse change
 * re-scopes only the root counts and the static governance/domain leaves (whose
 * key is an entity type); the lazily-loaded hierarchical nodes are recognised by
 * their `filterField` and left untouched, so they keep their own counts, keys,
 * and expansion. Rebuilding from the static tree instead would collapse the tree
 * and drop the current selection — see ExploreTree's count refresh.
 *
 * Returns new root-level objects (shallow copies) rather than mutating the input
 * — "no full rebuild", not "in-place mutation".
 */
export const refreshRootCounts = (
  nodes: ExploreTreeNode[],
  entityCounts: Bucket[]
): ExploreTreeNode[] =>
  nodes.map((node) => {
    const updatedNode: ExploreTreeNode = { ...node };
    const childEntities = node.data?.childEntities ?? [];
    if (!isEmpty(childEntities)) {
      updatedNode.totalCount = childEntities.reduce(
        (total, child) =>
          total +
          (entityCounts.find((count) => count.key === child)?.doc_count ?? 0),
        0
      );
    }
    if (node.children) {
      updatedNode.children = node.children.map((child) =>
        child.data?.filterField
          ? child
          : {
              ...child,
              count:
                entityCounts.find((count) => count.key === child.key)
                  ?.doc_count ?? 0,
            }
      );
    }

    return updatedNode;
  });

/**
 * Reconcile the root categories after a count refresh: keep the live (expanded)
 * root node when it still exists so its loaded children and the current
 * selection survive, and fall back to the static node for a root that re-enters
 * the presence set. Seeding from the freshly computed present roots — rather
 * than the live tree alone — is what lets a category that an earlier text query
 * dropped to zero reappear instead of staying gone until a full reload.
 */
export const reconcilePresentRoots = (
  presentRoots: ExploreTreeNode[],
  liveRoots: ExploreTreeNode[]
): ExploreTreeNode[] => {
  const liveRootByKey = new Map(liveRoots.map((node) => [node.key, node]));

  return presentRoots.map((node) => liveRootByKey.get(node.key) ?? node);
};

/**
 * Given the explore tree root nodes and the entity types selected in the Data
 * Assets filter, return the set of root keys whose service category contains
 * none of the selected entity types. Those roots are grayed out so the user
 * cannot browse into services that can't hold the selected asset type — e.g.
 * selecting "Table" disables every non-Database service, since a table only
 * belongs to a Database Service. An empty selection disables nothing.
 */
export const getDisabledExploreTreeKeys = (
  treeNodes: ExploreTreeNode[],
  selectedEntityTypes: string[],
  options?: { disableEmptyRoots?: boolean }
): Set<string> => {
  const disabledKeys = new Set<string>();
  const disableEmptyRoots = options?.disableEmptyRoots ?? false;
  const hasSelectedEntityTypes = !isEmpty(selectedEntityTypes);
  if (hasSelectedEntityTypes || disableEmptyRoots) {
    // Compare case-insensitively: a few entity types are aggregated in a
    // different case than their EntityType enum value (e.g. tableColumn), and
    // no two entity types differ only by case, so this is safe.
    const selected = new Set(
      selectedEntityTypes.map((entityType) => entityType.toLowerCase())
    );
    treeNodes.forEach((node) => {
      const childEntities = node.data?.childEntities ?? [];
      const containsSelectedType = childEntities.some((entityType) =>
        selected.has(entityType.toLowerCase())
      );
      const hasNoDrillDownMatches =
        disableEmptyRoots &&
        typeof node.totalCount === 'number' &&
        node.totalCount <= 0;

      if (
        (hasSelectedEntityTypes && !containsSelectedType) ||
        hasNoDrillDownMatches
      ) {
        disabledKeys.add(node.key);
      }
    });
  }

  return disabledKeys;
};

/**
 * Whether an entity-type leaf bucket should appear in the explore tree given
 * the Data Assets selection. With no selection every type shows; otherwise
 * only the selected types do (Table-only must not surface Columns). Compared
 * case-insensitively because leaf buckets are camelCase (tableColumn) while
 * the quick-filter values are lowercased (tablecolumn).
 */
export const isEntityTypeBucketSelected = (
  bucketKey: string,
  selectedEntityTypes: string[]
): boolean =>
  isEmpty(selectedEntityTypes) ||
  selectedEntityTypes.some(
    (entityType) => entityType.toLowerCase() === bucketKey.toLowerCase()
  );

const isBrowsePathOption = (option: unknown): boolean =>
  typeof option === 'object' &&
  option !== null &&
  typeof (option as Record<string, unknown>).key === 'string';

const isBrowsePathField = (
  field: unknown
): field is ExploreQuickFilterField => {
  const record =
    field && typeof field === 'object'
      ? (field as Record<string, unknown>)
      : undefined;
  const value = record?.value;
  const hasValidValue =
    value === undefined ||
    (Array.isArray(value) && value.every(isBrowsePathOption));

  return typeof record?.key === 'string' && hasValidValue;
};

/**
 * The browse location selected in the explore tree, kept in its own
 * `browsePath` URL param (ordered ExploreQuickFilterField[] — category,
 * serviceType, service, database, schema). It ANDs with the dropdown
 * `quickFilter`, so browsing never clears filters and vice versa.
 * The param is untrusted URL input — malformed elements are dropped so
 * crafted/legacy deep links degrade to an empty browse path.
 */
export const parseBrowsePathFields = (
  browsePath?: unknown
): ExploreQuickFilterField[] => {
  let result: ExploreQuickFilterField[] = [];
  if (isString(browsePath) && !isEmpty(browsePath)) {
    try {
      const parsed: unknown = JSON.parse(browsePath);
      if (Array.isArray(parsed)) {
        result = parsed.filter(isBrowsePathField);
      }
    } catch {
      result = [];
    }
  }

  return result;
};

/**
 * Extract a query_filter object's `must` clauses as an array.
 */
export const getQueryFilterMust = (
  queryFilter?: unknown
): QueryFieldInterface[] => {
  const parsedMust = get(queryFilter, 'query.bool.must');

  if (Array.isArray(parsedMust)) {
    return parsedMust;
  }

  if (parsedMust) {
    return [parsedMust];
  }

  return [];
};

/**
 * Parse the active quick-filter URL param into its `must` clauses so the
 * explore tree counts can reflect the same filters the result list does
 * (entity type, tier, owner, …). Returns [] for an absent/invalid param.
 */
export const getQuickFilterMust = (
  quickFilter?: unknown
): QueryFieldInterface[] => {
  if (isString(quickFilter) && !isEmpty(quickFilter)) {
    try {
      return getQueryFilterMust(JSON.parse(quickFilter));
    } catch {
      return [];
    }
  }

  return [];
};

/**
 * The part of a quickFilter that no filter chip represents. Links into Explore
 * send clauses the chips cannot show (a `must_not`, a nested owner query, a
 * plain `term` on a field with no dropdown); rebuilding the filter from the
 * chips alone dropped them. A `must` clause belongs to the chips once it yields
 * a chip value — the parse `getSelectedValuesFromQuickFilter` runs, which also
 * reads a plain `term` on a dropdown field, as the curated-assets link sends —
 * so a removed chip cannot come back from a kept clause.
 *
 * Trade-off: one chip value is enough, so a clause mixing chip options with
 * others (`should: [term tier, prefix tier]`) goes to the chips, and the first
 * chip edit drops the `prefix`. Counting it only when every option is a chip
 * would keep it, but then `getSelectedValuesFromQuickFilter` must skip that
 * clause too, or a removed chip would come back. No link sends that mix today.
 */
export const getNonChipQuickFilter = (
  dropdownItems: SearchDropdownOption[],
  quickFilter?: QueryFilterInterface
): QueryFilterInterface | undefined => {
  const nonChipMust = getQueryFilterMust(quickFilter).filter((clause) =>
    isEmpty(getParseValueFromLocation(getChipCandidates(clause), dropdownItems))
  );
  const otherBool = omit(quickFilter?.query?.bool, 'must');
  const bool = isEmpty(nonChipMust)
    ? otherBool
    : { ...otherBool, must: nonChipMust };

  return isEmpty(bool) ? undefined : { query: { bool } };
};

/** ANDs the chips' `must` clauses onto the part of the quickFilter no chip represents. */
export const buildQuickFilterWithChips = (
  chipMust: QueryFieldInterface[],
  nonChipQuickFilter?: QueryFilterInterface
): QueryFilterInterface | undefined => {
  const must = [...chipMust, ...getQueryFilterMust(nonChipQuickFilter)];
  const otherBool = omit(nonChipQuickFilter?.query?.bool, 'must');
  const bool = isEmpty(must) ? otherBool : { ...otherBool, must };

  return isEmpty(bool) ? undefined : { query: { bool } };
};

const SERVICE_DRILL_DOWN_KEYS: ReadonlySet<string> = new Set([
  EntityFields.SERVICE_TYPE,
  EntityFields.SERVICE,
]);

const getTermKeysFromQuery = (query: unknown): string[] => {
  if (Array.isArray(query)) {
    return query.flatMap(getTermKeysFromQuery);
  }

  if (typeof query !== 'object' || query === null) {
    return [];
  }

  const record = query as Record<string, unknown>;
  const term = record.term;
  const termKeys =
    typeof term === 'object' && term !== null ? Object.keys(term) : [];

  return [
    ...termKeys,
    ...Object.entries(record)
      .filter(([key]) => key !== 'term')
      .flatMap(([, value]) => getTermKeysFromQuery(value)),
  ];
};

export const hasServiceDrillDownFilter = (
  quickFilter?: unknown,
  browsePath?: unknown,
  queryFilter?: unknown
): boolean => {
  const quickFilterKeys = getTermKeysFromQuery(getQuickFilterMust(quickFilter));
  const queryFilterKeys = getTermKeysFromQuery(getQueryFilterMust(queryFilter));
  const browsePathKeys = parseBrowsePathFields(browsePath).map(
    (field) => field.key
  );

  return [...quickFilterKeys, ...queryFilterKeys, ...browsePathKeys].some(
    (key) => SERVICE_DRILL_DOWN_KEYS.has(key)
  );
};

/**
 * Build the explore-tree count query. Every level aggregates over the
 * dataAsset index so a node's count is the total matching objects in its
 * subtree (parent >= child), not the immediate children of a per-entity index.
 * It ANDs: the node's browse hierarchy, the active quick filters, and — at a
 * category root — the category's own entity types so e.g. Databases stays
 * scoped to its family.
 */
export const buildTreeCountQueryFilter = ({
  baseQueryFilter,
  isRoot,
  childEntities,
  activeQuickFilter,
  activeBrowsePath,
  activeQueryFilter,
}: {
  baseQueryFilter: { query: { bool: EsBoolQuery } };
  isRoot: boolean;
  childEntities: string[];
  activeQuickFilter?: unknown;
  activeBrowsePath?: unknown;
  activeQueryFilter?: unknown;
}): { query: { bool: { must: QueryFieldInterface[] } } } => {
  const must: QueryFieldInterface[] = [];
  const baseMust = baseQueryFilter?.query?.bool?.must;
  if (baseMust) {
    must.push(
      ...((Array.isArray(baseMust)
        ? baseMust
        : [baseMust]) as QueryFieldInterface[])
    );
  }
  if (isRoot && !isEmpty(childEntities)) {
    must.push({
      bool: {
        should: childEntities.map((entityType) => ({
          term: { 'entityType.keyword': entityType.toLowerCase() },
        })),
      },
    });
  }
  must.push(...getQuickFilterMust(activeQuickFilter));
  must.push(...getQueryFilterMust(activeQueryFilter));
  must.push(
    ...getExploreQueryFilterMust(parseBrowsePathFields(activeBrowsePath))
  );

  return { query: { bool: { must } } };
};

export const isElasticsearchError = (error: unknown): boolean => {
  if (!error) {
    return false;
  }

  const axiosError = error as AxiosError;
  if (!axiosError.response?.data) {
    return false;
  }

  const data = axiosError.response.data as Record<string, unknown>;
  const message = data.message as string;

  return (
    !!message &&
    (message.includes(FAILED_TO_FIND_INDEX_ERROR) ||
      message.includes(ES_EXCEPTION_SHARDS_FAILED))
  );
};

export const getBrowsePathQueryFilter = (
  browseFields: ExploreQuickFilterField[]
): QueryFilterInterface | undefined => {
  const must = getExploreQueryFilterMust(browseFields);

  return isEmpty(must)
    ? undefined
    : ({ query: { bool: { must } } } as QueryFilterInterface);
};

/**
 * Removing a browse chip truncates the path from that level down — removing
 * "Service" also drops the database and schema picked beneath it.
 */
export const truncateBrowsePath = (
  browseFields: ExploreQuickFilterField[],
  levelKey: string
): ExploreQuickFilterField[] => {
  const levelIndex = browseFields.findIndex((field) => field.key === levelKey);

  return levelIndex < 0 ? browseFields : browseFields.slice(0, levelIndex);
};

const CANONICAL_ENTITY_TYPES = new Map(
  Object.values(EntityType).map((value) => [value.toLowerCase(), value])
);

/**
 * Search aggregations return entityType values in lowercase ("tablecolumn")
 * while the EntityType enum and display-label maps use camelCase
 * ("tableColumn"). Resolve any casing to the canonical enum value so labels
 * and icons keep working regardless of which layer produced the key.
 */
export const getCanonicalEntityType = (entityTypeKey: string): string =>
  CANONICAL_ENTITY_TYPES.get(entityTypeKey.toLowerCase()) ?? entityTypeKey;

const getBrowsePathSignature = (fields: ExploreQuickFilterField[]): string =>
  fields
    .map(
      (field) =>
        `${field.key}=${(field.value ?? [])
          .map((option) => option.key.toLowerCase())
          .sort()
          .join(',')}`
    )
    .join('|');

/**
 * A browse path that selects a whole category root (e.g. clicking "Databases")
 * is a single entity-type field carrying that category's entity types.
 */
const isCategoryBrowsePath = (
  browseFields: ExploreQuickFilterField[]
): boolean =>
  browseFields.length === 1 && browseFields[0].key === EntityFields.ENTITY_TYPE;

/**
 * Whether a category root node owns exactly the entity types of a category
 * browse field — the root carries no `filterField`, so it is matched on its
 * `childEntities` set instead.
 */
const categoryRootMatchesPath = (
  node: ExploreTreeNode,
  categoryField: ExploreQuickFilterField
): boolean => {
  const childEntities = (node.data?.childEntities ?? [])
    .map((entityType) => entityType.toLowerCase())
    .sort()
    .join(',');
  const targetEntities = (categoryField.value ?? [])
    .map((option) => option.key.toLowerCase())
    .sort()
    .join(',');

  return Boolean(node.data?.isRoot) && childEntities === targetEntities;
};

/**
 * Find the loaded tree node that corresponds to a browse path, so the tree
 * highlight can follow chip removals — dropping the Service chip moves the
 * selection back up to the category root.
 */
export const findTreeNodeKeyByBrowsePath = (
  treeNodes: ExploreTreeNode[],
  browseFields: ExploreQuickFilterField[]
): string | null => {
  let result: string | null = null;
  if (!isEmpty(browseFields)) {
    const targetSignature = getBrowsePathSignature(browseFields);
    const isCategoryPath = isCategoryBrowsePath(browseFields);

    const visit = (nodes: ExploreTreeNode[]) => {
      nodes.forEach((node) => {
        if (result) {
          return;
        }
        if (isCategoryPath && categoryRootMatchesPath(node, browseFields[0])) {
          result = node.key;

          return;
        }
        if (
          node.data?.filterField &&
          getBrowsePathSignature(node.data.filterField) === targetSignature
        ) {
          result = node.key;

          return;
        }
        if (node.children) {
          visit(node.children);
        }
      });
    };
    visit(treeNodes);

    // Deep links and reloads start with only the shallow levels loaded —
    // fall back to the deepest loaded ancestor of the path so the tree still
    // shows where the user is browsing.
    if (!result && browseFields.length > 1) {
      result = findTreeNodeKeyByBrowsePath(
        treeNodes,
        browseFields.slice(0, -1)
      );
    }
  }

  return result;
};

/**
 * Keys of the loaded nodes that sit above the browsed node on the active
 * browse path. A tree rebuild (chip removal) or a deep link re-keys every
 * level below the roots, so the tree expands these to reveal the path again.
 * Category roots carry no filterField; once their totalCount is refreshed for
 * this browse path, the roots holding the path are the ones with matches.
 * Callers pass `rootCountsMatchPath: false` while the counts still reflect an
 * earlier path, or every populated root would open.
 */
export const getBrowsePathAncestorKeys = (
  treeNodes: ExploreTreeNode[],
  browseFields: ExploreQuickFilterField[],
  { rootCountsMatchPath = false }: { rootCountsMatchPath?: boolean } = {}
): string[] => {
  const keys: string[] = [];
  if (isEmpty(browseFields) || isCategoryBrowsePath(browseFields)) {
    return keys;
  }

  const visit = (nodes: ExploreTreeNode[]) => {
    nodes.forEach((node) => {
      const filterField = node.data?.filterField;
      const isMatchingRoot =
        rootCountsMatchPath && node.data?.isRoot && (node.totalCount ?? 0) > 0;
      const isPathAncestor =
        filterField &&
        filterField.length < browseFields.length &&
        getBrowsePathSignature(filterField) ===
          getBrowsePathSignature(browseFields.slice(0, filterField.length));
      if (isMatchingRoot || isPathAncestor) {
        keys.push(node.key);
      }
      if (node.children) {
        visit(node.children);
      }
    });
  };
  visit(treeNodes);

  return keys;
};

export const findTreeNodeByKey = (
  treeNodes: ExploreTreeNode[],
  key: string
): ExploreTreeNode | undefined => {
  let result: ExploreTreeNode | undefined;
  treeNodes.forEach((node) => {
    if (result) {
      return;
    }
    if (node.key === key) {
      result = node;
    } else if (node.children) {
      result = findTreeNodeByKey(node.children, key);
    }
  });

  return result;
};

/**
 * Whether the currently highlighted node already corresponds to the active
 * browse path — the browsed node itself, an entity-type leaf (Tables/Columns)
 * whose parent levels are that path, or a category root selected via a category
 * path. The browse-path sync uses this to leave such a selection alone: a leaf
 * click stores only the parent levels in browsePath (the type lands in
 * quickFilter), so re-deriving the highlight from browsePath would otherwise
 * snap the leaf back up to its schema; matching the root avoids a redundant
 * re-select on every refresh while a category is highlighted.
 */
export const isSelectionWithinBrowsePath = (
  treeNodes: ExploreTreeNode[],
  selectedKeys: string[],
  browseFields: ExploreQuickFilterField[]
): boolean => {
  let result = false;
  const selectedKey = selectedKeys[0];
  if (selectedKey && !isEmpty(browseFields)) {
    const node = findTreeNodeByKey(treeNodes, selectedKey);
    const filterField = node?.data?.filterField;
    if (filterField) {
      const targetSignature = getBrowsePathSignature(browseFields);
      const leafParentSignature = node?.isLeaf
        ? getBrowsePathSignature(filterField.slice(0, -1))
        : undefined;
      result =
        getBrowsePathSignature(filterField) === targetSignature ||
        leafParentSignature === targetSignature;
    } else if (node && isCategoryBrowsePath(browseFields)) {
      result = categoryRootMatchesPath(node, browseFields[0]);
    }
  }

  return result;
};

export const parseSearchParams = (
  search: string,
  queryFilter?: Record<string, unknown>
) => {
  const parsedSearch = Qs.parse(
    search.startsWith('?') ? search.substring(1) : search
  );

  const searchQueryParam = isString(parsedSearch.search)
    ? parsedSearch.search
    : '';

  const browseFields = parseBrowsePathFields(parsedSearch.browsePath);

  const sortValue = isString(parsedSearch.sort)
    ? parsedSearch.sort
    : INITIAL_SORT_FIELD;

  const sortOrder = isString(parsedSearch.sortOrder)
    ? parsedSearch.sortOrder
    : SORT_ORDER.DESC;

  const stringifiedQueryFilter = isEmpty(queryFilter)
    ? ''
    : JSON.stringify(queryFilter);
  const queryFilterContainsDeleted =
    stringifiedQueryFilter.includes('"deleted":');

  const showDeleted = queryFilterContainsDeleted
    ? undefined
    : parsedSearch.showDeleted === 'true';

  return {
    parsedSearch,
    searchQueryParam,
    browseFields,
    sortValue,
    sortOrder,
    showDeleted,
  };
};

export const getExploreResetFiltersSearchParams = (parsedSearch: ParsedQs) =>
  Qs.stringify({
    ...parsedSearch,
    browsePath: undefined,
    currentPage: '1',
    customPropertyFilter: undefined,
    quickFilter: undefined,
    queryFilter: undefined,
    showDeleted: undefined,
  });

// What the URL's `queryFilter` holds: the Elasticsearch filter Explore writes, or — on links written before that, and
// links other screens still build — the query builder's tree.
export const parseExploreQueryFilterParam = (
  value: unknown
): { queryFilter?: QueryFilterInterface; tree?: OldJsonTree } => {
  if (!isString(value)) {
    return {};
  }

  try {
    const parsed = JSON.parse(value);

    if (parsed?.type === 'group') {
      return { tree: parsed };
    }
    // The search rejects an empty query, so it is no filter.
    if (isObject(parsed?.query) && !isEmpty(parsed.query)) {
      return { queryFilter: parsed };
    }
  } catch {
    return {};
  }

  return {};
};

// The Custom Properties quick filter's URL value as one required clause: merged as-is, the top-level `should` an "any"
// filter produces would sit beside other filters' `must` clauses and stop being required.
export const getCustomPropertyQueryFilter = (
  value: unknown
): QueryFilterInterface | undefined => {
  const { queryFilter } = parseExploreQueryFilterParam(value);

  return queryFilter
    ? ({
        query: { bool: { must: [queryFilter.query] } },
      } as QueryFilterInterface)
    : undefined;
};

// The URL keeps the advanced search as the Elasticsearch filter it applies, not the builder tree it came from: the tree
// repeats ids, paths and widget state per rule, and a long one overflows the server's request header limit (HTTP 431).
export const getExploreClearQueryFilterSearchParams = (
  parsedSearch: ParsedQs,
  // `query` is absent when the builder holds no complete condition.
  queryFilter?: Partial<QueryFilterInterface>
) =>
  Qs.stringify({
    ...parsedSearch,
    currentPage: '1',
    queryFilter: queryFilter?.query ? JSON.stringify(queryFilter) : undefined,
  });
