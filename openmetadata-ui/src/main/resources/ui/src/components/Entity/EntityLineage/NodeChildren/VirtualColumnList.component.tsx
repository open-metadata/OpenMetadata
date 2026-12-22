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
import { ButtonUtility } from '@openmetadata/ui-core-components';
import { ChevronDown, ChevronUp } from '@openmetadata/ui-core-components/icons';
import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { LINEAGE_CHILD_ITEMS_PER_PAGE } from '../../../../constants/Lineage.constants';
import { LineageDirection } from '../../../../generated/api/lineage/lineageDirection';
import { TestSummary } from '../../../../generated/tests/testCase';
import { useLineageStore } from '../../../../hooks/useLineageStore';
import {
  EntityChildren,
  EntityChildrenItem,
} from '../../../../interface/lineage.interface';
import EntityLink from '../../../../utils/EntityLink';
import { getParentPathFromFQN } from '../../../../utils/FqnUtils';
import { ColumnContent } from '../CustomNode.utils';

export interface VirtualColumnListProps {
  flatItems: EntityChildren;
  isLoading: boolean;
  nodeId?: string;
  entityFqn?: string;
  /**
   * Search and the lineage filter drop parent rows, so nested columns are
   * shown flat with their path inside the entity (`Orders.customer_id`).
   */
  showChildPath?: boolean;
  onColumnHover?: (columnFqn?: string) => void;
  onColumnSelect?: (columnFqn?: string) => void;
  onColumnLineageEdit?: (
    columnFqn: string,
    direction: LineageDirection,
    triggerRef: React.RefObject<HTMLElement>
  ) => void;
  showDataObservabilitySummary: boolean;
  summary?: TestSummary;
  pageSize?: number;
}

const VirtualColumnList = ({
  flatItems,
  isLoading,
  nodeId,
  entityFqn,
  showChildPath = false,
  onColumnHover,
  onColumnSelect,
  onColumnLineageEdit,
  showDataObservabilitySummary,
  summary,
  pageSize = LINEAGE_CHILD_ITEMS_PER_PAGE,
}: VirtualColumnListProps) => {
  const { updateColumnsInCurrentPages, selectedColumn, tracedColumns } =
    useLineageStore();
  const [offset, setOffset] = useState(0);
  const prevColumnFqnsRef = React.useRef<string>('');

  // Reset window to top when flatItems changes (filter/search)
  useEffect(() => {
    setOffset(0);
  }, [flatItems]);

  const endIndex = Math.min(flatItems.length - 1, offset + pageSize - 1);

  const visibleFlatItems = useMemo(
    () => flatItems.slice(offset, endIndex + 1),
    [flatItems, offset, endIndex]
  );

  const outsideFlatItems = useMemo(() => {
    if (tracedColumns.size === 0) {
      return [];
    }

    return [
      ...flatItems.slice(0, offset),
      ...flatItems.slice(endIndex + 1),
    ].filter((fi) => tracedColumns.has(fi.fullyQualifiedName ?? ''));
  }, [flatItems, offset, endIndex, tracedColumns]);

  // Keep edge renderer in sync with the visible window
  useEffect(() => {
    if (!nodeId) {
      return;
    }

    const columnFqns = [...visibleFlatItems, ...outsideFlatItems].map(
      (fi) => fi.fullyQualifiedName ?? ''
    );

    const columnFqnsKey = columnFqns.join(',');

    if (prevColumnFqnsRef.current !== columnFqnsKey) {
      prevColumnFqnsRef.current = columnFqnsKey;
      updateColumnsInCurrentPages(nodeId, columnFqns);
    }

    return () => {
      // clear columns hence edges will be discarded
      updateColumnsInCurrentPages(nodeId, []);
      prevColumnFqnsRef.current = '';
    };
  }, [visibleFlatItems, nodeId, outsideFlatItems, updateColumnsInCurrentPages]);
  const canScrollUp = offset > 0;
  const canScrollDown = endIndex < flatItems.length - 1;

  const handleUp = useCallback(
    (e: React.MouseEvent<HTMLButtonElement>) => {
      e.stopPropagation();
      setOffset((prev) => Math.max(0, prev - pageSize));
    },
    [pageSize]
  );

  const handleDown = useCallback(
    (e: React.MouseEvent<HTMLButtonElement>) => {
      e.stopPropagation();
      setOffset((prev) =>
        Math.min(flatItems.length - pageSize, prev + pageSize)
      );
    },
    [flatItems.length, pageSize]
  );

  const getColumnSummary = useCallback(
    (column: EntityChildrenItem) =>
      summary?.columnTestSummary?.find(
        (data) =>
          EntityLink.getEntityColumnFqn(data.entityLink ?? '') ===
          column.fullyQualifiedName
      ),
    [summary]
  );

  const renderFlatItem = useCallback(
    (column: EntityChildrenItem, className: string) => {
      const { depth = 0 } = 'depth' in column ? column : {};
      const columnSummary = getColumnSummary(column);
      const parentPath = showChildPath
        ? getParentPathFromFQN(column.fullyQualifiedName ?? '', entityFqn)
        : undefined;

      return (
        <ColumnContent
          className={className}
          column={column}
          depth={showChildPath ? 0 : depth}
          isLoading={isLoading}
          key={column.fullyQualifiedName}
          parentPath={parentPath}
          showDataObservabilitySummary={showDataObservabilitySummary}
          summary={columnSummary}
          onColumnHover={onColumnHover}
          onColumnLineageEdit={onColumnLineageEdit}
          onColumnSelect={onColumnSelect}
        />
      );
    },
    // selectedColumn triggers re-render when column selection changes
    [
      entityFqn,
      getColumnSummary,
      isLoading,
      showChildPath,
      onColumnHover,
      onColumnLineageEdit,
      onColumnSelect,
      showDataObservabilitySummary,
      selectedColumn,
    ]
  );

  if (flatItems.length === 0) {
    return null;
  }

  const needsNavigation = flatItems.length > pageSize;

  return (
    <>
      {needsNavigation && (
        <div className="tw:flex tw:items-center tw:justify-center">
          <ButtonUtility
            data-testid="column-scroll-up"
            icon={ChevronUp}
            isDisabled={!canScrollUp}
            size="xs"
            onClick={handleUp}
          />
        </div>
      )}

      <div className="inside-current-page-items">
        {visibleFlatItems.map((fi) =>
          renderFlatItem(fi, 'inside-current-page-item')
        )}
      </div>

      <div className="outside-current-page-items">
        {outsideFlatItems.map((fi) =>
          renderFlatItem(fi, 'outside-current-page-item')
        )}
      </div>

      {needsNavigation && (
        <div className="tw:flex tw:items-center tw:justify-center">
          <ButtonUtility
            data-testid="column-scroll-down"
            icon={ChevronDown}
            isDisabled={!canScrollDown}
            size="xs"
            onClick={handleDown}
          />
        </div>
      )}
    </>
  );
};

export default VirtualColumnList;
