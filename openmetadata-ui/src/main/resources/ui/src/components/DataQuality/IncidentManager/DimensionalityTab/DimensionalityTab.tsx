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

import {
  Badge,
  Select,
  Skeleton,
  Table,
} from '@openmetadata/ui-core-components';
import { Database as DatabaseIcon } from '@openmetadata/ui-core-components/icons';
import { isEmpty, split, toLower } from 'lodash';
import { DateTime } from 'luxon';
import { DateRangeObject } from 'Models';
import type { ComponentType, ReactElement } from 'react';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { Trans as ReactI18nextTrans, useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import {
  DEFAULT_RANGE_DATA,
  DEFAULT_SELECTED_RANGE,
  TEST_CASE_STATUS_LABELS,
} from '../../../../constants/profiler.constant';
import { EntityTabs, EntityType } from '../../../../enums/entity.enum';
import useCustomLocation from '../../../../hooks/useCustomLocation/useCustomLocation';
import { useTestCaseStore } from '../../../../pages/IncidentManager/IncidentManagerDetailPage/useTestCase.store';
import { getTestCaseDimensionResultsByFqn } from '../../../../rest/testAPI';
import { getEntityFQN } from '../../../../utils/FeedUtilsPure';
import {
  getEntityDetailsPath,
  getTestCaseDimensionsDetailPagePath,
} from '../../../../utils/RouterUtils';
import { useRequiredParams } from '../../../../utils/useRequiredParams';
import DatePickerMenu from '../../../common/DatePickerMenu/DatePickerMenu.component';
import DateTimeDisplay from '../../../common/DateTimeDisplay/DateTimeDisplay';
import NoDataPlaceholder from '../../../common/EmptyPlaceholder/NoDataPlaceholder';
import StatusBadge from '../../../common/StatusBadge/StatusBadge.component';
import { StatusType } from '../../../common/StatusBadge/StatusBadge.interface';
import { ProfilerTabPath } from '../../../Database/Profiler/ProfilerDashboard/profilerDashboard.interface';
import DimensionalityHeatmap from './DimensionalityHeatmap/DimensionalityHeatmap.component';
import { DimensionResultWithTimestamp } from './DimensionalityHeatmap/DimensionalityHeatmap.interface';

const TransWithComponents = ReactI18nextTrans as unknown as ComponentType<{
  components: Record<number, ReactElement>;
  i18nKey: string;
}>;

const DimensionStatusCell = ({
  result,
}: {
  result?: DimensionResultWithTimestamp;
}) => {
  const { t } = useTranslation();

  if (!result?.testCaseStatus) {
    return <span className="tw:text-sm">--</span>;
  }

  return (
    <div className="tw:flex tw:flex-wrap tw:items-center tw:gap-2">
      <StatusBadge
        dataTestId="status-badge"
        label={TEST_CASE_STATUS_LABELS[result.testCaseStatus]}
        status={toLower(result.testCaseStatus) as StatusType}
      />
      {/* Below minRowsPerDimension: its status does not fail the test case,
          which would otherwise look like a missed failure. */}
      {result.excludedFromRollUp && (
        <Badge
          color="gray"
          data-testid="excluded-from-roll-up-badge"
          size="sm"
          type="pill-color">
          {t('label.excluded-from-roll-up')}
        </Badge>
      )}
    </div>
  );
};

const DimensionalityTab = () => {
  const { t } = useTranslation();
  const location = useCustomLocation();
  const { dimensionKey } = useRequiredParams<{ dimensionKey?: string }>();
  const { testCase } = useTestCaseStore();
  const [dateRange, setDateRange] = useState(DEFAULT_RANGE_DATA);
  const [dimensionData, setDimensionData] = useState<
    DimensionResultWithTimestamp[]
  >([]);
  const [isLoading, setIsLoading] = useState(true);

  const { dimensionColumnsOptions, selectedColumn } = useMemo(() => {
    const column = split(dimensionKey || '', '=')[0];

    const options = testCase?.dimensionColumns?.map((column) => ({
      id: column,
      label: column,
    }));

    return {
      dimensionColumnsOptions: options ?? [],
      selectedColumn: column || testCase?.dimensionColumns?.[0],
    };
  }, [testCase, dimensionKey]);

  const pipelineLink = useMemo(() => {
    const tableFqn = getEntityFQN(testCase?.entityLink ?? '');

    return {
      pathname: getEntityDetailsPath(
        EntityType.TABLE,
        tableFqn,
        EntityTabs.PROFILER,
        ProfilerTabPath.DATA_QUALITY
      ),
      search: `?qualityTab=pipeline`,
    };
  }, [testCase]);

  const [selectedDimension, setSelectedDimension] = useState(selectedColumn);

  const handleDateRangeChange = (value: DateRangeObject) => {
    setDateRange({
      startTs: value.startTs,
      endTs: value.endTs,
    });
  };

  const handleDimensionChange = (value: string | number | null) => {
    if (!value) {
      return;
    }
    setSelectedDimension(String(value));
  };

  // `isStale` guards against a late response overwriting state after the
  // dimension or date range changed while the request was in flight —
  // otherwise a slower, superseded response could render stale results for a
  // selection the user already switched away from (and a late failure could
  // wipe valid data via the catch branch). Mirrors the guard in
  // FailedTestCaseSampleData / TestCaseIncidentTab.
  const fetchDimensionColumnData = async (isStale?: () => boolean) => {
    setIsLoading(true);
    try {
      if (!testCase?.fullyQualifiedName || !selectedDimension) {
        return;
      }
      const response = await getTestCaseDimensionResultsByFqn(
        testCase.fullyQualifiedName,
        {
          dimensionName: selectedDimension,
          startTs: dateRange.startTs,
          endTs: dateRange.endTs,
        }
      );

      if (!isStale?.()) {
        setDimensionData(response.data);
      }
    } catch {
      if (!isStale?.()) {
        setDimensionData([]);
      }
    } finally {
      if (!isStale?.()) {
        setIsLoading(false);
      }
    }
  };

  useEffect(() => {
    let cancelled = false;

    if (selectedDimension) {
      fetchDimensionColumnData(() => cancelled);
    }

    return () => {
      cancelled = true;
    };
  }, [selectedDimension, dateRange]);

  const getLatestResultPerDimension = useMemo(() => {
    const dimensionMap = new Map<string, DimensionResultWithTimestamp>();

    dimensionData.forEach((result) => {
      const dimensionValue = result.dimensionValues
        .map((dv) => dv.value)
        .join(', ');

      if (!result.timestamp) {
        return;
      }

      const resultDate = DateTime.fromJSDate(
        new Date(result.timestamp)
      ).toFormat('yyyy-MM-dd');
      const existing = dimensionMap.get(dimensionValue);

      if (!existing || !existing.timestamp) {
        dimensionMap.set(dimensionValue, result);
      } else {
        const existingDate = DateTime.fromJSDate(
          new Date(existing.timestamp)
        ).toFormat('yyyy-MM-dd');
        const existingTime = existing.timestamp;
        const currentTime = result.timestamp;

        if (
          resultDate > existingDate ||
          (resultDate === existingDate && currentTime > existingTime)
        ) {
          dimensionMap.set(dimensionValue, result);
        }
      }
    });

    return Array.from(dimensionMap.entries())
      .map(([dimensionValue, result]) => ({
        key: `${dimensionValue}-${result.timestamp}`,
        dimensionValue,
        result,
      }))
      .sort((a, b) => {
        const impactScoreA = a.result.impactScore ?? 0;
        const impactScoreB = b.result.impactScore ?? 0;

        return impactScoreB - impactScoreA;
      });
  }, [dimensionData]);

  const dimensionTableColumns = useMemo(
    () => [
      { id: 'status', label: t('label.status') },
      {
        id: 'impactScore',
        label: t('label.impact-score'),
        tooltip: t('message.impact-score-helper'),
      },
      { id: 'dimensionValue', label: t('label.dimension') },
      { id: 'lastRun', label: t('label.last-run') },
    ],
    [t]
  );

  const renderCell = useCallback(
    (
      col: { id: string },
      row: (typeof getLatestResultPerDimension)[number]
    ) => {
      switch (col.id) {
        case 'status':
          return <DimensionStatusCell result={row.result} />;
        case 'impactScore':
          return (
            <span className="tw:text-sm">
              {row.result?.impactScore ?? '--'}
            </span>
          );
        case 'dimensionValue':
          return (
            <Link
              className="tw:text-text-brand-secondary"
              state={location.state}
              to={getTestCaseDimensionsDetailPagePath(
                testCase?.fullyQualifiedName || '',
                row.result.dimensionKey || ''
              )}>
              {row.dimensionValue}
            </Link>
          );
        case 'lastRun':
          return row.result?.timestamp ? (
            <DateTimeDisplay size="compact" timestamp={row.result.timestamp} />
          ) : (
            <span className="tw:text-sm">--</span>
          );
        default:
          return null;
      }
    },
    [location.state, testCase?.fullyQualifiedName]
  );

  const noDataPlaceholder = useMemo(() => {
    if (isLoading) {
      return (
        <div className="tw:flex tw:flex-col tw:gap-16">
          <Skeleton height={200} variant="rounded" width="100%" />
          <Skeleton height={200} variant="rounded" width="100%" />
        </div>
      );
    }

    return (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <NoDataPlaceholder
          data-testid="no-data-placeholder"
          description={
            <TransWithComponents
              components={{
                0: <span />,
                1: <span />,
                2: <Link to={pipelineLink} />,
              }}
              i18nKey="message.no-dimension-description"
            />
          }
          icon={<DatabaseIcon />}
        />
      </div>
    );
  }, [isLoading, pipelineLink]);

  return (
    <div className="tw:flex tw:flex-col tw:p-5 tw:gap-6">
      <div className="tw:flex tw:items-center tw:flex-nowrap tw:gap-7.5">
        <div className="tw:flex tw:items-center tw:flex-nowrap tw:gap-2.5">
          <p className="tw:m-0 tw:text-sm tw:font-medium tw:whitespace-nowrap tw:text-primary">
            {`${t('label.select-dimension')}:`}
          </p>
          <Select
            aria-label={t('label.select-dimension')}
            className="tw:min-w-37.5 tw:h-8"
            data-testid="dimension-select"
            fontSize="xs"
            items={dimensionColumnsOptions}
            size="sm"
            value={selectedDimension ?? null}
            onChange={handleDimensionChange}>
            {(item) => (
              <Select.Item id={item.id} key={item.id} label={item.label} />
            )}
          </Select>
        </div>
        <div className="tw:flex tw:items-center tw:flex-nowrap tw:gap-2.5">
          <p className="tw:m-0 tw:text-sm tw:font-medium tw:whitespace-nowrap tw:text-primary">
            {`${t('label.date')}:`}
          </p>
          <DatePickerMenu
            showSelectedCustomRange
            defaultDateRange={DEFAULT_SELECTED_RANGE}
            handleDateRangeChange={handleDateRangeChange}
            size="small"
          />
        </div>
      </div>

      {isEmpty(dimensionData) || isLoading ? (
        noDataPlaceholder
      ) : (
        <>
          <div className="tw:p-4 tw:shadow-none tw:border tw:border-border-secondary tw:rounded-[10px]">
            <DimensionalityHeatmap
              data={dimensionData}
              endDate={dateRange.endTs}
              isLoading={isLoading}
              startDate={dateRange.startTs}
            />
          </div>
          <div>
            <p className="tw:m-0 tw:mb-2.5 tw:text-sm tw:font-medium tw:text-primary">
              {t('label.entity-text-table', {
                entityText: selectedDimension || '',
              })}
            </p>
            <div className="tw:overflow-hidden tw:rounded-xl tw:shadow-xs tw:outline-1 tw:outline-secondary">
              <Table aria-label={selectedDimension ?? ''}>
                <Table.Header columns={dimensionTableColumns}>
                  {(col) => (
                    <Table.Head
                      id={col.id}
                      isRowHeader={col.id === 'dimensionValue'}
                      key={col.id}
                      label={col.label}
                      tooltip={col.tooltip}
                    />
                  )}
                </Table.Header>
                <Table.Body items={getLatestResultPerDimension}>
                  {(row) => (
                    <Table.Row
                      columns={dimensionTableColumns}
                      id={row.key}
                      key={row.key}>
                      {(col) => (
                        <Table.Cell key={col.id}>
                          {renderCell(col, row)}
                        </Table.Cell>
                      )}
                    </Table.Row>
                  )}
                </Table.Body>
              </Table>
            </div>
          </div>
        </>
      )}
    </div>
  );
};

export default DimensionalityTab;
