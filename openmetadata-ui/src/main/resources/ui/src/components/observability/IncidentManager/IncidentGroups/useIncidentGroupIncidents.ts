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
import { useCallback, useEffect, useRef } from 'react';
import { DEFAULT_DOMAIN_VALUE } from '../../../../constants/constants';
import { OperationPermission } from '../../../../context/PermissionProvider/PermissionProvider.interface';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { TestCaseIncidentGroup } from '../../../../generated/tests/testCaseIncidentGroup';
import { TestCaseResolutionStatus } from '../../../../generated/tests/testCaseResolutionStatus';
import { useDomainStore } from '../../../../hooks/useDomainStore';
import { cacheInlinePermissions } from '../../../../hooks/useEntityPermissions/cacheInlinePermissions.utils';
import {
  getListTestCaseIncidentStatus,
  TestCaseIncidentStatusParams,
} from '../../../../rest/incidentManagerAPI';
import { incidentGroupIncidentsQueryKey } from '../../../../rest/queries/incidentGroupsQuery';
import { getIncidentGroupIncidentsQuery } from './IncidentGroupIncidents.utils';
import { IncidentGroupFilters } from './IncidentGroups.types';
import {
  getIncidentGroupKey,
  getPageAfterEmptyRead,
} from './IncidentGroups.utils';
import { useIncidentPaging } from './useIncidentPaging';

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

/**
 * The incidents of one group, a page at a time. Nothing is read without a
 * group.
 *
 * Rows are kept with the group they were read for: the drawer outlives each
 * preview, and another group's rows must not sit under this one's header while
 * it loads. The read is keyed on the group's identity rather than its object,
 * which a re-read of the groups replaces without changing the group.
 */
export const useIncidentGroupIncidents = ({
  group,
  filters,
}: UseIncidentGroupIncidentsProps) => {
  const { activeDomain } = useDomainStore();
  const domain =
    activeDomain === DEFAULT_DOMAIN_VALUE ? undefined : activeDomain;
  const groupKey = group
    ? `${group.groupBy}|${getIncidentGroupKey(group)}`
    : '';
  const { currentPage, pageSize, setPageSize, goToPage } = useIncidentPaging(
    `${groupKey}|${domain}|${JSON.stringify(filters)}`
  );
  // The group object changes with every re-read of the groups; the read is
  // keyed on its identity, and takes the latest object when it runs.
  const groupRef = useRef(group);
  groupRef.current = group;

  const queryClient = useQueryClient();
  const incidentsQuery = useQuery({
    queryKey: incidentGroupIncidentsQueryKey({
      groupKey,
      filters,
      domain,
      page: currentPage,
      limit: pageSize,
    }),
    // Nothing to read without a group; `skipToken` also keeps a refetch from
    // running one.
    queryFn: group
      ? ({ signal }) =>
          readIncidentPage(
            {
              ...getIncidentGroupIncidentsQuery(
                groupRef.current ?? group,
                filters,
                Date.now(),
                domain
              ),
              limit: pageSize,
              page: currentPage,
            },
            { signal, client: queryClient }
          )
      : skipToken,
    placeholderData: (previous, previousQuery) =>
      previousQuery?.queryKey[2].groupKey === groupKey ? previous : undefined,
  });

  // Resolving the last incidents on a page leaves it past the end.
  const pageAfterEmptyRead =
    incidentsQuery.data && !incidentsQuery.isPlaceholderData
      ? getPageAfterEmptyRead(
          incidentsQuery.data.data.length,
          currentPage,
          pageSize,
          incidentsQuery.data.paging.total
        )
      : undefined;
  useEffect(() => {
    if (pageAfterEmptyRead !== undefined) {
      goToPage(pageAfterEmptyRead);
    }
  }, [pageAfterEmptyRead, goToPage]);

  const { refetch } = incidentsQuery;
  const refresh = useCallback(() => {
    refetch();
  }, [refetch]);

  const {
    data: incidents = NO_INCIDENTS,
    // Each row's test case permissions came in the same response as the rows.
    permissionsByFqn = NO_PERMISSIONS,
    paging,
  } = (incidentsQuery.isError && !incidentsQuery.isFetching
    ? undefined
    : incidentsQuery.data) ?? {};

  return {
    incidents,
    permissionsByFqn,
    paging,
    currentPage,
    pageSize,
    isLoading: incidentsQuery.isFetching,
    // A retry clears the error while it runs, so the list shows it working.
    isError: incidentsQuery.isError && !incidentsQuery.isFetching,
    handlePageChange: goToPage,
    handlePageSizeChange: setPageSize,
    refresh,
  };
};
