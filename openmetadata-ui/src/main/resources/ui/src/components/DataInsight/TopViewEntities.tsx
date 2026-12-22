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
import { isUndefined } from 'lodash';
import { FC, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { DataReportIndex } from '../../generated/dataInsight/dataInsightChart';
import { DataInsightChartType } from '../../generated/dataInsight/dataInsightChartResult';
import { MostViewedEntities } from '../../generated/dataInsight/type/mostViewedEntities';
import { useLatestRequest } from '../../hooks/common/useLatestRequest';
import { ChartFilter } from '../../interface/data-insight.interface';
import { getAggregateChartData } from '../../rest/DataInsightAPI';
import { isChartRefusedError } from '../../utils/DataInsightPureUtils';
import { getDecodedFqn } from '../../utils/StringUtils';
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

const TopViewEntities: FC<Props> = ({ chartFilter }) => {
  const [mostViewedEntities, setMostViewedEntities] =
    useState<MostViewedEntities[]>();

  const [isLoading, setIsLoading] = useState<boolean>(false);
  const [isRefused, setIsRefused] = useState<boolean>(false);

  const { t } = useTranslation();
  const startRequest = useLatestRequest();

  const fetchMostViewedEntities = async () => {
    const isLatest = startRequest();
    setIsLoading(true);
    setIsRefused(false);
    try {
      const params = {
        ...chartFilter,
        dataInsightChartName: DataInsightChartType.MostViewedEntities,
        dataReportIndex: DataReportIndex.WebAnalyticEntityViewReportDataIndex,
      };
      const response = await getAggregateChartData(params);

      if (isLatest()) {
        setMostViewedEntities(response.data ?? []);
      }
    } catch (error) {
      if (isLatest()) {
        setMostViewedEntities([]);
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
    fetchMostViewedEntities();
  }, [chartFilter]);

  const columns: ColumnsType<MostViewedEntities> = useMemo(
    () => [
      {
        title: t('label.data-asset'),
        dataIndex: 'entityFqn',
        key: 'dataAsset',
        render: (entityFqn: string, record: MostViewedEntities) => {
          const decodedFqn = getDecodedFqn(entityFqn);

          if (isUndefined(record.entityHref)) {
            return decodedFqn;
          }
          const { pathname } = new URL(record.entityHref || '');

          return <Link to={pathname || '#'}>{decodedFqn}</Link>;
        },
      },
      {
        title: t('label.data-asset-type'),
        dataIndex: 'entityType',
        key: 'entityType',
        render: (entityType: string) => (
          <Typography className="tw:text-primary">{entityType}</Typography>
        ),
      },
      {
        title: t('label.owner'),
        dataIndex: 'owner',
        key: 'owner',
        render: (owner: string) =>
          owner ? (
            <UserPopOverCard showUserName profileWidth={24} userName={owner} />
          ) : (
            <Typography className="tw:text-primary">--</Typography>
          ),
      },
      {
        title: t('label.total-entity', {
          entity: t('label.view-plural'),
        }),
        dataIndex: 'pageViews',
        key: 'totalViews',
        render: (pageViews: number) => (
          <Typography className="tw:text-primary">{pageViews}</Typography>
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
              header: t('label.data-insight-top-viewed-entity-summary'),
              subHeader: t('message.most-viewed-data-assets'),
            }}
          />
        }
      />
      <Card.Content>
        {isLoading ? (
          <SkeletonParagraph rows={4} />
        ) : (
          <Table
            className="data-insight-table-wrapper"
            columns={columns}
            dataSource={mostViewedEntities}
            loading={isLoading}
            locale={{
              emptyText: <ChartEmptyState isRefused={isRefused} />,
            }}
            pagination={false}
            size="small"
            tableLayout="auto"
          />
        )}
      </Card.Content>
    </Card>
  );
};

export default TopViewEntities;
