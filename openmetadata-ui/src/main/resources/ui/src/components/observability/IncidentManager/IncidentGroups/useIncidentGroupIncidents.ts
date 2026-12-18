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

import { skipToken, useQuery } from '@tanstack/react-query';
import { useCallback, useState } from 'react';
import { DEFAULT_DOMAIN_VALUE } from '../../../../constants/constants';
import { TestCaseIncidentGroup } from '../../../../generated/tests/testCaseIncidentGroup';
import { TestCaseResolutionStatus } from '../../../../generated/tests/testCaseResolutionStatus';
import { Paging } from '../../../../generated/type/paging';
import { usePageSizeState } from '../../../../hooks/paging/usePageSizeState';
import { useDomainStore } from '../../../../hooks/useDomainStore';
import {
  getListTestCaseIncidentStatus,
  IncidentCursor,
} from '../../../../rest/incidentManagerAPI';
import { incidentGroupIncidentsQueryKey } from '../../../../rest/queries/incidentGroupsQuery';
import { computeTotalPages } from '../../../../utils/PaginationUtils';
import { getIncidentGroupIncidentsQuery } from './IncidentGroupIncidents.utils';
import { IncidentGroupFilters } from './IncidentGroups.types';
import { getIncidentGroupKey } from './IncidentGroups.utils';

interface UseIncidentGroupIncidentsProps {
  /** The group whose incidents to list; nothing is fetched without one. */
  group?: TestCaseIncidentGroup;
  /** The filters the group was fetched with, so the list matches its count. */
  filters: IncidentGroupFilters;
}

const NO_INCIDENTS: TestCaseResolutionStatus[] = [];

interface IncidentPage {
  number: number;
  offset?: IncidentCursor;
  previous?: IncidentPage;
}

interface IncidentNavigation {
  scope: string;
  page: IncidentPage;
  endTs: number;
}

const FIRST_PAGE: IncidentPage = { number: 1 };

const getNextPage = (
  page: IncidentPage,
  paging?: Paging
): IncidentPage | undefined => {
  const after = paging?.after;

  return after && after !== page.offset
    ? { number: page.number + 1, offset: after, previous: page }
    : undefined;
};

const getTotalPages = (
  page: IncidentPage,
  pageSize: number,
  next?: IncidentPage,
  paging?: Paging
) =>
  next
    ? Math.max(next.number, computeTotalPages(pageSize, paging?.total ?? 0))
    : page.number;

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
      ? async () => {
          // A cursor continues the same time range, even if the group has been refreshed.
          const upperBound = endTs ?? Date.now();
          const result = await getListTestCaseIncidentStatus({
            ...getIncidentGroupIncidentsQuery(
              group,
              filters,
              upperBound,
              domain
            ),
            limit: pageSize,
            offset: page.offset,
          });

          return { ...result, upperBound };
        }
      : skipToken,
    placeholderData: (previous, previousQuery) =>
      previousQuery?.queryKey[2].scope === scope ? previous : undefined,
  });

  const { refetch } = incidentsQuery;
  const refresh = useCallback(() => {
    void refetch().then(({ data }) => {
      const previous = page.previous;
      if (previous && data && data.data.length === 0 && !data.paging.after) {
        setNavigation((current) =>
          current?.scope === scope && current.page === page
            ? { ...current, page: previous }
            : current
        );
      }
    });
  }, [page, refetch, scope]);

  const {
    data: shown,
    isFetching,
    isError,
    isPlaceholderData,
  } = incidentsQuery;
  const hasError = isError && !isFetching;
  const response = hasError ? undefined : shown;
  const paging = response?.paging;
  const next = getNextPage(page, isPlaceholderData ? undefined : paging);

  const handlePageChange = (nextPage: number) => {
    const target = nextPage < page.number ? page.previous : next;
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
    incidents: response?.data ?? NO_INCIDENTS,
    paging,
    currentPage: page.number,
    totalPages: getTotalPages(page, pageSize, next, paging),
    pageSize,
    isLoading: isFetching,
    // A retry clears the error while it runs, so the list shows it working.
    isError: hasError,
    handlePageChange,
    handlePageSizeChange: setPageSize,
    refresh,
  };
};
