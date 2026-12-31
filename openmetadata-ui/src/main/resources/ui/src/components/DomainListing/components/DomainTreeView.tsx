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

import type { Key, Selection } from '@openmetadata/ui-core-components';
import {
  Avatar,
  Badge,
  Box,
  Tree,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  Globe01 as DomainIcon,
  NoSearch,
  Plus as Expand,
} from '@openmetadata/ui-core-components/icons';
import { useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { compare, Operation as JsonPathOperation } from 'fast-json-patch';
import { isEmpty } from 'lodash';
import {
  startTransition,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { useLocation, useNavigate } from 'react-router-dom';
import { usePermissionProvider } from '../../../context/PermissionProvider/PermissionProvider';
import { useIsRouteVisible } from '../../../context/RouteVisibilityProvider/RouteVisibilityProvider';
import { EntityTabs, TabSpecificField } from '../../../enums/entity.enum';
import { Domain } from '../../../generated/entity/domains/domain';
import { Operation } from '../../../generated/entity/policies/policy';
import { EntityReference } from '../../../generated/type/entityReference';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useDomainStore } from '../../../hooks/useDomainStore';
import {
  addFollower,
  getDomainByName,
  getDomainChildrenPaginated,
  patchDomains,
  removeFollower,
  searchDomains,
} from '../../../rest/domainAPI';
import { invalidateDomainStyles } from '../../../rest/queries/domainStyleQuery';
import { domainBuildESQuery } from '../../../utils/DomainESQueryUtils';
import { filterDomainsToAllowed } from '../../../utils/DomainRestrictionUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getEntityAvatarProps } from '../../../utils/IconUtils';
import {
  escapeESReservedCharacters,
  getDecodedFqn,
  getEncodedFqn,
} from '../../../utils/StringUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import NoDataPlaceholder from '../../common/EmptyPlaceholder/NoDataPlaceholder';
import NoSearchResultsPlaceholder from '../../common/EmptyPlaceholder/NoSearchResultsPlaceholder';
import Loader from '../../common/Loader/Loader';
import ResizableLeftPanels from '../../common/ResizablePanels/ResizableLeftPanels';
import DomainDetails from '../../Domain/DomainDetails/DomainDetails.component';
import '../../ExploreV1/exploreV1.less';

interface DomainTreeViewProps {
  searchQuery?: string;
  filters?: Record<string, string[]>;
  customPropertyFilter?: string;
  refreshToken?: number;
  openAddDomainDrawer?: () => void;
  onClearSearch?: () => void;
}

const INITIAL_PAGE_SIZE = 15;
const SCROLL_TRIGGER_THRESHOLD = 200;
const LOAD_MORE_ITEM_SUFFIX = '__load_more';

type ChildPagingState = Record<
  string,
  { offset: number; limit: number; total: number }
>;

// Derived, per-node tree-rendering flags pulled out of the `.map` callback so
// that callback keeps only rendering branches, not these lookups too.
const getTreeNodeMeta = (
  node: Domain,
  childPaging: ChildPagingState,
  loadingChildren: Record<string, boolean>
) => {
  const identifier = node?.fullyQualifiedName || node?.name || node?.id;
  const childDomains = (node?.children as unknown as Domain[]) ?? [];
  const childrenCount = node?.childrenCount || childDomains?.length || 0;
  const hasChildren = childDomains?.length > 0 || childrenCount > 0;
  const isLoading = loadingChildren?.[identifier as string] ?? false;
  const paging = childPaging?.[identifier as string];
  const hasMoreChildren =
    paging != null && paging?.offset + paging?.limit < paging?.total;

  return {
    identifier,
    childDomains,
    childrenCount,
    hasChildren,
    isLoading,
    hasMoreChildren,
  };
};

const LoadMoreTreeItem = ({
  identifier,
  isLoading,
  t,
  onLoadMore,
}: {
  identifier: string;
  isLoading: boolean;
  t: (key: string) => string;
  onLoadMore: (identifier: string) => void;
}) => (
  <Tree.Item
    id={`${identifier}${LOAD_MORE_ITEM_SUFFIX}`}
    key={`${identifier}${LOAD_MORE_ITEM_SUFFIX}`}
    textValue={t('label.load-more')}>
    <Tree.ItemContent showExpandIcon={false}>
      <button
        className="tw:flex tw:items-center tw:gap-2 tw:cursor-pointer tw:text-brand-primary tw:text-sm"
        type="button"
        onClick={(e) => {
          e.stopPropagation();
          onLoadMore(identifier);
        }}>
        {isLoading ? <Loader size="small" /> : t('label.load-more')}
      </button>
    </Tree.ItemContent>
  </Tree.Item>
);

const DomainTreeView = ({
  searchQuery,
  filters,
  customPropertyFilter,
  refreshToken = 0,
  openAddDomainDrawer,
  onClearSearch,
}: DomainTreeViewProps) => {
  const location = useLocation();
  const navigate = useNavigate();
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  const { currentUser } = useApplicationStore();
  const { userDomains, isDomainRestricted } = useDomainStore();
  const { permissions } = usePermissionProvider();

  const [hierarchy, setHierarchy] = useState<Domain[]>([]);
  const [expandedItems, setExpandedItems] = useState<string[]>([]);
  const [selectedFqn, setSelectedFqn] = useState<string | null>(null);
  // Undefined = no explicit tab; DomainDetails resolves it to the persona's first tab.
  const [activeTab, setActiveTab] = useState<EntityTabs | undefined>(undefined);
  const [selectedDomain, setSelectedDomain] = useState<Domain | null>(null);
  const [isHierarchyLoading, setIsHierarchyLoading] = useState<boolean>(false);
  const [isDomainLoading, setIsDomainLoading] = useState<boolean>(false);
  const [isFollowingLoading, setIsFollowingLoading] = useState<boolean>(false);
  const [isLoadingMore, setIsLoadingMore] = useState<boolean>(false);
  const [domainMapper, setDomainMapper] = useState<Record<string, Domain>>({});
  const [loadingChildren, setLoadingChildren] = useState<
    Record<string, boolean>
  >({});
  const [childPaging, setChildPaging] = useState<
    Record<
      string,
      {
        offset: number;
        limit: number;
        total: number;
      }
    >
  >({});

  const [rootPaging, setRootPaging] = useState({
    offset: 0,
    limit: INITIAL_PAGE_SIZE,
    total: 0,
  });
  const [hasMore, setHasMore] = useState<boolean>(true);

  const scrollContainerRef = useRef<HTMLDivElement | null>(null);
  const selectedFqnRef = useRef<string | null>(null);
  const isRouteVisible = useIsRouteVisible();
  const lastLoadedRef = useRef<string>('');

  const currentUserId = currentUser?.id ?? '';

  const hasActiveFilters = useMemo(() => {
    return (
      Boolean(customPropertyFilter) ||
      Object.values(filters ?? {}).some((values) => values?.length > 0)
    );
  }, [filters, customPropertyFilter]);

  const queryFilter = useMemo(() => {
    if (!hasActiveFilters) {
      return undefined;
    }

    return JSON.stringify(
      domainBuildESQuery(filters ?? {}, undefined, customPropertyFilter)
    );
  }, [filters, customPropertyFilter, hasActiveFilters]);

  useEffect(() => {
    const map: Record<string, Domain> = {};

    const buildIndex = (domains: Domain[]) => {
      for (const d of domains) {
        map[d.fullyQualifiedName as string] = d;

        if (d.children?.length) {
          buildIndex(d.children as unknown as Domain[]);
        }
      }
    };

    buildIndex(hierarchy);
    setDomainMapper(map);
  }, [hierarchy]);

  useEffect(() => {
    selectedFqnRef.current = selectedFqn;
  }, [selectedFqn]);

  const updateExpansionForFqn = useCallback((fqn: string) => {
    setExpandedItems((prev) => {
      const next = new Set(prev);
      const current = fqn;
      next.add(current);

      return Array.from(next);
    });
  }, []);

  const selectDomain = (
    domains: Domain[],
    resetExpandedItems = false,
    domainFqn?: string
  ) => {
    const firstDomain = domains?.[0] ?? {};
    const initialFqn =
      domainFqn ??
      (firstDomain?.fullyQualifiedName || firstDomain?.name || firstDomain?.id);

    setSelectedFqn(initialFqn);

    if (resetExpandedItems) {
      setExpandedItems([initialFqn]);
    } else {
      updateExpansionForFqn(initialFqn);
    }

    return firstDomain;
  };

  const applySelection = useCallback(
    (
      domains: Domain[],
      resetExpandedItems = false,
      domainFqn?: string | undefined,
      shouldLoadChildren = true
    ) => {
      const firstDomain = selectDomain(domains, resetExpandedItems, domainFqn);

      if ((firstDomain?.childrenCount || 0) > 0 && shouldLoadChildren) {
        // eslint-disable-next-line @typescript-eslint/no-use-before-define -- useCallback defined below
        loadDomains(firstDomain.fullyQualifiedName as string);
      }
    },
    [updateExpansionForFqn, searchQuery]
  );

  const searchDomain = useCallback(
    async (value?: string) => {
      try {
        setIsHierarchyLoading(true);
        const encodedValue = getEncodedFqn(escapeESReservedCharacters(value));
        const results: Domain[] = await searchDomains(
          encodedValue,
          1,
          queryFilter ? JSON.parse(queryFilter) : undefined
        );

        const filteredResults =
          isDomainRestricted && userDomains.length
            ? filterDomainsToAllowed(results, userDomains)
            : results;

        setHierarchy(filteredResults);
        selectDomain(filteredResults);
      } catch (error) {
        showErrorToast(
          error as AxiosError,
          t('server.entity-fetch-error', {
            entity: t('label.domain-plural'),
          })
        );
      } finally {
        setIsHierarchyLoading(false);
      }
    },
    [t, isDomainRestricted, userDomains, queryFilter]
  );

  const fetchDomainDetails = useCallback(
    async (fqn: string) => {
      if (!fqn) {
        setSelectedDomain(null);

        return;
      }
      setIsDomainLoading(true);
      try {
        const data = await getDomainByName(fqn, {
          fields: [
            TabSpecificField.CHILDREN,
            TabSpecificField.OWNERS,
            TabSpecificField.PARENT,
            TabSpecificField.EXPERTS,
            TabSpecificField.TAGS,
            TabSpecificField.FOLLOWERS,
            TabSpecificField.EXTENSION,
          ],
        });

        setSelectedDomain(data);
      } catch (error) {
        showErrorToast(
          error as AxiosError,
          t('server.entity-fetch-error', {
            entity: t('label.domain-lowercase'),
          })
        );
      } finally {
        setIsDomainLoading(false);
      }
    },
    [t]
  );

  const handleError = useCallback(
    (error: unknown) => {
      showErrorToast(
        error as AxiosError,
        t('server.entity-fetch-error', {
          entity: t('label.domain-plural'),
        })
      );
    },
    [t]
  );

  const loadRootDomains = async (isLoadMore: boolean) => {
    const setLoadingState = isLoadMore
      ? setIsLoadingMore
      : setIsHierarchyLoading;
    setLoadingState(true);

    if (!isLoadMore) {
      setRootPaging({ offset: 0, limit: INITIAL_PAGE_SIZE, total: 0 });
      setHasMore(true);
    }

    try {
      const currentOffset = isLoadMore
        ? rootPaging.offset + rootPaging.limit
        : 0;

      const response = await getDomainChildrenPaginated(
        undefined,
        rootPaging.limit,
        currentOffset
      );

      const rawDomains = response.data ?? [];
      const domains =
        isDomainRestricted && userDomains.length
          ? filterDomainsToAllowed(rawDomains, userDomains)
          : rawDomains;
      const total = response.paging.total;

      setHierarchy((prev) => (isLoadMore ? [...prev, ...domains] : domains));

      if (!isLoadMore) {
        applySelection(domains, true);
      }

      setRootPaging({
        offset: currentOffset,
        limit: rootPaging.limit,
        total,
      });

      setHasMore(currentOffset + rootPaging.limit < total);
    } catch (error) {
      handleError(error);
    } finally {
      setLoadingState(false);
    }
  };

  const updateNested = (
    domains: EntityReference[],
    targetFqn: string,
    newChildren: Domain[],
    isAppend = false
  ): EntityReference[] => {
    return domains.map((domain) => {
      const domainData = domain as unknown as Domain;
      if (domainData.fullyQualifiedName === targetFqn) {
        return {
          ...domainData,
          children: isAppend
            ? [...(domainData.children ?? []), ...newChildren]
            : newChildren,
        } as unknown as EntityReference;
      }

      if (domainData.children?.length) {
        return {
          ...domainData,
          children: updateNested(
            domainData.children,
            targetFqn,
            newChildren,
            isAppend
          ),
        } as unknown as EntityReference;
      }

      return domain;
    });
  };

  const updateDomainInHierarchy = (
    domains: Domain[],
    updatedDomain: Domain
  ): Domain[] => {
    return domains.map((domain) => {
      if (domain.id === updatedDomain.id) {
        return {
          ...updatedDomain,
          children: domain.children,
        };
      }

      if (domain.children?.length) {
        return {
          ...domain,
          children: updateDomainInHierarchy(
            domain.children as unknown as Domain[],
            updatedDomain
          ) as unknown as EntityReference[],
        };
      }

      return domain;
    });
  };

  const loadChildDomains = useCallback(
    async (parentFqn: string, isLoadMore = false) => {
      setLoadingChildren((prev) => ({ ...prev, [parentFqn]: true }));

      try {
        const currentPaging = childPaging[parentFqn] || {
          offset: 0,
          limit: INITIAL_PAGE_SIZE,
          total: 0,
        };

        const currentOffset = isLoadMore
          ? currentPaging.offset + currentPaging.limit
          : 0;

        const response = await getDomainChildrenPaginated(
          parentFqn,
          INITIAL_PAGE_SIZE,
          currentOffset
        );
        const children = response.data ?? [];
        const total = response.paging.total;

        setChildPaging((prev) => ({
          ...prev,
          [parentFqn]: {
            offset: currentOffset,
            limit: INITIAL_PAGE_SIZE,
            total,
          },
        }));

        setHierarchy((prev): Domain[] => {
          const updated = prev.map((domain) => {
            if (domain.fullyQualifiedName === parentFqn) {
              return {
                ...domain,
                children: isLoadMore
                  ? [...(domain.children ?? []), ...children]
                  : children,
              };
            }

            if (domain.children?.length) {
              return {
                ...domain,
                children: updateNested(
                  domain.children,
                  parentFqn,
                  children,
                  isLoadMore
                ),
              };
            }

            return domain;
          });

          return updated as Domain[];
        });
      } catch (error) {
        handleError(error);
      } finally {
        setLoadingChildren((prev) => ({ ...prev, [parentFqn]: false }));
      }
    },
    [handleError, childPaging]
  );

  const loadDomains = useCallback(
    async (parentFqn?: string, isLoadMore = false) => {
      const key = parentFqn || '__root__';
      if (loadingChildren[key]) {
        return;
      }

      if (parentFqn) {
        await loadChildDomains(parentFqn, isLoadMore);
      } else {
        await loadRootDomains(isLoadMore);
      }
    },
    [loadingChildren, rootPaging, applySelection, loadChildDomains]
  );
  // Keyed on `queryFilter`, not `hasActiveFilters`: swapping one active filter
  // for another leaves the boolean true, so the tree would keep showing the
  // previous result set. A serialized filter also keeps paging-only URL changes
  // from rerunning the search and selecting its first result.
  // While AI mode keeps the page mounted in the background, the URL belongs to
  // another page; returning reloads only if something changed.
  useEffect(() => {
    const signature = JSON.stringify([refreshToken, searchQuery, queryFilter]);
    if (!isRouteVisible || signature === lastLoadedRef.current) {
      return;
    }
    lastLoadedRef.current = signature;

    if (searchQuery || hasActiveFilters) {
      searchDomain(searchQuery);
    } else {
      loadDomains();
    }
  }, [refreshToken, searchQuery, queryFilter, isRouteVisible]);

  useEffect(() => {
    if (selectedFqn) {
      fetchDomainDetails(selectedFqn);
      updateExpansionForFqn(selectedFqn);
    }
  }, [fetchDomainDetails, selectedFqn, updateExpansionForFqn]);

  useEffect(() => {
    if (selectedFqn) {
      // Reset so the newly selected domain lands on its first rendered tab.
      setActiveTab(undefined);
    }
  }, [selectedFqn]);

  // The tree swaps the right pane without changing the route, so the URL page
  // position (`page` is the sub-domain listing's key) would carry over to the
  // next domain instead of resetting like a route change does.
  const clearPagingParams = useCallback(() => {
    const searchParams = new URLSearchParams(location.search);
    const pagingKeys = ['currentPage', 'cursorType', 'cursorValue', 'page'];
    if (!pagingKeys.some((key) => searchParams.has(key))) {
      return;
    }
    pagingKeys.forEach((key) => searchParams.delete(key));
    navigate(
      { search: searchParams.toString(), hash: location.hash },
      { replace: true }
    );
  }, [location.hash, location.search, navigate]);

  // Keyed on the selection itself so every path that moves it (tree click,
  // search/filter reselect, delete, sub-domain navigation) resets paging. The
  // first selection, e.g. after a reload, keeps its page.
  const lastSelectedFqnRef = useRef<string | null>(null);
  useEffect(() => {
    if (!selectedFqn) {
      return;
    }
    if (
      lastSelectedFqnRef.current &&
      lastSelectedFqnRef.current !== selectedFqn
    ) {
      clearPagingParams();
    }
    lastSelectedFqnRef.current = selectedFqn;
  }, [selectedFqn, clearPagingParams]);

  // Assets and Data Products share the `currentPage` key. React Router applies
  // the URL change in a transition, so the tab switch joins it; otherwise the
  // new tab mounts first and fetches the previous tab's page.
  const handleActiveTabChange = useCallback(
    (tab: EntityTabs) => {
      startTransition(() => {
        clearPagingParams();
        setActiveTab(tab);
      });
    },
    [clearPagingParams]
  );

  const handleSelectionChange = useCallback(
    (keys: Selection) => {
      if (keys === 'all') {
        return;
      }

      const nextFqn = Array.from(keys).map(String)[0] ?? null;

      if (
        !nextFqn ||
        nextFqn.endsWith(LOAD_MORE_ITEM_SUFFIX) ||
        nextFqn === selectedFqnRef.current
      ) {
        return;
      }

      setSelectedFqn(nextFqn);
      updateExpansionForFqn(nextFqn);
    },
    [updateExpansionForFqn]
  );

  const handleExpandedChange = useCallback(
    (keys: Selection) => {
      if (keys === 'all') {
        return;
      }

      const ids = Array.from(keys).map(String);
      const newlyExpandedIds = ids.filter((id) => !expandedItems.includes(id));

      for (const fqn of newlyExpandedIds) {
        const domain = domainMapper[fqn];

        if (!domain) {
          continue;
        }

        const hasLoaded = (domain.children?.length || 0) > 0;
        const hasChildrenCount = (domain.childrenCount ?? 0) > 0;

        if (!hasLoaded && hasChildrenCount && !loadingChildren[fqn]) {
          loadDomains(fqn);
        }
      }

      setExpandedItems(ids);
    },
    [expandedItems, domainMapper, loadDomains, loadingChildren]
  );

  const refreshAll = useCallback(async () => {
    if (searchQuery) {
      await searchDomain(searchQuery);

      return;
    }
    await loadDomains(selectedFqn ?? undefined);
  }, [loadDomains, selectedFqn, searchDomain, searchQuery]);

  const handleDomainUpdate = useCallback(
    async (updatedData: Domain) => {
      if (!selectedDomain) {
        return;
      }

      const jsonPatch = compare(
        selectedDomain,
        updatedData
      ) as unknown as Operation[];
      try {
        const response = await patchDomains(
          selectedDomain.id,
          jsonPatch as unknown as JsonPathOperation[]
        );
        setSelectedDomain(response);
        void invalidateDomainStyles(queryClient);

        if (response.fullyQualifiedName) {
          setSelectedFqn(response.fullyQualifiedName);
        }

        setHierarchy((prev) => updateDomainInHierarchy(prev, response));

        await refreshAll();
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    },
    [queryClient, refreshAll, selectedDomain]
  );

  const handleDomainDelete = useCallback(async () => {
    const deletedFqn = selectedFqnRef.current;
    const domainToDelete = domainMapper[deletedFqn as string];
    const parentDomainFqn = domainToDelete?.parent?.fullyQualifiedName;

    setHierarchy((prev) => {
      const removeDomain = (domains: Domain[]): Domain[] => {
        const result: Domain[] = [];

        for (const domain of domains) {
          if (domain.fullyQualifiedName === deletedFqn) {
            continue;
          }

          if (domain.children?.length) {
            const newChildren = removeDomain(
              domain.children as unknown as Domain[]
            );
            result.push({
              ...domain,
              children: newChildren as unknown as EntityReference[],
            });
          } else {
            result.push(domain);
          }
        }

        return result;
      };

      const result = removeDomain(prev);

      applySelection(result, false, parentDomainFqn, false);

      return result;
    });

    setSelectedDomain(null);
  }, [domainMapper, applySelection]);

  const followDomain = useCallback(async () => {
    if (!selectedDomain?.id || !currentUserId) {
      return;
    }

    try {
      const res = await addFollower(selectedDomain.id, currentUserId);
      const { newValue } = res.changeDescription.fieldsAdded?.[0] ?? {};

      setSelectedDomain((prev) =>
        prev
          ? {
              ...prev,
              followers: [...(prev.followers ?? []), ...(newValue ?? [])],
            }
          : prev
      );
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('server.entity-follow-error', {
          entity: getEntityName(selectedDomain),
        })
      );
    }
  }, [currentUserId, selectedDomain, t]);

  const unFollowDomain = useCallback(async () => {
    if (!selectedDomain?.id || !currentUserId) {
      return;
    }

    try {
      const res = await removeFollower(selectedDomain.id, currentUserId);
      const { oldValue } = res.changeDescription.fieldsDeleted?.[0] ?? {};
      const removedFollowerId = oldValue?.[0]?.id;

      setSelectedDomain((prev) =>
        prev
          ? {
              ...prev,
              followers:
                prev.followers?.filter(
                  (follower) => follower.id !== removedFollowerId
                ) ?? [],
            }
          : prev
      );
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('server.entity-unfollow-error', {
          entity: getEntityName(selectedDomain),
        })
      );
    }
  }, [currentUserId, selectedDomain, t]);

  const isFollowing = useMemo(() => {
    if (!selectedDomain?.followers?.length || !currentUserId) {
      return false;
    }

    return selectedDomain.followers.some(({ id }) => id === currentUserId);
  }, [currentUserId, selectedDomain?.followers]);

  const handleFollowingToggle = useCallback(async () => {
    if (!selectedDomain) {
      return;
    }
    setIsFollowingLoading(true);
    try {
      if (isFollowing) {
        await unFollowDomain();
      } else {
        await followDomain();
      }
    } finally {
      setIsFollowingLoading(false);
    }
  }, [followDomain, isFollowing, selectedDomain, unFollowDomain]);

  const handleNavigate = useCallback(
    (path: string) => {
      if (path.includes('/versions/')) {
        navigate(path);

        return;
      }

      const regex = /^\/domain\/([^/]+)(?:\/([^/]+))?/;
      const match = regex.exec(path);
      if (match) {
        const decodedFqn = getDecodedFqn(match[1]);
        setSelectedFqn(decodedFqn);

        const requestedTab = match[2] as EntityTabs | undefined;
        if (requestedTab && Object.values(EntityTabs).includes(requestedTab)) {
          setActiveTab(requestedTab);
        } else {
          // No tab in the URL -- let DomainDetails resolve the first rendered tab.
          setActiveTab(undefined);
        }

        updateExpansionForFqn(decodedFqn);
        fetchDomainDetails(decodedFqn);
      } else {
        navigate(path);
      }
    },
    [fetchDomainDetails, navigate, updateExpansionForFqn]
  );

  const handleAction = useCallback(
    (key: Key) => {
      const keyStr = String(key);

      if (keyStr.endsWith(LOAD_MORE_ITEM_SUFFIX)) {
        const parentFqn = keyStr.slice(0, -LOAD_MORE_ITEM_SUFFIX.length);
        loadDomains(parentFqn, true);
      }
    },
    [loadDomains]
  );

  const handleScroll = useCallback(
    (event: React.UIEvent<HTMLDivElement>) => {
      const isScrollLoadBlocked =
        !hasMore || isLoadingMore || isHierarchyLoading;
      if (isScrollLoadBlocked || searchQuery || hasActiveFilters) {
        return;
      }

      const { scrollTop, scrollHeight, clientHeight } = event.currentTarget;

      if (scrollHeight - scrollTop - clientHeight < SCROLL_TRIGGER_THRESHOLD) {
        loadDomains(undefined, true);
      }
    },
    [
      hasMore,
      isLoadingMore,
      isHierarchyLoading,
      searchQuery,
      hasActiveFilters,
      loadDomains,
    ]
  );

  const renderTreeItems = useCallback(
    (nodes: Domain[]) => {
      return nodes.map((node) => {
        const {
          identifier,
          childDomains,
          childrenCount,
          hasChildren,
          isLoading,
          hasMoreChildren,
        } = getTreeNodeMeta(node, childPaging, loadingChildren);

        if (!identifier) {
          return null;
        }

        return (
          <Tree.Item
            id={identifier}
            key={identifier}
            textValue={getEntityName(node)}>
            <Tree.ItemContent showGuideLines hasChildItems={hasChildren}>
              <Box
                align="center"
                className="tw:min-w-0 tw:[overflow-wrap:anywhere]"
                direction="row"
                gap={2}>
                <Avatar size="xs" {...getEntityAvatarProps(node)} />
                <Typography
                  className="tw:text-primary tw:min-w-0"
                  size="text-sm"
                  weight="regular">
                  {getEntityName(node)}
                </Typography>
                {hasChildren && (
                  <Badge
                    className="tw:px-3"
                    color="gray"
                    size="xs"
                    type="pill-color">
                    {childrenCount}
                  </Badge>
                )}
                {isLoading && <Loader size="small" />}
              </Box>
            </Tree.ItemContent>
            {childDomains.length > 0 && renderTreeItems(childDomains)}
            {hasMoreChildren && (
              <LoadMoreTreeItem
                identifier={identifier}
                isLoading={isLoading}
                t={t}
                onLoadMore={(id) => loadDomains(id, true)}
              />
            )}
          </Tree.Item>
        );
      });
    },
    [loadingChildren, childPaging, loadDomains, t]
  );

  const domainSection = useMemo(() => {
    if (isDomainLoading) {
      return <Loader />;
    }

    if (selectedDomain) {
      return (
        <DomainDetails
          isTreeView
          activeTab={activeTab}
          domain={selectedDomain}
          handleFollowingClick={handleFollowingToggle}
          isFollowing={isFollowing}
          isFollowingLoading={isFollowingLoading}
          refreshDomains={refreshAll}
          onActiveTabChange={handleActiveTabChange}
          onDelete={handleDomainDelete}
          onNavigate={handleNavigate}
          onRefresh={refreshAll}
          onUpdate={handleDomainUpdate}
        />
      );
    }

    return (
      <Typography className="tw:block tw:text-secondary tw:mt-2" size="text-sm">
        {t('label.no-entity-selected', {
          entity: t('label.domain'),
        })}
      </Typography>
    );
  }, [
    isDomainLoading,
    selectedDomain,
    activeTab,
    handleActiveTabChange,
    handleFollowingToggle,
    isFollowing,
    isFollowingLoading,
    refreshAll,
    handleDomainDelete,
    handleNavigate,
    handleDomainUpdate,
    t,
  ]);

  const hierarchySection = useMemo(() => {
    if (isHierarchyLoading) {
      return <Loader />;
    }

    if (hierarchy.length === 0) {
      return (
        <Typography
          className="tw:block tw:text-secondary tw:mt-2"
          size="text-sm">
          {t('label.no-entity-available', {
            entity: t('label.domain-plural'),
          })}
        </Typography>
      );
    }

    return (
      <>
        <Tree
          aria-label={t('label.domain-plural')}
          className="domain-tree-view"
          expandedKeys={new Set(expandedItems)}
          selectedKeys={
            selectedFqn ? new Set([selectedFqn]) : new Set<string>()
          }
          selectionMode="single"
          onAction={handleAction}
          onExpandedChange={handleExpandedChange}
          onSelectionChange={handleSelectionChange}>
          {renderTreeItems(hierarchy)}
        </Tree>
        {isLoadingMore && (
          <Box className="tw:py-2" justify="center">
            <Loader size="small" />
          </Box>
        )}
      </>
    );
  }, [
    isHierarchyLoading,
    hierarchy,
    expandedItems,
    selectedFqn,
    isLoadingMore,
    handleExpandedChange,
    handleSelectionChange,
    renderTreeItems,
    t,
  ]);
  if (!isHierarchyLoading && isEmpty(hierarchy)) {
    if (searchQuery?.trim() || hasActiveFilters) {
      return (
        <div className="tw:relative tw:flex-1 tw:h-full">
          <NoSearchResultsPlaceholder
            actions={[
              {
                color: 'primary',
                key: 'clear-filters',
                label: t('label.clear-entity', { entity: t('label.all') }),
                onPress: () => onClearSearch?.(),
              },
            ]}
            description={t('message.check-spelling-or-try-different-term')}
            icon={<NoSearch />}
            title={t('label.no-matching-results')}
          />
        </div>
      );
    }

    return (
      <div className="tw:relative tw:flex-1 tw:h-full">
        <NoDataPlaceholder
          actions={
            permissions.domain?.Create
              ? [
                  {
                    color: 'primary',
                    iconLeading: <Expand size={14} />,
                    key: 'add-domain',
                    label: t('label.add-entity', { entity: t('label.domain') }),
                    onPress: openAddDomainDrawer,
                  },
                ]
              : []
          }
          description={t('message.no-data-message', {
            entity: t('label.domain-lowercase-plural'),
          })}
          icon={<DomainIcon className="tw:text-fg-brand-primary" />}
          title={t('label.no-entity', { entity: t('label.domain-plural') })}
        />
      </div>
    );
  }

  return (
    // No panel title: the page header above already carries the "Domains"
    // heading and its learning icon, and the row cost the tree ~55px of list
    // height. `h-full` on the container and both scrollers replaces a pair of
    // `max-h-[calc(80vh-Npx)]` guesses that left dead space below the panels
    // at some viewport heights and overflowed the card at others.
    <ResizableLeftPanels
      className="tw:h-full"
      firstPanel={{
        className: 'domain-tree-panel border-right border-gray-200',
        minWidth: 280,
        flex: 0.25,
        children: (
          <div
            className="tw:h-full tw:min-h-0 tw:pt-4.5 tw:pr-3 tw:overflow-y-auto"
            ref={scrollContainerRef}
            onScroll={handleScroll}>
            {hierarchySection}
          </div>
        ),
      }}
      secondPanel={{
        className: 'domain-details-panel',
        minWidth: 600,
        flex: 0.75,
        children: (
          <div className="tw:h-full tw:min-h-0 tw:pt-3 tw:overflow-y-auto">
            {domainSection}
          </div>
        ),
      }}
    />
  );
};

export default DomainTreeView;
