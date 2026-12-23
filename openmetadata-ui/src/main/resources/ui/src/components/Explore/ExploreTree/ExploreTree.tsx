/*
 *  Copyright 2024 Collate.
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
import type { Selection } from '@openmetadata/ui-core-components';
import {
  Badge,
  Tooltip,
  Tree,
  Typography,
} from '@openmetadata/ui-core-components';
import { Database as DatabaseIcon } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { get, isEmpty, isString, isUndefined } from 'lodash';
import { Bucket } from 'Models';
import Qs from 'qs';
import {
  MutableRefObject,
  ReactNode,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { DEFAULT_DOMAIN_VALUE } from '../../../constants/constants';
import { DATA_DISCOVERY_DOCS } from '../../../constants/docs.constants';
import { EntityFields } from '../../../enums/AdvancedSearch.enum';
import { SIZE } from '../../../enums/common.enum';
import { EntityType } from '../../../enums/entity.enum';
import { ExplorePageTabs } from '../../../enums/Explore.enum';
import { SearchIndex } from '../../../enums/search.enum';
import { useDomainStore } from '../../../hooks/useDomainStore';
import { postAggregateFieldOptions } from '../../../rest/miscAPI';
import { searchQuery } from '../../../rest/searchAPI';
import { getPluralizeEntityName } from '../../../utils/EntityNameUtils';
import entityUtilClassBase from '../../../utils/EntityUtilClassBase';
import {
  buildTreeCountQueryFilter,
  findTreeNodeByKey,
  findTreeNodeKeyByBrowsePath,
  getAggregations,
  getBrowsePathAncestorKeys,
  getDisabledExploreTreeKeys,
  getExploreQueryFilterMust,
  getQueryFilterMust,
  getQuickFilterMust,
  getQuickFilterObject,
  getQuickFilterObjectForEntities,
  getSubLevelHierarchyKey,
  hasServiceDrillDownFilter,
  isEntityTypeBucketSelected,
  isSelectionWithinBrowsePath,
  parseBrowsePathFields,
  reconcilePresentRoots,
  refreshRootCounts,
  updateTreeData,
  updateTreeDataWithCounts,
} from '../../../utils/ExplorePureUtils';
import { Transi18next } from '../../../utils/i18next/LocalUtil';
import searchClassBase from '../../../utils/SearchClassBase';
import { getServiceLogoThemeClass } from '../../../utils/ServiceIconUtils';
import serviceUtilClassBase from '../../../utils/ServiceUtilClassBase';
import { generateUUID } from '../../../utils/StringUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import { useRequiredParams } from '../../../utils/useRequiredParams';
import NoDataPlaceholder from '../../common/EmptyPlaceholder/NoDataPlaceholder';
import Loader from '../../common/Loader/Loader';
import { UrlParams } from '../ExplorePage.interface';
import {
  ExploreTreeNode,
  ExploreTreeProps,
  TreeNodeData,
} from './ExploreTree.interface';

const SERVICE_ICON_CLASS = 'service-icon w-4 h-4 tw:text-fg-secondary';

const SERVICE_STYLE_SOURCE_FIELDS = ['service.style'];
const SERVICE_STYLE_TOP_HITS_SIZE = 1;

// Out of the tab order: a button trigger inside a tree row would swallow the
// row press, so clicking the label would no longer select the node.
const ExploreTreeTitle = ({
  node,
  isSelected,
}: {
  node: ExploreTreeNode;
  isSelected: boolean;
}) => {
  const tooltipText = node.tooltip ?? node.title;

  return (
    <Tooltip
      excludeTriggerFromTabOrder
      title={
        <>
          {tooltipText}
          {node.type && (
            <span className="text-grey-400">{` (${node.type})`}</span>
          )}
        </>
      }
      triggerClassName="tw:flex tw:min-w-0 tw:flex-1">
      <span className="tw:flex tw:min-w-0 tw:flex-1 tw:items-center tw:justify-between tw:gap-2">
        <span
          className="tw:min-w-0 tw:truncate"
          data-testid={`explore-tree-title-${node.data?.dataId ?? node.title}`}>
          {node.title}
        </span>
        {!isUndefined(node.count) && (
          <Badge
            className="explore-node-count tw:shrink-0"
            color={isSelected ? 'brand' : 'gray'}
            size="sm"
            type="pill-color">
            {node.count}
          </Badge>
        )}
      </span>
    </Tooltip>
  );
};

// antd treated a loaded node with no children as a leaf; mirror that so the
// chevron only shows while children are unknown or present.
const hasExpandableChildren = (node: ExploreTreeNode) =>
  !node.isLeaf && (isUndefined(node.children) || node.children.length > 0);

// Re-clicking the selected node toggles it off (empty set). antd still reported
// that click, so treat it as a re-select of the current node: e.g. it re-applies
// an entity-type leaf's filter after its chip was removed.
const resolveSelectedNode = (
  treeData: ExploreTreeNode[],
  keys: Selection,
  currentKey?: string
) =>
  keys === 'all'
    ? undefined
    : findTreeNodeByKey(treeData, String(Array.from(keys)[0] ?? currentKey));

const getNodeTextValue = (node: ExploreTreeNode) =>
  isString(node.title) ? node.title : node.tooltip ?? node.key;

// Category visibility tracks the whole estate, not the filtered view, so it is
// derived from an unfiltered aggregation cached per text query. Kept out of
// fetchEntityCounts to keep its complexity down.
const resolvePresenceBuckets = async ({
  filterMust,
  countBuckets,
  presenceCacheKey,
  presenceBucketsRef,
  searchQueryParam,
}: {
  filterMust: unknown[];
  countBuckets: Bucket[];
  presenceCacheKey: string;
  presenceBucketsRef: MutableRefObject<{
    key: string;
    buckets: Bucket[];
  } | null>;
  searchQueryParam: string;
}): Promise<Bucket[]> => {
  if (isEmpty(filterMust)) {
    return countBuckets;
  }
  if (presenceBucketsRef.current?.key === presenceCacheKey) {
    return presenceBucketsRef.current.buckets;
  }

  const res = await searchQuery({
    query: searchQueryParam ?? '',
    pageNumber: 0,
    pageSize: 0,
    queryFilter: {},
    searchIndex: SearchIndex.DATA_ASSET,
    includeDeleted: false,
    trackTotalHits: true,
    fetchSource: false,
  });

  return res.aggregations['entityType'].buckets;
};

const getServiceStyleIcon = (bucket: Bucket) => {
  const iconURL = get(
    bucket,
    [
      'top_hits#top',
      'hits',
      'hits',
      0,
      '_source',
      'service',
      'style',
      'iconURL',
    ],
    ''
  );

  return isString(iconURL) && !isEmpty(iconURL) ? iconURL : undefined;
};

// Resolves the icon/type pair for a single aggregation bucket while building
// the tree's children — kept out of the map callback to keep its complexity down.
const getBucketTypeAndLogo = (
  bucketToFind: EntityFields,
  bucket: Bucket,
  isEntityType: boolean,
  isServiceType: boolean,
  fallbackIcon: ExploreTreeNode['icon'],
  t: (key: string) => string
): { type: string | null; logo: ExploreTreeNode['icon'] } => {
  if (isEntityType) {
    return {
      type: null,
      logo: searchClassBase.getEntityIcon(bucket.key, SERVICE_ICON_CLASS) ?? (
        <></>
      ),
    };
  }
  if (isServiceType) {
    const serviceIcon = serviceUtilClassBase.getServiceLogo(bucket.key);

    return {
      type: null,
      logo: (
        <img
          alt={t('label.service')}
          className={getServiceLogoThemeClass(bucket.key)}
          src={serviceIcon}
          style={{ width: 18, height: 18 }}
        />
      ),
    };
  }
  if (bucketToFind === EntityFields.DATABASE_DISPLAY_NAME) {
    return {
      type: 'Database',
      logo: searchClassBase.getEntityIcon('database', SERVICE_ICON_CLASS) ?? (
        <></>
      ),
    };
  }
  if (bucketToFind === EntityFields.DATABASE_SCHEMA_DISPLAY_NAME) {
    return {
      type: 'Database Schema',
      logo: searchClassBase.getEntityIcon(
        'databaseSchema',
        SERVICE_ICON_CLASS
      ) ?? <></>,
    };
  }
  if (bucketToFind === EntityFields.SERVICE) {
    const serviceIcon = getServiceStyleIcon(bucket);

    return {
      type: null,
      logo: serviceIcon ? (
        <img
          alt={t('label.service')}
          src={serviceIcon}
          style={{ width: 18, height: 18 }}
        />
      ) : (
        fallbackIcon
      ),
    };
  }

  return { type: null, logo: undefined };
};

export const getExploreTreeAggregationResponse = async ({
  bucketToFind,
  countQueryFilter,
  searchQueryParam,
}: {
  bucketToFind: EntityFields;
  countQueryFilter: Record<string, unknown>;
  searchQueryParam: string;
}) =>
  bucketToFind === EntityFields.SERVICE
    ? (
        await postAggregateFieldOptions({
          query: JSON.stringify(countQueryFilter),
          queryText: searchQueryParam,
          fieldName: bucketToFind,
          fieldValue: '',
          index: SearchIndex.DATA_ASSET,
          deleted: false,
          size: Number(SIZE.X_LARGE),
          sourceFields: SERVICE_STYLE_SOURCE_FIELDS,
          topHits: {
            size: SERVICE_STYLE_TOP_HITS_SIZE,
          },
        })
      ).data
    : searchQuery({
        query: searchQueryParam ?? '',
        pageNumber: 0,
        pageSize: 0,
        queryFilter: countQueryFilter,
        searchIndex: SearchIndex.DATA_ASSET,
        includeDeleted: false,
        trackTotalHits: true,
        fetchSource: false,
      });

const ExploreTree = ({
  additionalQueryFilter,
  onFieldValueSelect,
  onTreeSelect,
  selectedEntityTypes = [],
}: ExploreTreeProps) => {
  const hasFetchedRef = useRef(false); // Use a ref to track if we've already fetched, in dev mode as it will fetch twice
  const hadBrowsePathRef = useRef(false);
  // Caches the unfiltered estate aggregation (category visibility) keyed by the
  // text query, so toggling a filter costs one aggregation instead of two.
  const presenceBucketsRef = useRef<{ key: string; buckets: Bucket[] } | null>(
    null
  );
  // Monotonic id for the latest count fetch. Rapid filter toggles fire
  // overlapping fetches; only the newest may commit so a slow earlier response
  // can't overwrite the tree with stale counts.
  const countFetchSeqRef = useRef(0);
  // Tracks whether the first load has completed. The full-screen spinner shows
  // on that first load and on later rebuilds (external filter changes, which
  // drop the loaded children), but not on a browse selection — that refreshes in
  // place so browsing never blanks the tree out (the "page reload" the user saw).
  const hasLoadedOnceRef = useRef(false);
  // A tree selection keeps the expanded subtree so browsing does not collapse
  // it; an external filter change (Data Assets dropdown, chip removal) rebuilds
  // from the static roots so deeper counts and entity-type leaves re-fetch
  // fresh under the new filter. Set by onNodeSelect, consumed by the next
  // count refresh.
  const treeSelectRef = useRef(false);
  const { t } = useTranslation();
  const { activeDomain } = useDomainStore();
  const { tab } = useRequiredParams<UrlParams>();
  const initTreeData = searchClassBase.getExploreTree();
  const [treeData, setTreeData] = useState(initTreeData);
  const [selectedKeys, setSelectedKeys] = useState<string[]>([]);
  const [loadingKeys, setLoadingKeys] = useState<Set<string>>(new Set());
  // Nodes whose children were already requested, so the expand effect never
  // re-fires a lazy load (antd kept the same bookkeeping as loadedKeys). Cleared
  // when the tree rebuilds, since rebuilt roots carry no children.
  const requestedKeysRef = useRef<Set<string>>(new Set());
  // Path ancestors already auto-expanded, so a node the user collapses is not
  // re-opened by a later load. Cleared with requestedKeysRef on rebuild.
  const autoExpandedKeysRef = useRef<Set<string>>(new Set());
  // The browsePath the root counts were last refreshed for. Until a count fetch
  // for the current path commits, root counts are stale and must not decide
  // which categories auto-expand.
  const rootCountsBrowsePathRef = useRef<unknown>(undefined);
  // Latest selection for the browse-path sync effect to read without taking a
  // dependency on it — that would re-run the effect on every click and fight
  // the highlight the click handler just set. Mirrored during render (not in an
  // effect) so it is fresh for any effect regardless of effect declaration
  // order, and only ever read from effects — never during render.
  const selectedKeysRef = useRef<string[]>([]);
  selectedKeysRef.current = selectedKeys;
  const [isLoading, setIsLoading] = useState(true);

  const defaultExpandedKeys = useMemo(() => {
    return searchClassBase.getExploreTreeKey(tab as ExplorePageTabs);
  }, [tab]);

  const [expandedKeys, setExpandedKeys] =
    useState<string[]>(defaultExpandedKeys);

  const [parsedSearch, searchQueryParam, defaultServiceType] = useMemo(() => {
    const parsedSearch = Qs.parse(
      location.search.startsWith('?')
        ? location.search.substring(1)
        : location.search
    );

    const defaultServiceType = parsedSearch.defaultServiceType;

    const searchQueryParam = isString(parsedSearch.search)
      ? parsedSearch.search
      : '';

    return [parsedSearch, searchQueryParam, defaultServiceType];
  }, [location.search]);

  // A skipped or failed load must not stay marked as requested, or the node
  // could never load again. Collapse it too, so the retry happens on the next
  // expand rather than in a tight effect loop on a failing request.
  const forgetLoadRequest = useCallback((key: string) => {
    requestedKeysRef.current.delete(key);
    setExpandedKeys((prev) =>
      prev.filter((expandedKey) => expandedKey !== key)
    );
  }, []);

  const onLoadData = useCallback(
    async (treeNode: ExploreTreeNode) => {
      if (treeNode.children || treeNode.disabled) {
        return;
      }
      setLoadingKeys((prev) => new Set(prev).add(treeNode.key));
      try {
        const {
          isRoot = false,
          currentBucketKey,
          currentBucketValue,
          filterField = [],
          rootIndex,
        } = treeNode.data as TreeNodeData;

        const { bucket: bucketToFind, queryFilter } =
          searchQueryParam !== ''
            ? {
                bucket: EntityFields.ENTITY_TYPE,
                queryFilter: {
                  query: { bool: {} },
                },
              }
            : getSubLevelHierarchyKey(
                rootIndex === SearchIndex.DATABASE,
                treeNode.data?.filterField,
                currentBucketKey as EntityFields,
                currentBucketValue
              );

        // Count every matching object in each node's subtree over the dataAsset
        // index (so a parent's count is never less than its child's) and reflect
        // the active filters, instead of the per-entity index that counted only
        // the immediate child entities (e.g. databases under a service).
        const countQueryFilter = buildTreeCountQueryFilter({
          baseQueryFilter: queryFilter,
          isRoot,
          childEntities: treeNode.data?.childEntities ?? [],
          activeQuickFilter: parsedSearch.quickFilter,
          activeBrowsePath: isEmpty(filterField)
            ? parsedSearch.browsePath
            : undefined,
          activeQueryFilter: additionalQueryFilter,
        });

        const res = await getExploreTreeAggregationResponse({
          bucketToFind,
          countQueryFilter,
          searchQueryParam,
        });

        const aggregations = getAggregations(res.aggregations);
        const isServiceType = bucketToFind === EntityFields.SERVICE_TYPE;
        const isEntityType = bucketToFind === EntityFields.ENTITY_TYPE;
        const buckets = (aggregations[bucketToFind]?.buckets ?? []).filter(
          (item) => {
            const isAllowedAggregation = !searchClassBase
              .notIncludeAggregationExploreTree()
              .includes(item.key as EntityType);
            // When specific asset types are picked, the entity-type leaf only
            // lists those types — a Table-only filter must not surface Columns.
            const matchesSelectedType =
              !isEntityType ||
              isEntityTypeBucketSelected(item.key, selectedEntityTypes);

            return isAllowedAggregation && matchesSelectedType;
          }
        );

        const sortedBuckets = buckets.sort((a, b) =>
          a.key.localeCompare(b.key, undefined, { sensitivity: 'base' })
        );

        const children = sortedBuckets.map((bucket) => {
          const id = generateUUID();
          const { type, logo } = getBucketTypeAndLogo(
            bucketToFind,
            bucket,
            isEntityType,
            isServiceType,
            treeNode.icon,
            t
          );

          if (bucket.key.toLowerCase() === defaultServiceType) {
            setSelectedKeys([id]);
          }

          const formattedEntityType =
            entityUtilClassBase.getFormattedServiceType(bucket.key);

          return {
            title: isEntityType ? (
              <>{getPluralizeEntityName(bucket.key)}</>
            ) : (
              <>{bucket.key}</>
            ),
            tooltip: formattedEntityType,
            count: bucket.doc_count,
            key: id,
            type,
            icon: logo,
            isLeaf: bucketToFind === EntityFields.ENTITY_TYPE,
            data: {
              currentBucketKey: bucketToFind,
              parentSearchIndex: isRoot ? treeNode.key : SearchIndex.DATA_ASSET,
              currentBucketValue: bucket.key,
              filterField: [
                ...filterField,
                getQuickFilterObject(bucketToFind, bucket.key),
              ],
              isRoot: false,
              rootIndex: isRoot ? treeNode.key : treeNode.data?.rootIndex,
              dataId: bucket.key,
            },
          };
        });

        setTreeData((origin) =>
          updateTreeData(origin, treeNode.key, children as ExploreTreeNode[])
        );
      } catch (error) {
        forgetLoadRequest(treeNode.key);
        showErrorToast(error as AxiosError);
      } finally {
        setLoadingKeys((prev) => {
          const next = new Set(prev);
          next.delete(treeNode.key);

          return next;
        });
      }
    },
    [
      forgetLoadRequest,
      updateTreeData,
      searchQueryParam,
      defaultServiceType,
      setTreeData,
      selectedEntityTypes,
      parsedSearch,
      additionalQueryFilter,
    ]
  );

  const onNodeSelect = useCallback(
    (keys: Selection) => {
      const node = resolveSelectedNode(
        treeData,
        keys,
        selectedKeysRef.current[0]
      );
      if (!node) {
        return;
      }
      // Arm the "keep the expanded subtree" flag only when the click moves the
      // highlight to a different node — a new selection always drives a
      // navigation and thus the count refresh that consumes the flag. Re-clicking
      // the already-selected node navigates nowhere, so arming it here would
      // leave a stale flag that a later external filter change would wrongly read.
      if (selectedKeysRef.current[0] !== node.key) {
        treeSelectRef.current = true;
      }
      const filterField = node.data?.filterField;
      if (filterField) {
        if (node.isLeaf) {
          // Entity-type leaves refine the Type filter; the levels above them
          // are the browse location. Both travel together so the page can
          // update browsePath and quickFilter in a single navigation.
          onTreeSelect({
            browseFields: filterField.slice(0, -1),
            typeField: filterField[filterField.length - 1],
          });
        } else {
          onTreeSelect({ browseFields: filterField });
        }
      } else if (node.isLeaf) {
        onFieldValueSelect([
          getQuickFilterObject(
            EntityFields.ENTITY_TYPE,
            node.data?.entityType ?? ''
          ),
        ]);
      } else if (node.data?.childEntities) {
        const categoryField = {
          ...getQuickFilterObjectForEntities(
            EntityFields.ENTITY_TYPE,
            node.data?.childEntities as EntityType[]
          ),
          // The chip for a category root reads "In <category>" — keep the
          // human title, the key alone only says "entityType".
          label: isString(node.title)
            ? node.title
            : EntityFields.ENTITY_TYPE.toString(),
        };
        onTreeSelect({ browseFields: [categoryField] });
      }

      setSelectedKeys([node.key]);
    },
    [onFieldValueSelect, onTreeSelect, treeData]
  );

  const fetchEntityCounts = useCallback(async () => {
    const fetchSeq = ++countFetchSeqRef.current;
    const isLatestFetch = () => fetchSeq === countFetchSeqRef.current;
    // A browse click keeps the expanded subtree; anything else (dropdown filter,
    // chip removal, initial load) rebuilds so deeper counts/leaves re-fetch.
    const preserveExpandedTree = treeSelectRef.current;
    treeSelectRef.current = false;
    try {
      // A rebuild drops the loaded children, so unmount the tree behind the
      // spinner and let it remount fresh — refreshing in place would flicker the
      // nodes as they drop and re-load. A browse selection keeps the subtree, so
      // it refreshes silently (no spinner, no "page reload" feel).
      if (!hasLoadedOnceRef.current || !preserveExpandedTree) {
        setIsLoading(true);
      }
      const filterMust = [
        ...getQuickFilterMust(parsedSearch.quickFilter),
        ...getQueryFilterMust(additionalQueryFilter),
        ...getExploreQueryFilterMust(
          parseBrowsePathFields(parsedSearch.browsePath)
        ),
      ];
      const countRes = await searchQuery({
        query: searchQueryParam ?? '',
        pageNumber: 0,
        pageSize: 0,
        queryFilter: { query: { bool: { must: filterMust } } },
        searchIndex: SearchIndex.DATA_ASSET,
        includeDeleted: false,
        trackTotalHits: true,
        fetchSource: false,
      });
      const countBuckets = countRes.aggregations['entityType'].buckets;

      // Category visibility tracks the whole estate, not the filtered view: a
      // category that simply has no matches under the active filter must stay
      // in the tree (grayed for an incompatible asset type, or showing 0 for an
      // unrelated Tier/Owner filter) rather than disappear — so derive it from
      // an unfiltered aggregation while the displayed counts above honor the
      // filter. The unfiltered estate only changes with the text query, so it is
      // cached per query: a no-filter response is reused directly, and a filter
      // change reuses the cache instead of paying for a second aggregation.
      const presenceCacheKey = searchQueryParam ?? '';
      const presenceBuckets = await resolvePresenceBuckets({
        filterMust,
        countBuckets,
        presenceCacheKey,
        presenceBucketsRef,
        searchQueryParam: searchQueryParam ?? '',
      });
      // A newer filter change superseded this fetch while it was in flight —
      // drop its result so the tree reflects the latest filter, not this one.
      if (!isLatestFetch()) {
        return;
      }

      rootCountsBrowsePathRef.current = parsedSearch.browsePath;
      presenceBucketsRef.current = {
        key: presenceCacheKey,
        buckets: presenceBuckets,
      };
      // Cleared only now, alongside the rebuild: clearing when the fetch starts
      // lets the lazy-load effect of that same commit (isLoading not yet true)
      // re-mark the still-loaded roots as requested, so the rebuilt, childless
      // roots would never re-fetch on their existing expansion.
      if (!preserveExpandedTree) {
        requestedKeysRef.current.clear();
        autoExpandedKeysRef.current.clear();
      }

      // Rebuild the root set from the present static roots so a category an
      // earlier text query dropped can reappear and its counts re-scope to the
      // current filter. On a browse click the live roots are reused so the
      // expanded subtree and selection survive; on an external filter change no
      // live roots are carried over, so the deeper counts and entity-type leaves
      // re-fetch fresh under the new filter on the next expand.
      setTreeData((origin) => {
        const presentRoots = updateTreeDataWithCounts(
          searchClassBase.getExploreTree(),
          presenceBuckets
        ).filter((node) => (node.totalCount ?? 0) > 0);
        const liveRoots = preserveExpandedTree ? origin : [];

        return refreshRootCounts(
          reconcilePresentRoots(presentRoots, liveRoots),
          countBuckets
        );
      });
    } catch {
      // Count fetch is best-effort: on failure the tree degrades to its current
      // structure (browse still works, each node refetches on expand) and the
      // page-level fetch surfaces the user-facing error.
    } finally {
      // Only the latest fetch owns the loading flag; a superseded fetch
      // resolving later must not clear the spinner for the in-flight one.
      if (isLatestFetch()) {
        setIsLoading(false);
        hasLoadedOnceRef.current = true;
      }
    }
  }, [
    searchQueryParam,
    setTreeData,
    parsedSearch.quickFilter,
    parsedSearch.browsePath,
    additionalQueryFilter,
  ]);

  useEffect(() => {
    if (!hasFetchedRef.current) {
      hasFetchedRef.current = true;
      fetchEntityCounts();
    }
  }, []);

  const filterSignature = useMemo(
    () =>
      JSON.stringify({
        browsePath: isString(parsedSearch.browsePath)
          ? parsedSearch.browsePath
          : '',
        quickFilter: isString(parsedSearch.quickFilter)
          ? parsedSearch.quickFilter
          : '',
        queryFilter: additionalQueryFilter ?? {},
      }),
    [parsedSearch.browsePath, parsedSearch.quickFilter, additionalQueryFilter]
  );
  const previousFilterRef = useRef(filterSignature);

  useEffect(() => {
    // When the active filters change, rebuild the tree so the deeper levels
    // cached by antd re-fetch and their counts reflect the current query.
    if (previousFilterRef.current !== filterSignature) {
      previousFilterRef.current = filterSignature;
      fetchEntityCounts();
    } else {
      // This render did not trigger a refresh (only the text query changed),
      // so drop any armed browse flag rather than let it apply to a later one.
      treeSelectRef.current = false;
    }
  }, [filterSignature, fetchEntityCounts]);

  useEffect(() => {
    // Hierarchical selections live in browsePath, static leaves in quickFilter
    // — only clear the highlight when neither is active.
    if (isEmpty(parsedSearch.quickFilter) && isEmpty(parsedSearch.browsePath)) {
      setSelectedKeys([]);
    }
  }, [parsedSearch]);

  useEffect(() => {
    // Keep the highlight in sync with the browse-path chips: removing the
    // Service chip moves the selection back up to the matching ancestor
    // (e.g. the category root), and removing the last browse chip clears it.
    // A selection that already sits on the active path — including an
    // entity-type leaf (Tables/Columns) whose parent levels are that path — is
    // left untouched so a count refresh can't snap the leaf back to its schema.
    const browseFields = parseBrowsePathFields(parsedSearch.browsePath);
    if (!isEmpty(browseFields)) {
      if (
        !isSelectionWithinBrowsePath(
          treeData,
          selectedKeysRef.current,
          browseFields
        )
      ) {
        const matchedKey = findTreeNodeKeyByBrowsePath(treeData, browseFields);
        setSelectedKeys(matchedKey ? [matchedKey] : []);
      }
      hadBrowsePathRef.current = true;
    } else if (hadBrowsePathRef.current) {
      hadBrowsePathRef.current = false;
      setSelectedKeys([]);
    }
  }, [parsedSearch.browsePath, treeData]);

  useEffect(() => {
    // Rebuilt or deep-linked trees carry fresh keys below the roots, so expand
    // the loaded ancestors of the browse path; each expand lazy-loads the next
    // level, which lands here again until the browsed node is revealed.
    const keysToExpand = getBrowsePathAncestorKeys(
      treeData,
      parseBrowsePathFields(parsedSearch.browsePath),
      {
        rootCountsMatchPath:
          rootCountsBrowsePathRef.current === parsedSearch.browsePath,
      }
    ).filter((key) => !autoExpandedKeysRef.current.has(key));
    if (isEmpty(keysToExpand)) {
      return;
    }
    keysToExpand.forEach((key) => autoExpandedKeysRef.current.add(key));
    setExpandedKeys((prev) => [...new Set([...prev, ...keysToExpand])]);
  }, [parsedSearch.browsePath, treeData]);

  // Top-level categories that cannot hold the selected asset type are grayed
  // out so the user can't browse into services that won't contain it.
  const disabledRootKeys = useMemo(
    () =>
      getDisabledExploreTreeKeys(treeData, selectedEntityTypes, {
        disableEmptyRoots: hasServiceDrillDownFilter(
          parsedSearch.quickFilter,
          parsedSearch.browsePath,
          additionalQueryFilter
        ),
      }),
    [
      treeData,
      selectedEntityTypes,
      parsedSearch.quickFilter,
      parsedSearch.browsePath,
      additionalQueryFilter,
    ]
  );

  const displayTreeData = useMemo(
    () =>
      treeData.map((node) =>
        disabledRootKeys.has(node.key) ? { ...node, disabled: true } : node
      ),
    [treeData, disabledRootKeys]
  );

  // Disabled categories also collapse — an expanded Databases subtree makes
  // no sense once the selected asset type rules the whole category out.
  const visibleExpandedKeys = useMemo(
    () => expandedKeys.filter((key) => !disabledRootKeys.has(key)),
    [expandedKeys, disabledRootKeys]
  );

  // Lazy-load every expanded node whose children are still unknown — covers a
  // user expand, the default-expanded category and re-expansion after a rebuild.
  useEffect(() => {
    if (isLoading) {
      return;
    }
    visibleExpandedKeys.forEach((key) => {
      const node = findTreeNodeByKey(displayTreeData, key);
      if (
        node &&
        hasExpandableChildren(node) &&
        !requestedKeysRef.current.has(key)
      ) {
        requestedKeysRef.current.add(key);
        onLoadData(node);
      }
    });
  }, [isLoading, visibleExpandedKeys, displayTreeData, onLoadData]);

  const renderTreeItems = (nodes: ExploreTreeNode[]): ReactNode =>
    nodes.map((node) => (
      <Tree.Item
        hasChildItems={hasExpandableChildren(node)}
        id={node.key}
        key={node.key}
        textValue={getNodeTextValue(node)}>
        <Tree.ItemContent hasChildItems={hasExpandableChildren(node)}>
          {({ isSelected }) => (
            <>
              {node.icon && (
                <span className="tw:flex tw:shrink-0 tw:items-center tw:[&_svg]:size-4">
                  {node.icon as ReactNode}
                </span>
              )}
              <ExploreTreeTitle isSelected={isSelected} node={node} />
            </>
          )}
        </Tree.ItemContent>
        {node.children && renderTreeItems(node.children)}
        {loadingKeys.has(node.key) && <Tree.LoadMoreItem isLoading />}
      </Tree.Item>
    ));

  if (isLoading) {
    return <Loader />;
  }

  // Scoped to a domain, the results pane already explains why nothing shows.
  if (treeData.length === 0 && activeDomain !== DEFAULT_DOMAIN_VALUE) {
    return null;
  }

  if (treeData.length === 0) {
    return (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <NoDataPlaceholder
          data-testid="no-data-placeholder"
          description={t('message.add-service-and-data-assets')}
          footer={
            <>
              <Typography as="p" color="secondary" size="text-xs">
                <Transi18next
                  i18nKey="message.need-help-message"
                  renderElement={
                    <a
                      aria-label="Learn more about data discovery"
                      href={DATA_DISCOVERY_DOCS}
                      rel="noreferrer"
                      target="_blank">
                      {t('label.learn-more')}
                    </a>
                  }
                  values={{
                    doc: t('message.see-how-to-get-started'),
                  }}
                />
              </Typography>
            </>
          }
          icon={<DatabaseIcon />}
          title={t('message.no-data-yet')}
        />
      </div>
    );
  }

  return (
    <Tree
      aria-label={t('label.browse-estate')}
      data-testid="explore-tree"
      disabledKeys={disabledRootKeys}
      expandedKeys={new Set(visibleExpandedKeys)}
      selectedKeys={new Set(selectedKeys)}
      selectionMode="single"
      onExpandedChange={(keys) => setExpandedKeys(Array.from(keys, String))}
      onSelectionChange={onNodeSelect}>
      {renderTreeItems(displayTreeData)}
    </Tree>
  );
};

export default ExploreTree;
