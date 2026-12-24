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
import { useCallback, useMemo, useState } from 'react';
import { useShallow } from 'zustand/react/shallow';
import type { LineageQuery } from '../../../generated/api/lineage/lineageQuery';
import { usePaging } from '../../../hooks/paging/usePaging';
import { useLineageStore } from '../../../hooks/useLineageStore';
import type { LineageNodeType } from '../../../interface/lineage.interface';
import { lineageImpactQuery } from '../../../rest/queries/lineageQuery';
import { getEntityChildrenAndLabel } from '../../../utils/EntityLineageNodeUtils';
import {
  ImpactView,
  type ImpactAnalysisProps,
  type ImpactAnswer,
} from './ImpactAnalysis.types';
import {
  getColumnOptions,
  getImpactFilter,
  getImpactQuery,
  MAX_ASSETS_IN_GRAPH,
} from './ImpactAnalysis.utils';
import { useImpactOptions } from './useImpactOptions';

/** The options, the question they make and the page of the answer on screen. */
export const useImpactAnalysis = ({
  entity,
  entityType,
}: ImpactAnalysisProps) => {
  const { options, changeOptions } = useImpactOptions();
  const [search, setSearch] = useState('');
  const { quickFilters, timeFilter } = useLineageStore(
    useShallow((s) => ({
      quickFilters: s.selectedQuickFilters,
      timeFilter: s.timeFilter,
    }))
  );
  const { currentPage, pageSize, handlePageChange, handlePageSizeChange } =
    usePaging();
  const columnOptions = useMemo(
    () =>
      getColumnOptions(
        getEntityChildrenAndLabel({
          ...entity,
          entityType,
        } as LineageNodeType).children
      ),
    [entity, entityType]
  );
  const query = useMemo<LineageQuery>(
    () =>
      getImpactQuery(options, {
        root: { type: entityType, id: entity.id },
        allColumns: columnOptions.map(({ value }) => value),
        filter: getImpactFilter(options, {
          quickFilters: quickFilters ?? [],
          search,
        }),
        search,
        seenFrom: timeFilter?.startTime,
        seenTo: timeFilter?.endTime,
      }),
    [
      options,
      entity.id,
      entityType,
      columnOptions,
      quickFilters,
      search,
      timeFilter,
    ]
  );
  const isGraph = options.view === ImpactView.Graph;
  const answer = useQuery({
    ...lineageImpactQuery({
      ...query,
      includeEdges: isGraph,
      offset: isGraph ? 0 : (currentPage - 1) * pageSize,
      limit: isGraph ? MAX_ASSETS_IN_GRAPH : pageSize,
    }),
    placeholderData: keepPreviousData,
  });
  const resetPage = useCallback(() => handlePageChange(1), [handlePageChange]);
  const handleSearch = useCallback(
    (value: string) => {
      resetPage();
      setSearch(value);
    },
    [resetPage]
  );

  return {
    options,
    query,
    search,
    columnOptions,
    answer: answer.data as ImpactAnswer | undefined,
    error: answer.error,
    isLoading: answer.isFetching,
    paging: { currentPage, pageSize, handlePageChange, handlePageSizeChange },
    onOptionsChange: changeOptions,
    onSearch: handleSearch,
    onPageReset: resetPage,
  };
};
