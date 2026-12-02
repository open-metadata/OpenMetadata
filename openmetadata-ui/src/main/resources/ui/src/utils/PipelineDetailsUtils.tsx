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
  CheckCircle02,
  SlashCircle02,
  XCircle,
} from '@openmetadata/ui-core-components/icons';
import { get, maxBy } from 'lodash';
import { lazy } from 'react';
import { ActivityFeedLayoutType } from '../components/ActivityFeed/ActivityFeedTab/ActivityFeedTab.interface';
import withSuspenseFallback, {
  TAB_CONTENT_FALLBACK,
} from '../components/AppRouter/withSuspenseFallback';
import type {
  CustomPropertyProps,
  ExtentionEntitiesKeys,
} from '../components/common/CustomPropertyTable/CustomPropertyTable.interface';
import TabsLabel from '../components/common/TabsLabel/TabsLabel.component';
import { GenericTab } from '../components/Customization/GenericTab/GenericTab';
import { CommonWidgets } from '../components/DataAssets/CommonWidgets/CommonWidgets';
import { PipelineCodeLocation } from '../components/Pipeline/PipelineCodeLocation/PipelineCodeLocation';
import { SourceType } from '../components/SearchedData/SearchedData.interface';
import { DetailPageWidgetKeys } from '../enums/CustomizeDetailPage.enum';
import { EntityTabs, EntityType, TabSpecificField } from '../enums/entity.enum';
import { StatusType, TaskStatus } from '../generated/entity/data/pipeline';
import { PageType } from '../generated/system/ui/page';
import { WidgetConfig } from '../pages/CustomizablePage/CustomizablePage.interface';
import { t } from './i18next/LocalUtil';
import { PipelineDetailPageTabProps } from './PipelineClassBase';

const CustomPropertyTable = withSuspenseFallback(
  lazy(() =>
    import('../components/common/CustomPropertyTable/CustomPropertyTable').then(
      (module) => ({ default: module.CustomPropertyTable })
    )
  )
) as <T extends ExtentionEntitiesKeys>(
  props: CustomPropertyProps<T>
) => JSX.Element;

const ActivityFeedTabLabel = withSuspenseFallback(
  lazy(
    () =>
      import('../components/activity-feed/ActivityFeed/ActivityFeedTabLabel')
  )
);
const ActivityFeedTab = withSuspenseFallback(
  lazy(() =>
    import(
      '../components/ActivityFeed/ActivityFeedTab/ActivityFeedTab.component'
    ).then((module) => ({ default: module.ActivityFeedTab }))
  )
);

const ContractTab = withSuspenseFallback(
  lazy(() =>
    import('../components/DataContract/ContractTab/ContractTab').then(
      (module) => ({ default: module.ContractTab })
    )
  )
);

const EntityLineageTab = withSuspenseFallback(
  lazy(() =>
    import('../components/Lineage/EntityLineageTab/EntityLineageTab').then(
      (module) => ({ default: module.EntityLineageTab })
    )
  )
);

const ExecutionsTab = withSuspenseFallback(
  lazy(() => import('../components/Pipeline/Execution/Execution.component')),
  TAB_CONTENT_FALLBACK
);

const PipelineTaskTab = withSuspenseFallback(
  lazy(() =>
    import('../components/Pipeline/PipelineTaskTab/PipelineTaskTab').then(
      (module) => ({ default: module.PipelineTaskTab })
    )
  )
);

// eslint-disable-next-line max-len
export const defaultFields = `${TabSpecificField.FOLLOWERS}, ${TabSpecificField.TAGS}, ${TabSpecificField.OWNERS},${TabSpecificField.TASKS}, ${TabSpecificField.PIPELINE_STATUS}, ${TabSpecificField.DOMAINS},${TabSpecificField.DATA_PRODUCTS},${TabSpecificField.VOTES},${TabSpecificField.EXTENSION}`;

// A task retried within one run has a line per try, and its status is that of its latest try.
export const getTaskExecStatus = (taskName: string, tasks: TaskStatus[]) =>
  maxBy(
    tasks.filter((task) => task.name === taskName),
    (task) => task.startTime ?? task.endTime ?? 0
  )?.executionStatus;

export const getStatusBadgeClassName = (status?: StatusType) => {
  switch (status) {
    case StatusType.Successful:
      return 'tw:text-utility-green-500';

    case StatusType.Failed:
      return 'tw:text-utility-error-600';

    default:
      return 'tw:text-utility-gray-500';
  }
};

export const getStatusBadgeIcon = (status?: StatusType) => {
  switch (status) {
    case StatusType.Successful:
      return CheckCircle02;

    case StatusType.Failed:
      return XCircle;

    default:
      return SlashCircle02;
  }
};

export const getPipelineDetailPageTabs = ({
  feedCount,
  getEntityFeedCount,
  handleFeedCount,
  pipelineDetails,
  pipelineFQN,
  viewCustomPropertiesPermission,
  editLineagePermission,
  editCustomAttributePermission,
  deleted,
  fetchPipeline,
  tab,
  labelMap,
}: PipelineDetailPageTabProps) => {
  return [
    {
      label: <TabsLabel id={EntityTabs.TASKS} name={t('label.task-plural')} />,
      key: EntityTabs.TASKS,
      children: <GenericTab type={PageType.Pipeline} />,
    },
    {
      label: (
        <ActivityFeedTabLabel
          count={feedCount.totalCount}
          entityType={EntityType.PIPELINE}
          id={EntityTabs.ACTIVITY_FEED}
          isActive={tab === EntityTabs.ACTIVITY_FEED}
          name={t('label.activity-feed-and-task-plural')}
        />
      ),
      key: EntityTabs.ACTIVITY_FEED,
      children: (
        <ActivityFeedTab
          refetchFeed
          entityFeedTotalCount={feedCount.totalCount}
          entityType={EntityType.PIPELINE}
          feedCount={feedCount}
          layoutType={ActivityFeedLayoutType.THREE_PANEL}
          onFeedUpdate={getEntityFeedCount}
          onUpdateEntityDetails={fetchPipeline}
          onUpdateFeedCount={handleFeedCount}
        />
      ),
    },
    {
      label: (
        <TabsLabel
          id={EntityTabs.EXECUTIONS}
          name={t('label.execution-plural')}
        />
      ),
      key: EntityTabs.EXECUTIONS,
      children: (
        <ExecutionsTab
          pipelineFQN={pipelineFQN}
          tasks={pipelineDetails.tasks ?? []}
        />
      ),
    },
    {
      label: <TabsLabel id={EntityTabs.LINEAGE} name={t('label.lineage')} />,
      key: EntityTabs.LINEAGE,
      children: (
        <EntityLineageTab
          deleted={Boolean(deleted)}
          entity={pipelineDetails as SourceType}
          entityType={EntityType.PIPELINE}
          hasEditAccess={editLineagePermission}
        />
      ),
    },
    {
      label: (
        <TabsLabel
          id={EntityTabs.CONTRACT}
          name={get(labelMap, EntityTabs.CONTRACT, t('label.contract'))}
        />
      ),
      key: EntityTabs.CONTRACT,
      children: <ContractTab />,
    },
    {
      label: (
        <TabsLabel
          id={EntityTabs.CUSTOM_PROPERTIES}
          name={t('label.custom-property-plural')}
        />
      ),
      key: EntityTabs.CUSTOM_PROPERTIES,
      children: pipelineDetails && (
        <CustomPropertyTable<EntityType.PIPELINE>
          entityType={EntityType.PIPELINE}
          hasEditAccess={editCustomAttributePermission}
          hasPermission={viewCustomPropertiesPermission}
        />
      ),
    },
  ];
};

export const getPipelineWidgetsFromKey = (widgetConfig: WidgetConfig) => {
  if (widgetConfig.i.startsWith(DetailPageWidgetKeys.PIPELINE_TASKS)) {
    return <PipelineTaskTab />;
  }

  if (widgetConfig.i.startsWith(DetailPageWidgetKeys.PIPELINE_CODE_LOCATION)) {
    return <PipelineCodeLocation />;
  }

  return (
    <CommonWidgets
      entityType={EntityType.PIPELINE}
      widgetConfig={widgetConfig}
    />
  );
};
