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
import { AxiosError } from 'axios';
import { isUndefined } from 'lodash';
import { EntityDetailUnion } from 'Models';
import {
  UIEventHandler,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import {
  ES_UPDATE_DELAY,
  PAGE_SIZE_MEDIUM,
  SOCKET_EVENTS,
} from '../../../constants/constants';
import { useWebSocketConnector } from '../../../context/WebSocketProvider/WebSocketProvider';
import { EntityFields } from '../../../enums/AdvancedSearch.enum';
import { AssetsOfEntity } from '../../../enums/Assets.enum';
import { EntityType, TabSpecificField } from '../../../enums/entity.enum';
import { SearchIndex } from '../../../enums/search.enum';
import { Tag } from '../../../generated/entity/classification/tag';
import { GlossaryTerm } from '../../../generated/entity/data/glossaryTerm';
import { Metric } from '../../../generated/entity/data/metric';
import { DataProduct } from '../../../generated/entity/domains/dataProduct';
import {
  Domain,
  EntityReference,
} from '../../../generated/entity/domains/domain';
import {
  BulkOperationResult,
  Response as BulkResponse,
  Status,
} from '../../../generated/type/bulkOperationResult';
import { CSVExportResponse } from '../../../interface/entity/csv.interface';
import { Aggregations } from '../../../interface/search.interface';
import { QueryFilterInterface } from '../../../pages/ExplorePage/ExplorePage.interface';
import { queryClient } from '../../../queryClient';
import {
  addAssetsToDataProduct,
  addInputPortsToDataProduct,
  addOutputPortsToDataProduct,
  getDataProductByName,
} from '../../../rest/dataProductAPI';
import { addAssetsToDomain, getDomainByName } from '../../../rest/domainAPI';
import {
  addAssetsToGlossaryTerm,
  getGlossaryTermByFQN,
} from '../../../rest/glossaryAPI';
import { getMetricByFqn } from '../../../rest/metricsAPI';
import { addMetricTabAssets } from '../../../rest/metricTabsAPI';
import { domainAssetsCountQueryKey } from '../../../rest/queries/domainQuery';
import { searchQuery, searchQueryPost } from '../../../rest/searchAPI';
import { addAssetsToTags, getTagByFqn } from '../../../rest/tagAPI';
import { getAssetsPageQuickFilters } from '../../../utils/AdvancedSearchPureUtils';
import { getDomainDryRunImpacts } from '../../../utils/Domain/DomainDryRunUtils';
import { getEntityReferenceFromEntity } from '../../../utils/EntityReferenceUtils';
import { getCombinedQueryFilterObject } from '../../../utils/ExplorePage/ExplorePageUtils';
import {
  getAggregations,
  getQuickFilterQuery,
} from '../../../utils/ExplorePureUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import {
  CSVExportJob,
  CSVExportWebsocketResponse,
} from '../../Entity/EntityExportModalProvider/EntityExportModalProvider.interface';
import { ExploreQuickFilterField } from '../../Explore/ExplorePage.interface';
import { SearchedDataProps } from '../../SearchedData/SearchedData.interface';

export interface UseAssetSelectionStateProps {
  entityFqn: string;
  open?: boolean;
  type?: AssetsOfEntity;
  variant?: 'modal' | 'drawer';
  onSave?: () => void;
  onCancel?: () => void;
  queryFilter?: QueryFilterInterface;
  /**
   * Route the asset picker's search through `POST /v1/search/query`
   * (searchAPI.searchQueryPost) instead of GET. Set for callers whose `queryFilter`
   * can grow large enough to overflow the server's request-line size limit — e.g. the
   * metric Add-Assets modal, whose `must_not` filter embeds every already-linked asset id.
   */
  useQueryPost?: boolean;
}

const SCROLL_BOTTOM_THRESHOLD_PX = 50;

type BulkAssetsActivity = Pick<
  CSVExportWebsocketResponse,
  'jobId' | 'status'
> & {
  result?: BulkOperationResult;
};

// A port names a data asset. Columns share the data asset search index but cannot be ports.
const PORT_ASSETS_FILTER: QueryFilterInterface = {
  query: {
    bool: { must_not: [{ term: { entityType: EntityType.TABLE_COLUMN } }] },
  },
};

const assetsFilterFor = (type: AssetsOfEntity) =>
  type === AssetsOfEntity.DATA_PRODUCT_INPUT_PORT ||
  type === AssetsOfEntity.DATA_PRODUCT_OUTPUT_PORT
    ? PORT_ASSETS_FILTER
    : undefined;

// `name.keyword` is lowercased in most indices but not all; `case_insensitive`
// makes the match behave the same for every asset type.
const exactNameFilterFor = (name: string): QueryFilterInterface => ({
  query: {
    bool: {
      must: [
        {
          term: {
            [EntityFields.NAME_KEYWORD]: {
              value: name,
              case_insensitive: true,
            },
          },
        },
      ],
    },
  },
});

export const useAssetSelectionState = ({
  entityFqn,
  onCancel,
  onSave,
  open,
  type = AssetsOfEntity.GLOSSARY,
  variant = 'modal',
  queryFilter,
  useQueryPost = false,
}: UseAssetSelectionStateProps) => {
  const { t } = useTranslation();
  const [search, setSearch] = useState('');
  const [isExactName, setIsExactName] = useState(false);
  const [items, setItems] = useState<SearchedDataProps['data']>([]);
  const [failedStatus, setFailedStatus] = useState<BulkOperationResult>();
  const [dryRunWarnings, setDryRunWarnings] = useState<BulkResponse[]>();
  const [pendingDomainEntities, setPendingDomainEntities] =
    useState<EntityReference[]>();
  const [exportJob, setExportJob] = useState<Partial<CSVExportJob>>();
  const [selectedItems, setSelectedItems] =
    useState<Map<string, EntityDetailUnion>>();
  const [isLoading, setIsLoading] = useState(false);
  const [activeFilter] = useState<SearchIndex>(
    [
      AssetsOfEntity.GLOSSARY,
      AssetsOfEntity.DATA_PRODUCT_INPUT_PORT,
      AssetsOfEntity.DATA_PRODUCT_OUTPUT_PORT,
      AssetsOfEntity.METRIC,
    ].includes(type)
      ? SearchIndex.DATA_ASSET
      : SearchIndex.ALL
  );
  const [activeEntity, setActiveEntity] = useState<
    Domain | DataProduct | Tag | Metric
  >();
  const [pageNumber, setPageNumber] = useState(1);
  const [totalCount, setTotalCount] = useState(0);

  const [isSaveLoading, setIsSaveLoading] = useState<boolean>(false);
  // True only while a successful save waits for search to index it.
  const [isRefreshPending, setIsRefreshPending] = useState(false);
  const [assetJobResponse, setAssetJobResponse] = useState<CSVExportResponse>();
  // Mirrors the in-flight job id for the socket listener, which would otherwise
  // close over a stale `assetJobResponse`.
  const activeJobIdRef = useRef<string>();
  // True from the moment a save is fired until its response has been processed.
  const pendingSaveRef = useRef(false);
  // Terminal events that arrived in that window, when the job id was not known
  // yet. Written only while a save is pending and cleared when it settles, so it
  // holds at most the events of one request round-trip.
  const earlyActivitiesRef = useRef(new Map<string, BulkAssetsActivity>());
  const [aggregations, setAggregations] = useState<Aggregations>();
  const [quickFilterQuery, setQuickFilterQuery] =
    useState<QueryFilterInterface>();
  const [filters, setFilters] = useState<ExploreQuickFilterField[]>([]);
  const latestFetchIdRef = useRef(0);
  // The wait for search to index a save; cleared on unmount so a closed page
  // does not refetch its assets.
  const saveDelayRef = useRef<ReturnType<typeof setTimeout>>();
  // A save can answer after the picker closed; its page callbacks must not run.
  const isUnmountedRef = useRef(false);

  const { socket } = useWebSocketConnector();

  const exactName = isExactName ? search.trim() : '';
  // The relevance query can miss names with query syntax in them, so the filter
  // alone decides which names match.
  const searchText = exactName ? '' : search;

  // The quick filters count options against this too, so they offer only types the list can show.
  const assetsFilter = useMemo(
    () => getCombinedQueryFilterObject(queryFilter, assetsFilterFor(type)),
    [queryFilter, type]
  );

  const combinedQueryFilter = useMemo(
    () =>
      getCombinedQueryFilterObject(
        assetsFilter,
        quickFilterQuery,
        exactName ? exactNameFilterFor(exactName) : undefined
      ),
    [assetsFilter, quickFilterQuery, exactName]
  );

  const fetchEntities = useCallback(
    async ({
      searchText = '',
      page = 1,
      index = activeFilter,
      updatedQueryFilter,
    }: {
      searchText?: string;
      page?: number;
      index?: SearchIndex;
      updatedQueryFilter?: Record<string, unknown>;
    }) => {
      const fetchId = ++latestFetchIdRef.current;
      const isLatestFetch = () => fetchId === latestFetchIdRef.current;

      try {
        setIsLoading(true);
        const searchFn = useQueryPost ? searchQueryPost : searchQuery;
        const res = await searchFn({
          pageNumber: page,
          pageSize: PAGE_SIZE_MEDIUM,
          searchIndex: index,
          query: searchText,
          queryFilter: updatedQueryFilter,
          includeDeleted: false,
        });
        // A slow loose search must not replace the exact results that followed it.
        if (!isLatestFetch()) {
          return;
        }
        const hits = res.hits.hits as SearchedDataProps['data'];
        setTotalCount(res.hits.total.value ?? 0);
        setItems(page === 1 ? hits : (prevItems) => [...prevItems, ...hits]);
        setPageNumber(page);
        setAggregations(getAggregations(res?.aggregations));
      } catch (err) {
        if (isLatestFetch()) {
          // The listed assets answer an earlier search, so they must not stay
          // selectable as if they matched this one.
          if (page === 1) {
            setItems([]);
            setTotalCount(0);
          }
          showErrorToast(err as AxiosError);
        }
      } finally {
        if (isLatestFetch()) {
          setIsLoading(false);
        }
      }
    },
    [activeFilter, useQueryPost]
  );

  const fetchCurrentEntity = useCallback(async () => {
    let data: GlossaryTerm | Tag | Domain | DataProduct | Metric | undefined;

    switch (type) {
      case AssetsOfEntity.DOMAIN:
        data = await getDomainByName(entityFqn);

        break;

      case AssetsOfEntity.DATA_PRODUCT:
      case AssetsOfEntity.DATA_PRODUCT_INPUT_PORT:
      case AssetsOfEntity.DATA_PRODUCT_OUTPUT_PORT:
        data = await getDataProductByName(entityFqn, {
          fields: [TabSpecificField.DOMAINS, TabSpecificField.ASSETS],
        });

        break;

      case AssetsOfEntity.GLOSSARY:
        data = await getGlossaryTermByFQN(entityFqn, {
          fields: TabSpecificField.TAGS,
        });

        break;

      case AssetsOfEntity.TAG:
        data = await getTagByFqn(entityFqn);

        break;

      case AssetsOfEntity.METRIC:
        data = await getMetricByFqn(entityFqn);

        break;

      default:
        data = undefined;

        break;
    }

    setActiveEntity(data);
  }, [type, entityFqn]);

  useEffect(() => {
    isUnmountedRef.current = false;

    return () => {
      isUnmountedRef.current = true;
      clearTimeout(saveDelayRef.current);
    };
  }, []);

  useEffect(() => {
    const dropdownItems = getAssetsPageQuickFilters(type);

    setFilters(
      dropdownItems.map((item) => ({
        ...item,
        value: [],
      }))
    );
  }, [type]);

  useEffect(() => {
    if (open) {
      fetchEntities({
        index: activeFilter,
        searchText,
        updatedQueryFilter: combinedQueryFilter,
      });
    }
  }, [open, activeFilter, searchText, combinedQueryFilter]);

  useEffect(() => {
    if (open) {
      fetchCurrentEntity().catch((err) => showErrorToast(err as AxiosError));
    } else {
      // A drawer stays mounted while closed, so a selection left from the last
      // save or cancel would be sent again with the next one.
      setSelectedItems(undefined);
    }
  }, [open, fetchCurrentEntity]);

  const handleCardClick = (
    details: SearchedDataProps['data'][number]['_source']
  ) => {
    const id = details.id;
    if (!id) {
      return;
    }
    if (selectedItems?.has(id ?? '')) {
      setSelectedItems((prevItems) => {
        const selectedItemMap = new Map();

        prevItems?.forEach(
          (item) => item.id !== id && selectedItemMap.set(item.id, item)
        );

        return selectedItemMap;
      });
    } else {
      setSelectedItems((prevItems) => {
        const selectedItemMap = new Map();

        prevItems?.forEach((item) => selectedItemMap.set(item.id, item));

        selectedItemMap.set(
          id,
          items.find(({ _source }) => _source.id === id)?._source
        );

        return selectedItemMap;
      });
    }
  };

  const handleTerminalActivity = useCallback(
    (activity: BulkAssetsActivity) => {
      if (activity.status === 'COMPLETED') {
        activeJobIdRef.current = undefined;
        setAssetJobResponse(undefined);
        if (activity.result?.status === 'success') {
          onSave?.();
          onCancel?.();
        } else {
          setFailedStatus(activity.result);
        }
      } else if (activity.status === 'FAILED') {
        activeJobIdRef.current = undefined;
        setExportJob(activity);
        setAssetJobResponse(undefined);
      }
    },
    [onSave, onCancel]
  );

  const processSaveResponse = useCallback(
    async (res: unknown) => {
      if (isUnmountedRef.current) {
        return;
      }
      if (isUndefined((res as CSVExportResponse).jobId)) {
        if ((res as BulkOperationResult).status === Status.Success) {
          setIsRefreshPending(true);
          await new Promise((resolve) => {
            saveDelayRef.current = setTimeout(resolve, ES_UPDATE_DELAY);
          });
          setIsRefreshPending(false);
          onSave?.();
          onCancel?.();
        } else {
          setFailedStatus(res as BulkOperationResult);
        }
      } else {
        const { jobId } = res as CSVExportResponse;
        const earlyActivity = earlyActivitiesRef.current.get(jobId);

        // The server queues the job before it writes this response, so a small
        // job can already have reported back over the socket.
        if (earlyActivity) {
          handleTerminalActivity(earlyActivity);

          return;
        }

        activeJobIdRef.current = jobId;
        setAssetJobResponse(res as CSVExportResponse);
      }
    },
    [onSave, onCancel, handleTerminalActivity]
  );

  const handleSaveError = useCallback(
    (err: unknown) => {
      // A bulk request where every row failed comes back as a 400 carrying the
      // per-row reasons, which the list shows against each asset.
      const bulkResult = (err as AxiosError<BulkOperationResult>).response
        ?.data;
      if (bulkResult?.failedRequest?.length) {
        setFailedStatus(bulkResult);

        return;
      }

      if (variant === 'drawer') {
        showErrorToast(
          err as AxiosError,
          t('server.add-entity-error', {
            entity: t('label.asset-plural').toLowerCase(),
          })
        );
      } else {
        showErrorToast(err as AxiosError);
      }
    },
    [variant, t]
  );

  const handleSave = useCallback(async () => {
    try {
      setIsSaveLoading(true);
      setFailedStatus(undefined);
      pendingSaveRef.current = true;
      if (!activeEntity) {
        return;
      }

      const entities = [...(selectedItems?.values() ?? [])].map((item) => {
        return getEntityReferenceFromEntity(item, item.entityType);
      });

      const nonDomainSavers: Partial<
        Record<AssetsOfEntity, () => Promise<unknown>>
      > = {
        [AssetsOfEntity.DATA_PRODUCT]: () =>
          addAssetsToDataProduct(
            activeEntity.fullyQualifiedName ?? '',
            entities
          ),
        [AssetsOfEntity.DATA_PRODUCT_INPUT_PORT]: () =>
          addInputPortsToDataProduct(
            activeEntity.fullyQualifiedName ?? '',
            entities
          ),
        [AssetsOfEntity.DATA_PRODUCT_OUTPUT_PORT]: () =>
          addOutputPortsToDataProduct(
            activeEntity.fullyQualifiedName ?? '',
            entities
          ),
        [AssetsOfEntity.GLOSSARY]: () =>
          addAssetsToGlossaryTerm(activeEntity as GlossaryTerm, entities),
        [AssetsOfEntity.TAG]: () =>
          addAssetsToTags(activeEntity.id ?? '', entities),
        [AssetsOfEntity.METRIC]: () =>
          addMetricTabAssets(activeEntity.fullyQualifiedName ?? '', entities),
      };

      let res;
      if (type === AssetsOfEntity.DOMAIN) {
        const domainFqn = activeEntity.fullyQualifiedName ?? '';
        const dryRunResult = await addAssetsToDomain(domainFqn, entities, {
          dryRun: true,
        });
        const impacts = getDomainDryRunImpacts(dryRunResult);
        if (impacts.length > 0) {
          setDryRunWarnings(impacts);
          setPendingDomainEntities(entities);
          setIsSaveLoading(false);

          return;
        }
        res = await addAssetsToDomain(domainFqn, entities);
        queryClient.invalidateQueries({
          queryKey: domainAssetsCountQueryKey,
        });
      } else {
        const saver = nonDomainSavers[type];
        if (saver) {
          res = await saver();
        }
      }

      await processSaveResponse(res);
    } catch (err) {
      handleSaveError(err);
    } finally {
      pendingSaveRef.current = false;
      earlyActivitiesRef.current.clear();
      setIsSaveLoading(false);
    }
  }, [activeEntity, selectedItems, type, processSaveResponse, handleSaveError]);

  const onSaveAction = useCallback(() => {
    handleSave();
  }, [handleSave]);

  const confirmDomainAssetMove = useCallback(async () => {
    if (!activeEntity || !pendingDomainEntities) {
      return;
    }
    try {
      setIsSaveLoading(true);
      pendingSaveRef.current = true;
      const res = await addAssetsToDomain(
        activeEntity.fullyQualifiedName ?? '',
        pendingDomainEntities
      );
      queryClient.invalidateQueries({ queryKey: domainAssetsCountQueryKey });
      setDryRunWarnings(undefined);
      setPendingDomainEntities(undefined);
      await processSaveResponse(res);
    } catch (err) {
      handleSaveError(err);
    } finally {
      pendingSaveRef.current = false;
      earlyActivitiesRef.current.clear();
      setIsSaveLoading(false);
    }
  }, [
    activeEntity,
    pendingDomainEntities,
    processSaveResponse,
    handleSaveError,
  ]);

  const cancelDomainAssetMove = useCallback(() => {
    setDryRunWarnings(undefined);
    setPendingDomainEntities(undefined);
  }, []);

  const onScroll: UIEventHandler<HTMLElement> = useCallback(
    (e) => {
      const remainingScrollHeight =
        e.currentTarget.scrollHeight -
        e.currentTarget.scrollTop -
        e.currentTarget.clientHeight;

      if (
        remainingScrollHeight < SCROLL_BOTTOM_THRESHOLD_PX &&
        items.length < totalCount
      ) {
        if (isLoading) {
          return;
        }

        fetchEntities({
          searchText,
          page: pageNumber + 1,
          index: activeFilter,
          updatedQueryFilter: combinedQueryFilter,
        });
      }
    },
    [
      pageNumber,
      activeFilter,
      searchText,
      totalCount,
      items,
      combinedQueryFilter,
      isLoading,
      fetchEntities,
    ]
  );

  // Items picked from the other mode's results are no longer listed, so keeping
  // them selected would save assets the user cannot see.
  const onExactNameChange = useCallback((isSelected: boolean) => {
    setIsExactName(isSelected);
    setSelectedItems(undefined);
  }, []);

  const onSelectAll = (selectAll: boolean) => {
    setSelectedItems((prevItems) => {
      const selectedItemMap = new Map(prevItems ?? []);

      if (selectAll) {
        items.forEach(({ _source }) => {
          const id = _source.id;
          if (id) {
            selectedItemMap.set(id, _source);
          }
        });
      } else {
        selectedItemMap.clear();
      }

      return selectedItemMap;
    });
  };

  const getErrorStatusAndMessage = useCallback(
    (id: string) => {
      if (!failedStatus?.failedRequest) {
        return {
          isError: false,
          errorMessage: null,
        };
      }

      const matchingStatus = failedStatus.failedRequest.find(
        (status) => status.request.id === id
      );

      return {
        isError: !!matchingStatus,
        errorMessage: matchingStatus ? matchingStatus.message : null,
      };
    },
    [failedStatus]
  );

  const handleQuickFiltersChange = (data: ExploreQuickFilterField[]) => {
    const quickFilterQuery = getQuickFilterQuery(data);
    setQuickFilterQuery(quickFilterQuery);
  };

  const handleQuickFiltersValueSelect = useCallback(
    (field: ExploreQuickFilterField) => {
      setFilters((pre) => {
        const data = pre.map((preField) => {
          if (preField.key === field.key) {
            return field;
          } else {
            return preField;
          }
        });

        handleQuickFiltersChange(data);

        return data;
      });
    },
    [setFilters]
  );

  const clearFilters = useCallback(() => {
    const clearedData = filters.map((preField) => {
      return { ...preField, value: [] };
    });

    setFilters(clearedData);
    setQuickFilterQuery(undefined);
  }, [filters]);

  useEffect(() => {
    if (socket) {
      socket.on(SOCKET_EVENTS.BULK_ASSETS_CHANNEL, (newActivity) => {
        if (!newActivity) {
          return;
        }

        const activity = JSON.parse(newActivity) as BulkAssetsActivity;

        // The channel is per-user, so another tab's job also lands here and
        // would close this drawer; only react to the job we started.
        if (!activeJobIdRef.current) {
          if (pendingSaveRef.current) {
            earlyActivitiesRef.current.set(activity.jobId, activity);
          }

          return;
        }

        if (activity.jobId !== activeJobIdRef.current) {
          return;
        }

        handleTerminalActivity(activity);
      });
    }

    return () => {
      socket?.off(SOCKET_EVENTS.BULK_ASSETS_CHANNEL);
    };
  }, [socket, handleTerminalActivity]);

  return {
    assetsFilter,
    activeFilter,
    activeEntity,
    search,
    setSearch,
    isExactName,
    onExactNameChange,
    items,
    failedStatus,
    dryRunWarnings,
    exportJob,
    selectedItems,
    isLoading,
    isSaveLoading,
    isRefreshPending,
    assetJobResponse,
    aggregations,
    quickFilterQuery,
    filters,
    totalCount,
    handleCardClick,
    onSaveAction,
    confirmDomainAssetMove,
    cancelDomainAssetMove,
    onScroll,
    onSelectAll,
    getErrorStatusAndMessage,
    handleQuickFiltersValueSelect,
    clearFilters,
  };
};

export type UseAssetSelectionStateReturn = ReturnType<
  typeof useAssetSelectionState
>;
