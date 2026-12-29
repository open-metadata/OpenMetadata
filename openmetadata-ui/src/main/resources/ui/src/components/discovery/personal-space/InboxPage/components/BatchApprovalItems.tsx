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
  Alert,
  Badge,
  Box,
  Button,
  ButtonGroup,
  ButtonGroupItem,
  Table,
  TableCard,
  Typography,
} from '@openmetadata/ui-core-components';
import React, { useCallback, useEffect, useMemo, useState } from 'react';
import type { Selection } from 'react-aria-components';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { EntityType } from '../../../../../enums/entity.enum';
import { BatchItemDecision } from '../../../../../generated/api/tasks/decideBatchItems';
import { BatchApprovalItem } from '../../../../../generated/entity/tasks/batchApprovalItem';
import { Task } from '../../../../../generated/entity/tasks/task';
import { useAuth } from '../../../../../hooks/authHooks';
import { useApplicationStore } from '../../../../../hooks/useApplicationStore';
import { getEntityLinkFromType } from '../../../../../utils/EntityLinkUtils';
import { getEntityName } from '../../../../../utils/EntityNameUtils';
import NextPrevious from '../../../../common/NextPrevious/NextPrevious';
import { PagingHandlerParams } from '../../../../common/NextPrevious/NextPrevious.interface';
import Searchbar from '../../../../common/SearchBarComponent/SearchBar.component';
import {
  BatchDecisionScope,
  buildDecideBatchItemsBody,
  canDecideRemaining,
  getBatchApprovalStatTiles,
  getBatchDecisionCopy,
  getCompactNames,
  getDecidableItemIds,
  getLastPage,
  getSelectedItemIds,
  isBatchOpenForDecisions,
  isTaskAssignee,
} from '../batchApproval.utils';
import { formatEntityType } from '../taskList.utils';
import { useBatchApprovalItems } from '../useBatchApprovalItems';
import { useCurrentUserIds } from '../useCurrentUserIds';
import {
  BatchApprovalColumnId,
  BatchApprovalStatusFilter,
  BATCH_APPROVAL_COLUMNS,
  BATCH_APPROVAL_INLINE_NAMES,
  BATCH_APPROVAL_PAGE_SIZE,
  BATCH_APPROVAL_STATUS_BADGE,
  BATCH_APPROVAL_STATUS_FILTERS,
} from './BatchApprovalItems.constants';
import TaskActionCommentModal, {
  TaskActionValues,
} from './TaskActionCommentModal';
import { TaskStatTileGrid } from './TaskStatTiles';

export interface BatchApprovalItemsProps {
  task: Task;
  /**
   * The viewer may resolve the task (ResolveTask, and an assignee where the
   * workflow decides by assignee) and the task is open. Without it the items
   * read only.
   */
  canDecide: boolean;
  /** Fired once no item is left pending, so the task itself can be re-read. */
  onAllDecided?: () => void;
}

interface PendingDecision {
  decision: BatchItemDecision;
  scope: BatchDecisionScope;
}

/**
 * The items of a batch approval task: counts, a filterable page of items, and
 * approve / reject for the selected items or for every pending one at once.
 * While the run is still adding items they read only: the server refuses
 * decisions until it has added all of them.
 */
const BatchApprovalItems: React.FC<BatchApprovalItemsProps> = ({
  task,
  canDecide,
  onAllDecided,
}) => {
  const { t } = useTranslation();
  const { isAdminUser } = useAuth();
  const { currentUser } = useApplicationStore();
  const currentUserIds = useCurrentUserIds();
  const [status, setStatus] = useState<BatchApprovalStatusFilter>(
    BATCH_APPROVAL_STATUS_FILTERS[0].id
  );
  const [search, setSearch] = useState('');
  const [page, setPage] = useState(1);
  const [selectedIds, setSelectedIds] = useState<Set<string>>(new Set());
  const [pendingDecision, setPendingDecision] = useState<PendingDecision>();
  const [isDeciding, setIsDeciding] = useState(false);

  const { summary, isSummaryLoading, items, total, isItemsLoading, decide } =
    useBatchApprovalItems(task.id, { status, search, page });

  const canAct = isBatchOpenForDecisions(canDecide, summary);
  const viewer = useMemo(
    () => ({
      name: currentUser?.name,
      isAdmin: Boolean(isAdminUser),
      isAssignee: isTaskAssignee(task, currentUserIds),
    }),
    [currentUser?.name, isAdminUser, task, currentUserIds]
  );
  const decidableIds = useMemo(
    () => getDecidableItemIds(items, viewer, canAct),
    [items, viewer, canAct]
  );
  const disabledKeys = useMemo(() => {
    const decidable = new Set(decidableIds);

    return items.filter(({ id }) => !decidable.has(id)).map(({ id }) => id);
  }, [items, decidableIds]);

  // Deciding every item of the last pending page leaves it empty; step back to
  // the page that now ends the list.
  useEffect(() => {
    const lastPage = getLastPage(total ?? 0, BATCH_APPROVAL_PAGE_SIZE);
    if (total !== undefined && page > lastPage) {
      setPage(lastPage);
    }
  }, [total, page]);

  const resetView = useCallback(() => {
    setPage(1);
    setSelectedIds(new Set());
  }, []);

  const handleStatusChange = useCallback(
    (keys: Selection) => {
      const [next] = keys === 'all' ? [] : [...keys];
      if (next) {
        setStatus(next as BatchApprovalStatusFilter);
        resetView();
      }
    },
    [resetView]
  );

  const handleSearch = useCallback(
    (text: string) => {
      setSearch(text.trim());
      resetView();
    },
    [resetView]
  );

  const handlePageChange = useCallback(
    ({ currentPage }: PagingHandlerParams) => {
      setPage(currentPage);
      setSelectedIds(new Set());
    },
    []
  );

  const handleSelectionChange = useCallback(
    (selection: Selection) =>
      setSelectedIds(getSelectedItemIds(selection, decidableIds)),
    [decidableIds]
  );

  const handleDecide = useCallback(
    async ({ comment }: TaskActionValues) => {
      if (!pendingDecision) {
        return;
      }
      setIsDeciding(true);
      const updated = await decide(
        buildDecideBatchItemsBody(
          pendingDecision.decision,
          pendingDecision.scope,
          [...selectedIds],
          comment
        )
      );
      setIsDeciding(false);
      setPendingDecision(undefined);
      if (updated) {
        setSelectedIds(new Set());
      }
      if (updated?.pending === 0 && !updated.collecting) {
        onAllDecided?.();
      }
    },
    [decide, pendingDecision, selectedIds, onAllDecided]
  );

  const renderNames = (names?: string[]) => {
    const { shown, extra } = getCompactNames(
      names,
      BATCH_APPROVAL_INLINE_NAMES
    );

    return (
      <Box align="center" gap={1}>
        <Typography size="text-sm">{shown.join(', ')}</Typography>
        {extra > 0 && (
          <Badge
            color="gray"
            size="sm"
            tooltip={(names ?? [])
              .slice(BATCH_APPROVAL_INLINE_NAMES)
              .join(', ')}
            type="color">
            {t('label.plus-count', { count: extra })}
          </Badge>
        )}
      </Box>
    );
  };

  const renderCell = (
    item: BatchApprovalItem,
    column: BatchApprovalColumnId
  ) => {
    const statusBadge = BATCH_APPROVAL_STATUS_BADGE[item.status];
    const cells: Record<BatchApprovalColumnId, React.ReactNode> = {
      entity: (
        <Link
          data-testid={`batch-item-link-${item.id}`}
          to={getEntityLinkFromType(
            item.entity.fullyQualifiedName ?? '',
            item.entity.type as EntityType
          )}>
          {getEntityName(item.entity)}
        </Link>
      ),
      type: (
        <Typography size="text-sm">
          {formatEntityType(item.entity.type)}
        </Typography>
      ),
      status: (
        <Badge color={statusBadge.color} size="sm" type="color">
          {t(statusBadge.labelKey)}
        </Badge>
      ),
      approvers: renderNames(item.approvers),
      approvals: renderNames(item.approvals),
      rejections: renderNames(item.rejections),
    };

    return cells[column];
  };

  const renderEmptyState = () => (
    <Box
      className="tw:py-8"
      data-testid="batch-approval-empty"
      justify="center">
      <Typography color="secondary" size="text-sm">
        {t(isItemsLoading ? 'label.loading' : 'message.no-data-available')}
      </Typography>
    </Box>
  );

  const renderDecisionModal = () => {
    const copy = pendingDecision
      ? getBatchDecisionCopy(
          pendingDecision.decision,
          pendingDecision.scope,
          { selected: selectedIds.size },
          t
        )
      : undefined;

    return (
      <TaskActionCommentModal
        actionLabel={copy?.actionLabel ?? ''}
        isLoading={isDeciding}
        open={copy !== undefined}
        subtitle={
          <Typography color="secondary" size="text-sm">
            {copy?.subtitle}
          </Typography>
        }
        title={copy?.title ?? ''}
        onCancel={() => setPendingDecision(undefined)}
        onConfirm={handleDecide}
      />
    );
  };

  const canRemaining = canDecideRemaining(
    summary?.pending ?? 0,
    decidableIds.length,
    viewer
  );
  const columns = BATCH_APPROVAL_COLUMNS.map((column) => ({
    id: column.id,
    label: t(column.labelKey),
  }));

  return (
    <Box data-testid="batch-approval-items" direction="col" gap={4}>
      {summary?.collecting && (
        <Alert
          data-testid="batch-approval-collecting"
          title={t('message.batch-approval-collecting')}
          variant="brand"
        />
      )}

      <TableCard.Root size="sm">
        <TaskStatTileGrid
          isLoading={isSummaryLoading}
          testIdPrefix="batch-approval-stat"
          tiles={summary ? getBatchApprovalStatTiles(summary, t) : []}
        />
        <TableCard.Header
          contentTrailing={
            <Box align="center" gap={3} wrap="wrap">
              <ButtonGroup
                disallowEmptySelection
                aria-label={t('label.status')}
                data-testid="batch-approval-status-filter"
                selectedKeys={[status]}
                size="sm"
                onSelectionChange={handleStatusChange}>
                {BATCH_APPROVAL_STATUS_FILTERS.map((filter) => (
                  <ButtonGroupItem id={filter.id} key={filter.id}>
                    {t(filter.labelKey)}
                  </ButtonGroupItem>
                ))}
              </ButtonGroup>
              <Searchbar
                removeMargin
                placeholder={t('label.search-entity', {
                  entity: t('label.asset-plural'),
                })}
                searchBarDataTestId="batch-approval-search"
                searchValue={search}
                typingInterval={400}
                onSearch={handleSearch}
              />
            </Box>
          }
          title={t('label.batch-approval')}
        />

        {canAct && (
          <Box
            align="center"
            className="tw:px-4 tw:py-3"
            data-testid="batch-approval-toolbar"
            gap={2}
            justify="between"
            wrap="wrap">
            <Box align="center" gap={2}>
              <Typography data-testid="batch-approval-selected" size="text-sm">
                {t('label.n-selected-lowercase', { count: selectedIds.size })}
              </Typography>
              <Button
                color="secondary"
                data-testid="batch-approval-approve-selected"
                isDisabled={selectedIds.size === 0}
                size="sm"
                onPress={() =>
                  setPendingDecision({
                    decision: BatchItemDecision.Approve,
                    scope: 'selected',
                  })
                }>
                {t('label.approve')}
              </Button>
              <Button
                color="secondary"
                data-testid="batch-approval-reject-selected"
                isDisabled={selectedIds.size === 0}
                size="sm"
                onPress={() =>
                  setPendingDecision({
                    decision: BatchItemDecision.Reject,
                    scope: 'selected',
                  })
                }>
                {t('label.reject')}
              </Button>
            </Box>
            <Box align="center" gap={2}>
              <Button
                color="secondary"
                data-testid="batch-approval-approve-remaining"
                isDisabled={!canRemaining}
                size="sm"
                onPress={() =>
                  setPendingDecision({
                    decision: BatchItemDecision.Approve,
                    scope: 'remaining',
                  })
                }>
                {t('label.approve-remaining')}
              </Button>
              <Button
                color="secondary-destructive"
                data-testid="batch-approval-reject-remaining"
                isDisabled={!canRemaining}
                size="sm"
                onPress={() =>
                  setPendingDecision({
                    decision: BatchItemDecision.Reject,
                    scope: 'remaining',
                  })
                }>
                {t('label.reject-remaining')}
              </Button>
            </Box>
          </Box>
        )}

        <Table
          aria-label={t('label.batch-approval')}
          data-testid="batch-approval-table"
          disabledKeys={disabledKeys}
          selectedKeys={selectedIds}
          selectionBehavior="toggle"
          selectionMode={canAct ? 'multiple' : 'none'}
          onSelectionChange={handleSelectionChange}>
          <Table.Header columns={columns}>
            {(column) => (
              <Table.Head
                id={column.id}
                isRowHeader={column.id === 'entity'}
                key={column.id}
                label={column.label}
              />
            )}
          </Table.Header>
          <Table.Body items={items} renderEmptyState={renderEmptyState}>
            {(item) => (
              <Table.Row
                columns={columns}
                data-testid={`batch-item-${item.id}`}
                id={item.id}
                key={item.id}>
                {(column) => (
                  <Table.Cell key={column.id}>
                    {renderCell(item, column.id)}
                  </Table.Cell>
                )}
              </Table.Row>
            )}
          </Table.Body>
        </Table>
      </TableCard.Root>

      {(total ?? 0) > BATCH_APPROVAL_PAGE_SIZE && (
        <NextPrevious
          isNumberBased
          currentPage={page}
          isLoading={isItemsLoading}
          pageSize={BATCH_APPROVAL_PAGE_SIZE}
          paging={{ total: total ?? 0 }}
          pagingHandler={handlePageChange}
        />
      )}

      {renderDecisionModal()}
    </Box>
  );
};

export default BatchApprovalItems;
