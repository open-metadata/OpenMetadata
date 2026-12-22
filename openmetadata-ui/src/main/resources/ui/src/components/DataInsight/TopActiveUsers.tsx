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
  Card,
  SkeletonParagraph,
  Typography,
} from '@openmetadata/ui-core-components';

import { AxiosError } from 'axios';
import { FC, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { DataReportIndex } from '../../generated/dataInsight/dataInsightChart';
import { DataInsightChartType } from '../../generated/dataInsight/dataInsightChartResult';
import { MostActiveUsers } from '../../generated/dataInsight/type/mostActiveUsers';
import { useLatestRequest } from '../../hooks/common/useLatestRequest';
import { ChartFilter } from '../../interface/data-insight.interface';
import { getAggregateChartData } from '../../rest/DataInsightAPI';
import { isChartRefusedError } from '../../utils/DataInsightPureUtils';
import {
  formatDateTime,
  formatTimeDurationFromSeconds,
} from '../../utils/date-time/DateTimeUtils';
import { getColumnSorter } from '../../utils/EntitySortUtils';
import { showErrorToast } from '../../utils/ToastUtils';
import UserPopOverCard from '../common/PopOverCard/UserPopOverCard';
import { ColumnsType } from '../common/Table/Table.interface';
import Table from '../common/Table/TableV2';
import PageHeader from '../PageHeader/PageHeader.component';
import { ChartEmptyState } from './ChartEmptyState/ChartEmptyState';
import './data-insight-detail.less';

interface Props {
  chartFilter: ChartFilter;
}

const TopActiveUsers: FC<Props> = ({ chartFilter }) => {
  const [mostActiveUsers, setMostActiveUsers] = useState<MostActiveUsers[]>();

  const [isLoading, setIsLoading] = useState<boolean>(false);
  const [isRefused, setIsRefused] = useState<boolean>(false);

  const { t } = useTranslation();
  const startRequest = useLatestRequest();

  const fetchMostActiveUsers = async () => {
    const isLatest = startRequest();
    setIsLoading(true);
    setIsRefused(false);
    try {
      const params = {
        ...chartFilter,
        dataInsightChartName: DataInsightChartType.MostActiveUsers,
        dataReportIndex: DataReportIndex.WebAnalyticUserActivityReportDataIndex,
      };
      const response = await getAggregateChartData(params);

      if (isLatest()) {
        setMostActiveUsers(response.data ?? []);
      }
    } catch (error) {
      if (isLatest()) {
        setMostActiveUsers([]);
        setIsRefused(isChartRefusedError(error));
        showErrorToast(error as AxiosError);
      }
    } finally {
      if (isLatest()) {
        setIsLoading(false);
      }
    }
  };

  useEffect(() => {
    fetchMostActiveUsers();
  }, [chartFilter]);

  const columns: ColumnsType<MostActiveUsers> = useMemo(
    () => [
      {
        title: t('label.user'),
        dataIndex: 'userName',
        key: 'userName',
        sorter: getColumnSorter<MostActiveUsers, 'userName'>('userName'),
        render: (userName: string) => (
          <UserPopOverCard showUserName profileWidth={24} userName={userName} />
        ),
      },
      {
        title: t('label.team'),
        dataIndex: 'team',
        key: 'team',
        render: (team: string) => (
          <Typography className="tw:text-primary">{team ?? '--'}</Typography>
        ),
      },
      {
        title: t('label.most-recent-session'),
        dataIndex: 'lastSession',
        key: 'lastSession',
        render: (lastSession: number) => (
          <Typography className="tw:text-primary">
            {formatDateTime(lastSession)}
          </Typography>
        ),
      },
      {
        title: t('label.total-entity', {
          entity: t('label.session-plural'),
        }),
        dataIndex: 'sessions',
        key: 'sessions',
        render: (sessions: number) => (
          <Typography className="tw:text-primary">{sessions}</Typography>
        ),
      },
      {
        title: t('label.average-session'),
        dataIndex: 'avgSessionDuration',
        key: 'avgSessionDuration',
        render: (avgSessionDuration: number) => (
          <Typography className="tw:text-primary">
            {formatTimeDurationFromSeconds(avgSessionDuration)}
          </Typography>
        ),
      },
    ],
    []
  );

  return (
    <Card
      className="data-insight-card"
      data-testid="entity-summary-card-percentage">
      <Card.Header
        title={
          <PageHeader
            data={{
              header: t('label.data-insight-active-user-summary'),
              subHeader: t('message.most-active-users'),
            }}
          />
        }
      />
      <Card.Content>
        {isLoading ? (
          <SkeletonParagraph rows={4} />
        ) : (
          <>
            <Table
              className="data-insight-table-wrapper"
              columns={columns}
              dataSource={mostActiveUsers}
              loading={isLoading}
              locale={{
                emptyText: <ChartEmptyState isRefused={isRefused} />,
              }}
              pagination={false}
              size="small"
            />
          </>
        )}
      </Card.Content>
    </Card>
  );
};

export default TopActiveUsers;
