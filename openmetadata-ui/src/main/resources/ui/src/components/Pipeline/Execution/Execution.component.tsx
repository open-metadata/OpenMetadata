/*
 *  Copyright 2022 Collate.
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
  Box,
  Button,
  ButtonGroup,
  ButtonGroupItem,
  Dropdown,
  Grid,
  selectedTriggerClassName,
} from '@openmetadata/ui-core-components';
import { WeeklyEmailPreferences } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { has, map } from 'lodash';
import { Key, useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { INITIAL_PAGING_VALUE } from '../../../constants/constants';
import {
  ALL_EXECUTIONS_KEY,
  EXECUTION_FILTER_RANGE,
  MenuOptions,
} from '../../../constants/execution.constants';
import { PIPELINE_EXECUTION_TABS } from '../../../constants/pipeline.constants';
import {
  SEGMENT_TOGGLE_GROUP_CLASS,
  SEGMENT_TOGGLE_ITEM_CLASS,
} from '../../../constants/SegmentToggle.constants';
import { PipelineStatus, Task } from '../../../generated/entity/data/pipeline';
import { usePaging } from '../../../hooks/paging/usePaging';
import { useTableFilters } from '../../../hooks/useTableFilters';
import {
  getAllPipelineStatuses,
  getPipelineStatus,
} from '../../../rest/pipelineAPI';
import { getLayoutGutter } from '../../../utils/common/layout.utils';
import {
  getCurrentMillis,
  getEpochMillisForPastDays,
} from '../../../utils/date-time/DateTimeUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import DateRangeFilter from '../../common/DateRangeFilter/DateRangeFilter';
import { PagingHandlerParams } from '../../common/NextPrevious/NextPrevious.interface';
import ListView from './ListView/ListViewTab.component';
import TreeViewTab from './TreeView/TreeViewTab.component';

interface ExecutionProps {
  pipelineFQN: string;
  tasks: Task[];
}

const EXECUTION_URL_FILTERS: {
  search: string | null;
  taskStatus: string | null;
} = {
  search: null,
  taskStatus: null,
};

const ExecutionsTab = ({ pipelineFQN, tasks }: ExecutionProps) => {
  const { t } = useTranslation();
  const [view, setView] = useState(PIPELINE_EXECUTION_TABS.LIST_VIEW);
  const [executions, setExecutions] = useState<Array<PipelineStatus>>();
  const [datesSelected, setDatesSelected] = useState<boolean>(false);
  const [startTime, setStartTime] = useState(() =>
    getEpochMillisForPastDays(EXECUTION_FILTER_RANGE.last365days.days)
  );
  const [endTime, setEndTime] = useState(() => getCurrentMillis());
  const { filters, setFilters } = useTableFilters(EXECUTION_URL_FILTERS);
  const [isLoading, setIsLoading] = useState(true);
  const {
    currentPage,
    paging,
    pageSize,
    handlePagingChange,
    handlePageChange,
    handlePageSizeChange,
    showPagination,
    pagingCursor,
  } = usePaging();

  const isListView = view === PIPELINE_EXECUTION_TABS.LIST_VIEW;
  const searchValue = filters.search ?? '';
  const statusKey = (
    filters.taskStatus && has(MenuOptions, filters.taskStatus)
      ? filters.taskStatus
      : ALL_EXECUTIONS_KEY
  ) as keyof typeof MenuOptions;
  const status = MenuOptions[statusKey];
  const isStatusFiltered = status !== MenuOptions.all;

  const loadExecutions = useCallback(
    (read: (signal: AbortSignal) => Promise<PipelineStatus[]>) => {
      // A superseded read must not land last.
      const controller = new AbortController();
      const { signal } = controller;
      const run = async () => {
        try {
          setIsLoading(true);
          const statuses = await read(signal);
          if (!signal.aborted) {
            setExecutions(statuses);
          }
        } catch (error) {
          if (!signal.aborted) {
            showErrorToast(
              error as AxiosError,
              t('message.fetch-pipeline-status-error')
            );
          }
        } finally {
          if (!signal.aborted) {
            setIsLoading(false);
          }
        }
      };
      run();

      return () => controller.abort();
    },
    [t]
  );

  const readListPage = useCallback(
    async (signal: AbortSignal) => {
      const { cursorType, cursorValue } = pagingCursor;
      const response = await getPipelineStatus(
        pipelineFQN,
        {
          startTs: startTime,
          endTs: endTime,
          limit: pageSize,
          search: searchValue || undefined,
          taskStatus: isStatusFiltered ? statusKey : undefined,
          ...(cursorType && cursorValue ? { [cursorType]: cursorValue } : {}),
        },
        signal
      );
      if (!signal.aborted) {
        handlePagingChange(response.paging);
      }

      return response.data;
    },
    [
      pipelineFQN,
      startTime,
      endTime,
      pageSize,
      searchValue,
      isStatusFiltered,
      statusKey,
      pagingCursor,
      handlePagingChange,
    ]
  );

  const resetPaging = useCallback(
    () =>
      handlePageChange(INITIAL_PAGING_VALUE, {
        cursorType: null,
        cursorValue: undefined,
      }),
    [handlePageChange]
  );

  const handleMenuClick = useCallback(
    (key: Key) => {
      setFilters({
        taskStatus: key === ALL_EXECUTIONS_KEY ? null : String(key),
      });
      resetPaging();
    },
    [setFilters, resetPaging]
  );

  const onDateChange = (range?: { startTs: number; endTs: number }) => {
    setDatesSelected(Boolean(range));
    setStartTime(
      range?.startTs ??
        getEpochMillisForPastDays(EXECUTION_FILTER_RANGE.last365days.days)
    );
    setEndTime(range?.endTs ?? getCurrentMillis());
    resetPaging();
  };

  const handleSearch = useCallback(
    (value: string) => {
      setFilters({ search: value || null });
      resetPaging();
    },
    [setFilters, resetPaging]
  );

  const handleListPageChange = useCallback(
    ({ currentPage, cursorType }: PagingHandlerParams) => {
      if (currentPage === INITIAL_PAGING_VALUE) {
        resetPaging();
      } else if (cursorType) {
        handlePageChange(
          currentPage,
          { cursorType, cursorValue: paging[cursorType] },
          pageSize
        );
      }
    },
    [handlePageChange, resetPaging, paging, pageSize]
  );

  const listPagination = useMemo(
    () => ({
      currentPage,
      isLoading,
      pageSize,
      paging,
      pagingHandler: handleListPageChange,
      onShowSizeChange: handlePageSizeChange,
      showPagination,
    }),
    [
      currentPage,
      isLoading,
      pageSize,
      paging,
      handleListPageChange,
      handlePageSizeChange,
      showPagination,
    ]
  );

  useEffect(() => {
    // A filter reset moves the page before the URL cursor follows it, the first
    // page never carries a cursor, and a later page cannot be read without one.
    const isUrlOnPage = Number(pagingCursor.currentPage) === currentPage;
    const isLaterPage = currentPage > INITIAL_PAGING_VALUE;
    const hasCursor = Boolean(pagingCursor.cursorValue);
    if (!isListView || !isUrlOnPage) {
      return;
    }
    if (isLaterPage && !hasCursor) {
      resetPaging();

      return;
    }

    return isLaterPage === hasCursor ? loadExecutions(readListPage) : undefined;
  }, [
    isListView,
    pagingCursor,
    currentPage,
    loadExecutions,
    readListPage,
    resetPaging,
  ]);

  useEffect(() => {
    if (isListView) {
      return;
    }

    return loadExecutions((signal) =>
      getAllPipelineStatuses(
        pipelineFQN,
        { startTs: startTime, endTs: endTime },
        signal
      )
    );
  }, [pipelineFQN, isListView, startTime, endTime, loadExecutions]);

  return (
    <div
      className="h-full p-md border-default border-radius-sm"
      data-testid="execution-tab">
      <Grid
        className="layout-row layout-grid"
        style={{ ...getLayoutGutter(16, 16) }}>
        <Grid.Item className="layout-column" span={24}>
          <Box
            inline
            align="center"
            className="layout-space layout-space-horizontal justify-between w-full"
            gap={2}
            itemClassName="layout-space-item">
            <ButtonGroup
              disallowEmptySelection
              className={SEGMENT_TOGGLE_GROUP_CLASS}
              data-testid="radio-switch"
              selectedKeys={[view]}
              size="sm"
              onSelectionChange={(keys) => {
                const selected = [...keys][0];
                if (selected) {
                  setExecutions(undefined);
                  setView(selected as PIPELINE_EXECUTION_TABS);
                }
              }}>
              {Object.values(PIPELINE_EXECUTION_TABS).map((tab) => (
                <ButtonGroupItem
                  className={SEGMENT_TOGGLE_ITEM_CLASS}
                  id={tab}
                  key={tab}>
                  {tab}
                </ButtonGroupItem>
              ))}
            </ButtonGroup>

            <Box
              inline
              align="center"
              className="layout-space layout-space-horizontal"
              gap={2}
              itemClassName="layout-space-item">
              <Dropdown.Root>
                <Button
                  className={
                    isStatusFiltered
                      ? selectedTriggerClassName(true)
                      : undefined
                  }
                  color="secondary"
                  data-testid="status-button"
                  iconLeading={WeeklyEmailPreferences}
                  size="sm">
                  {isStatusFiltered ? status : t('label.status')}
                </Button>
                <Dropdown.Popover className="tw:w-auto" placement="bottom">
                  <Dropdown.Menu
                    disallowEmptySelection
                    aria-label={t('label.status')}
                    selectedKeys={[statusKey]}
                    selectionMode="single"
                    onAction={handleMenuClick}>
                    {map(MenuOptions, (value, key) => (
                      <Dropdown.Item id={key} key={key}>
                        {value}
                      </Dropdown.Item>
                    ))}
                  </Dropdown.Menu>
                </Dropdown.Popover>
              </Dropdown.Root>
              {view === PIPELINE_EXECUTION_TABS.LIST_VIEW ? (
                <div data-testid="data-range-picker">
                  <DateRangeFilter
                    endTs={datesSelected ? endTime : undefined}
                    size="sm"
                    startTs={datesSelected ? startTime : undefined}
                    onApply={onDateChange}
                    onClear={() => onDateChange()}
                  />
                </div>
              ) : null}
            </Box>
          </Box>
        </Grid.Item>
        <Grid.Item className="layout-column" span={24}>
          {view === PIPELINE_EXECUTION_TABS.LIST_VIEW ? (
            <ListView
              executions={executions}
              handleSearch={handleSearch}
              loading={isLoading}
              pagination={listPagination}
              searchString={searchValue}
            />
          ) : (
            <TreeViewTab
              endTime={endTime}
              executions={executions}
              startTime={startTime}
              status={status}
              tasks={tasks}
            />
          )}
        </Grid.Item>
      </Grid>
    </div>
  );
};

export default ExecutionsTab;
