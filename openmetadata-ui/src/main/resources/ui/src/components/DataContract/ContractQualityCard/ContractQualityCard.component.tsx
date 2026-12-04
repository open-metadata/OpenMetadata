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
import { Box, Grid, Typography } from '@openmetadata/ui-core-components';
import { getLayoutGutter } from '../../../utils/common/layout.utils';

import { useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { ES_MAX_PAGE_SIZE } from '../../../constants/constants';
import { TEST_CASE_STATUS_ICON } from '../../../constants/DataQuality.constants';
import { DEFAULT_SORT_ORDER } from '../../../constants/profiler.constant';
import { DataContract } from '../../../generated/entity/data/dataContract';
import { TestCase, TestSummary } from '../../../generated/tests/testCase';
import {
  getListTestCaseBySearch,
  getTestCaseExecutionSummary,
} from '../../../rest/testAPI';
import { getContractStatusType } from '../../../utils/DataContract/DataContractUtils';
import { getTestCaseDetailPagePath } from '../../../utils/RouterUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import Loader from '../../common/Loader/Loader';
import StatusBadgeV2 from '../../common/StatusBadge/StatusBadgeV2.component';

const ContractQualityCard: React.FC<{
  contract: DataContract;
  contractStatus?: string;
}> = ({ contract, contractStatus }) => {
  const { t } = useTranslation();
  const [isTestCaseLoading, setIsTestCaseLoading] = useState(false);
  const [testCaseSummary, setTestCaseSummary] = useState<TestSummary>();
  const [testCaseResult, setTestCaseResult] = useState<TestCase[]>([]);

  const fetchTestCaseSummary = async () => {
    try {
      const response = await getTestCaseExecutionSummary(
        contract?.testSuite?.id
      );
      setTestCaseSummary(response);
    } catch {
      // silent fail
    }
  };

  const fetchTestCases = async () => {
    setIsTestCaseLoading(true);
    try {
      const response = await getListTestCaseBySearch({
        testSuiteId: contract?.testSuite?.id,
        ...DEFAULT_SORT_ORDER,
        limit: ES_MAX_PAGE_SIZE,
      });
      setTestCaseResult(response.data);
    } catch {
      showErrorToast(
        t('server.entity-fetch-error', {
          entity: t('label.test-case-plural'),
        })
      );
    } finally {
      setIsTestCaseLoading(false);
    }
  };

  const { showTestCaseSummaryChart, segmentWidths } = useMemo(() => {
    const total = testCaseSummary?.total ?? 0;
    const success = testCaseSummary?.success ?? 0;
    const failed = testCaseSummary?.failed ?? 0;
    const aborted = testCaseSummary?.aborted ?? 0;

    const successPercent = (success / total) * 100;
    const failedPercent = (failed / total) * 100;
    const abortedPercent = (aborted / total) * 100;

    return {
      showTestCaseSummaryChart: Boolean(total),
      segmentWidths: {
        successPercent,
        failedPercent,
        abortedPercent,
      },
    };
  }, [testCaseSummary]);

  const getTestCaseStatusIcon = (record: TestCase) => {
    const StatusIcon =
      TEST_CASE_STATUS_ICON[
        (record?.testCaseResult?.testCaseStatus ??
          'Queued') as keyof typeof TEST_CASE_STATUS_ICON
      ];

    return (
      <StatusIcon
        className="test-status-icon"
        fill="currentColor"
        height="1em"
        width="1em"
      />
    );
  };

  useEffect(() => {
    if (contract?.testSuite?.id) {
      fetchTestCaseSummary();
      fetchTestCases();
    }
  }, [contract]);

  if (isTestCaseLoading) {
    return <Loader />;
  }

  return (
    <Grid
      className="layout-row layout-grid data-quality-card-container"
      style={{ ...getLayoutGutter(20) }}>
      <Grid.Item className="layout-column" span={12}>
        {showTestCaseSummaryChart && (
          <>
            <Typography
              className="data-quality-total-test"
              color="secondary"
              size="text-sm">
              {`${t('label.total-entity', {
                entity: t('label.test'),
              })}:`}{' '}
              <span className="data-quality-total-test-value tw:font-semibold tw:text-secondary">
                {testCaseSummary?.total || 8000}
              </span>
            </Typography>

            <div className="data-quality-line-chart-container tw:my-3 tw:flex tw:h-3 tw:w-full tw:gap-0.5 tw:overflow-hidden tw:rounded-xs">
              <div
                className="data-quality-line-chart-item success tw:h-full tw:bg-utility-success-500"
                style={{
                  width: `${segmentWidths.successPercent}%`,
                }}
              />
              <div
                className="data-quality-line-chart-item failed tw:h-full tw:bg-utility-error-500"
                style={{
                  width: `${segmentWidths.failedPercent}%`,
                }}
              />
              <div
                className="data-quality-line-chart-item aborted tw:h-full tw:bg-utility-warning-500"
                style={{
                  width: `${segmentWidths.abortedPercent}%`,
                }}
              />
            </div>

            <div className="data-quality-legends-container tw:flex tw:items-center tw:gap-8">
              <div className="data-quality-legends-item tw:flex tw:items-center tw:gap-2">
                <div className="data-quality-legends-dot success tw:size-2 tw:rounded-full tw:bg-utility-success-500" />
                <Typography
                  className="data-quality-legends-label"
                  color="secondary"
                  size="text-sm">
                  {`${t('label.success')}:`}{' '}
                  <span className="data-quality-legends-value tw:font-semibold tw:text-secondary">
                    {testCaseSummary?.success}
                  </span>
                </Typography>
              </div>
              <div className="data-quality-legends-item tw:flex tw:items-center tw:gap-2">
                <div className="data-quality-legends-dot failed tw:size-2 tw:rounded-full tw:bg-utility-error-500" />
                <Typography
                  className="data-quality-legends-label"
                  color="secondary"
                  size="text-sm">
                  {`${t('label.failed')}:`}{' '}
                  <span className="data-quality-legends-value tw:font-semibold tw:text-secondary">
                    {testCaseSummary?.failed}
                  </span>
                </Typography>
              </div>
              <div className="data-quality-legends-item tw:flex tw:items-center tw:gap-2">
                <div className="data-quality-legends-dot aborted tw:size-2 tw:rounded-full tw:bg-utility-warning-500" />
                <Typography
                  className="data-quality-legends-label"
                  color="secondary"
                  size="text-sm">
                  {`${t('label.aborted')}:`}{' '}
                  <span className="data-quality-legends-value tw:font-semibold tw:text-secondary">
                    {testCaseSummary?.aborted}
                  </span>
                </Typography>
              </div>
            </div>
          </>
        )}

        <Box
          inline
          align="stretch"
          className="layout-space data-quality-test-item-container tw:mt-6.5"
          direction="col"
          itemClassName="layout-space-item"
          style={{ gap: 'var(--om-space-14)' }}>
          {testCaseResult.map((item) => {
            return (
              <div
                className="data-quality-item tw:gap-3 d-flex items-center"
                key={item.id}>
                {getTestCaseStatusIcon(item)}
                <div className="data-quality-item-content tw:flex tw:flex-col">
                  <Link
                    className="data-quality-item-name-link tw:font-medium"
                    to={getTestCaseDetailPagePath(
                      item.fullyQualifiedName ?? ''
                    )}>
                    {item.name}
                  </Link>
                </div>
              </div>
            );
          })}
        </Box>
      </Grid.Item>
      <Grid.Item className="layout-column d-flex justify-end" span={12}>
        {contractStatus && (
          <Box
            align="center"
            className="contract-status-container tw:self-start"
            gap={3}>
            <Typography
              className="contract-status-label"
              color="secondary"
              size="text-sm"
              weight="medium">{`${t('label.entity-status', {
              entity: t('label.quality'),
            })} :`}</Typography>
            <StatusBadgeV2
              dataTestId="contract-status-card-item-quality-status"
              label={contractStatus}
              status={getContractStatusType(contractStatus)}
            />
          </Box>
        )}
      </Grid.Item>
    </Grid>
  );
};

export default ContractQualityCard;
