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
  QueryClient,
  skipToken,
  useQuery,
  useQueryClient,
} from '@tanstack/react-query';
import { useCallback, useState } from 'react';
import { DEFAULT_DOMAIN_VALUE } from '../../../../constants/constants';
import { OperationPermission } from '../../../../context/PermissionProvider/PermissionProvider.interface';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { TestCaseIncidentGroup } from '../../../../generated/tests/testCaseIncidentGroup';
import { TestCaseResolutionStatus } from '../../../../generated/tests/testCaseResolutionStatus';
import { usePageSizeState } from '../../../../hooks/paging/usePageSizeState';
import { useDomainStore } from '../../../../hooks/useDomainStore';
import { cacheInlinePermissions } from '../../../../hooks/useEntityPermissions/cacheInlinePermissions.utils';
import {
  getListTestCaseIncidentStatus,
  TestCaseIncidentStatusParams,
} from '../../../../rest/incidentManagerAPI';
import { incidentGroupIncidentsQueryKey } from '../../../../rest/queries/incidentGroupsQuery';
import {
  getAdjacentIncidentPage,
  getIncidentGroupIncidentsQuery,
  getIncidentPageCount,
  getNextIncidentPage,
} from './IncidentGroupIncidents.utils';
import { IncidentGroupFilters, IncidentPage } from './IncidentGroups.types';
import { getIncidentGroupKey } from './IncidentGroups.utils';

interface UseIncidentGroupIncidentsProps {
  /** The group whose incidents to list; nothing is fetched without one. */
  group?: TestCaseIncidentGroup;
  /** The filters the group was fetched with, so the list matches its count. */
  filters: IncidentGroupFilters;
}

const NO_INCIDENTS: TestCaseResolutionStatus[] = [];
const NO_PERMISSIONS: Record<string, OperationPermission> = {};

/**
 * One page of incidents, with each row's test case permissions by FQN. A page
 * whose query was dropped meanwhile (a sign-out clears the cache) is not
 * published: its permissions belong to whoever asked.
 */
const readIncidentPage = async (
  params: TestCaseIncidentStatusParams,
  { signal, client }: { signal: AbortSignal; client: QueryClient }
) => {
  const response = await getListTestCaseIncidentStatus({
    ...params,
    includePermissions: true,
  });

  return {
    ...response,
    permissionsByFqn: signal.aborted
      ? NO_PERMISSIONS
      : cacheInlinePermissions(
          ResourceEntity.TEST_CASE,
          response.data.map((incident) => incident.testCaseReference),
          response.entityPermissions,
          client
        ),
  };
};

interface IncidentNavigation {
  scope: string;
  page: IncidentPage;
  endTs: number;
}

const FIRST_PAGE: IncidentPage = { number: 1 };

/**
 * The incidents of one group, a page at a time. Nothing is read without a
 * group.
 *
 * The query identity includes the group and its filters so the drawer can
 * retain rows while advancing within a group.
 */
export const useIncidentGroupIncidents = ({
  group,
  filters,
}: UseIncidentGroupIncidentsProps) => {
  const queryClient = useQueryClient();
  const { activeDomain } = useDomainStore();
  const domain =
    activeDomain === DEFAULT_DOMAIN_VALUE ? undefined : activeDomain;
  const groupKey = group
    ? `${group.groupBy}|${getIncidentGroupKey(group)}`
    : '';
  const [pageSize, setPageSize] = usePageSizeState();
  const scope = JSON.stringify([groupKey, domain, filters, pageSize]);
  const [navigation, setNavigation] = useState<IncidentNavigation>();
  const activeNavigation = navigation?.scope === scope ? navigation : undefined;
  const { page, endTs } = activeNavigation ?? {
    page: FIRST_PAGE,
    endTs: undefined,
  };
  const incidentsQuery = useQuery({
    queryKey: incidentGroupIncidentsQueryKey({
      scope,
      offset: page.offset,
      endTs,
    }),
    // Nothing to read without a group; `skipToken` also keeps a refetch from
    // running one.
    queryFn: group
      ? async ({ signal }) => {
          const upperBound = endTs ?? Date.now();
          const result = await readIncidentPage(
            {
              ...getIncidentGroupIncidentsQuery(
                group,
                filters,
                upperBound,
                domain
              ),
              limit: pageSize,
              offset: page.offset,
            },
            { signal, client: queryClient }
          );

          return { ...result, upperBound };
        }
      : skipToken,
    placeholderData: (previous, previousQuery) =>
      previousQuery?.queryKey[2].scope === scope ? previous : undefined,
  });

  const { refetch } = incidentsQuery;
  const retry = useCallback(() => {
    void refetch();
  }, [refetch]);
  const refresh = useCallback(() => {
    // A status update can land after the time range used by the current cursor.
    setNavigation((current) =>
      current?.scope === scope ? undefined : current
    );
    void queryClient.invalidateQueries({
      queryKey: incidentGroupIncidentsQueryKey({ scope }),
      exact: true,
    });
  }, [queryClient, scope]);

  const {
    data: shown,
    isFetching,
    isError,
    isPlaceholderData,
  } = incidentsQuery;
  const hasError = isError && !isFetching;
  const response = hasError ? undefined : shown;
  const {
    data: incidents = NO_INCIDENTS,
    permissionsByFqn = NO_PERMISSIONS,
    paging,
  } = response ?? {};
  const next = getNextIncidentPage(
    page,
    isPlaceholderData ? undefined : paging
  );

  const handlePageChange = (nextPage: number) => {
    const target = getAdjacentIncidentPage(page, nextPage, next);
    const upperBound = endTs ?? shown?.upperBound;
    if (
      target &&
      upperBound !== undefined &&
      !isFetching &&
      !isPlaceholderData
    ) {
      setNavigation({ scope, page: target, endTs: upperBound });
    }
  };

  return {
    incidents,
    permissionsByFqn,
    paging,
    currentPage: page.number,
    totalPages: getIncidentPageCount(page, pageSize, next, paging),
    pageSize,
    isLoading: isFetching,
    // A retry clears the error while it runs, so the list shows it working.
    isError: hasError,
    handlePageChange,
    handlePageSizeChange: setPageSize,
    retry,
    refresh,
  };
};
