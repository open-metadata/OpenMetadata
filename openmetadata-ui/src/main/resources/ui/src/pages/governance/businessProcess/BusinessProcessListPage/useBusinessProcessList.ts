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
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useMemo } from 'react';
import { afterClosingSave } from '../../../../components/governance/businessProcess/ProcessDesigner/useDraftAutosave';
import { MAX_RESULT_HITS } from '../../../../constants/explore.constants';
import { SearchIndex } from '../../../../enums/search.enum';
import { searchQuery } from '../../../../rest/searchAPI';
import {
  buildListQueryFilter,
  BusinessProcessTab,
  BUSINESS_PROCESS_TABS,
  LIST_SORT,
} from './BusinessProcessListPage.utils';

export const BUSINESS_PROCESS_LIST_KEY = 'business-process-list';

interface ListQuery {
  tab: BusinessProcessTab;
  text: string;
  page: number;
  pageSize: number;
}

const listView = (isError: boolean, isEmpty: boolean) => {
  if (isError) {
    return 'error';
  }

  return isEmpty ? 'empty' : 'rows';
};

/** The page of rows for the tab and search, and the size of each tab over the whole library. */
export const useBusinessProcessList = ({
  tab,
  text,
  page,
  pageSize,
}: ListQuery) => {
  const rowsQuery = useQuery({
    queryKey: [BUSINESS_PROCESS_LIST_KEY, 'rows', tab, text, page, pageSize],
    queryFn: async () => {
      await afterClosingSave();

      return searchQuery({
        searchIndex: SearchIndex.BUSINESS_PROCESS,
        queryFilter: buildListQueryFilter(tab, text),
        pageNumber: page,
        pageSize,
        trackTotalHits: true,
        ...LIST_SORT,
      });
    },
    placeholderData: keepPreviousData,
  });

  const countsQuery = useQuery({
    queryKey: [BUSINESS_PROCESS_LIST_KEY, 'counts'],
    queryFn: async () => {
      await afterClosingSave();
      const totals = await Promise.all(
        BUSINESS_PROCESS_TABS.map((each) =>
          searchQuery({
            searchIndex: SearchIndex.BUSINESS_PROCESS,
            queryFilter: buildListQueryFilter(each, ''),
            pageNumber: 1,
            pageSize: 1,
            trackTotalHits: true,
          }).then((response) => response.hits.total.value)
        )
      );

      return Object.fromEntries(
        BUSINESS_PROCESS_TABS.map((each, i) => [each, totals[i]])
      ) as Record<BusinessProcessTab, number>;
    },
    placeholderData: keepPreviousData,
  });

  const rows = useMemo(
    () => rowsQuery.data?.hits.hits.map(({ _source }) => _source) ?? [],
    [rowsQuery.data]
  );

  const total = rowsQuery.data?.hits.total.value ?? 0;
  const hasNoRows =
    !rowsQuery.isLoading &&
    !rowsQuery.isPlaceholderData &&
    !rowsQuery.isError &&
    !rows.length;
  // Another user's delete, or the user's own delete of the last page's only row, leaves `page`
  // beyond the rows: that is not an empty list, so step back to a page that has some. A failed
  // read has no rows either, but it says nothing about the page, so it is never "past the end".
  const isPastEnd = hasNoRows && page > 1;

  return {
    rows,
    total,
    // search serves no row past its result window, so the pager ends at the last page inside it
    pagedTotal: Math.min(
      total,
      Math.floor(MAX_RESULT_HITS / pageSize) * pageSize
    ),
    view: listView(rowsQuery.isError, hasNoRows && !isPastEnd),
    stepBackTo: isPastEnd
      ? Math.min(page - 1, Math.max(1, Math.ceil(total / pageSize)))
      : undefined,
    counts: countsQuery.data,
    libraryTotal: countsQuery.data?.[BusinessProcessTab.ALL] ?? total,
    isLoading: rowsQuery.isLoading,
    refresh: async () => {
      await Promise.all([rowsQuery.refetch(), countsQuery.refetch()]);
    },
  };
};
