/*
 *  Copyright 2024 Collate.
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

import { lazy, Suspense } from 'react';
import { ActivityFeedLayoutType } from '../../components/ActivityFeed/ActivityFeedTab/ActivityFeedTab.interface';
import withSuspenseFallback from '../../components/AppRouter/withSuspenseFallback';
import type {
  CustomPropertyProps,
  ExtentionEntitiesKeys,
} from '../../components/common/CustomPropertyTable/CustomPropertyTable.interface';
import Loader from '../../components/common/Loader/Loader';
import type {
  MetricSemanticItem,
  MetricSemanticListProps,
} from '../../components/Metric/MetricSemanticList/MetricSemanticList.interface';
import type { SourceType } from '../../components/SearchedData/SearchedData.interface';
import { DetailPageWidgetKeys } from '../../enums/CustomizeDetailPage.enum';
import { EntityTabs, EntityType } from '../../enums/entity.enum';
import type {
  MetricDimension,
  MetricMeasure,
} from '../../generated/entity/data/metric';
import { PageType } from '../../generated/system/ui/page';
import type { WidgetConfig } from '../../pages/CustomizablePage/CustomizablePage.interface';
import i18n from '../i18next/LocalUtil';
import { DEFAULT_ENTITY_PERMISSION } from '../PermissionsUtils';
import type { MetricDetailPageTabProps } from './MetricDetailsClassBase';

const TabsLabel = withSuspenseFallback(
  lazy(() => import('../../components/common/TabsLabel/TabsLabel.component'))
);

const ActivityFeedTabLabel = withSuspenseFallback(
  lazy(
    () =>
      import('../../components/activity-feed/ActivityFeed/ActivityFeedTabLabel')
  )
);
const ActivityFeedTab = withSuspenseFallback(
  lazy(() =>
    import(
      '../../components/ActivityFeed/ActivityFeedTab/ActivityFeedTab.component'
    ).then((module) => ({ default: module.ActivityFeedTab }))
  )
);

const GenericTab = withSuspenseFallback(
  lazy(() =>
    import('../../components/Customization/GenericTab/GenericTab').then(
      (module) => ({ default: module.GenericTab })
    )
  )
);

const CommonWidgets = withSuspenseFallback(
  lazy(() =>
    import('../../components/DataAssets/CommonWidgets/CommonWidgets').then(
      (module) => ({ default: module.CommonWidgets })
    )
  )
);

const MetricHierarchyCard = withSuspenseFallback(
  lazy(
    () =>
      import('../../components/Metric/MetricHierarchyCard/MetricHierarchyCard')
  )
);

const MetricDefinitionCard = withSuspenseFallback(
  lazy(
    () =>
      import(
        '../../components/Metric/MetricDefinitionCard/MetricDefinitionCard'
      )
  )
);

const RelatedMetrics = withSuspenseFallback(
  lazy(() => import('../../components/Metric/RelatedMetrics/RelatedMetrics'))
);

const MetricSemanticList = withSuspenseFallback(
  lazy(
    () =>
      import('../../components/Metric/MetricSemanticList/MetricSemanticList')
  )
) as <T extends MetricSemanticItem>(
  props: MetricSemanticListProps<T>
) => JSX.Element;

const MetricAssetsTab = withSuspenseFallback(
  lazy(() =>
    import('../../components/Metric/MetricAssetsTab/MetricAssetsTab').then(
      (module) => ({ default: module.MetricAssetsTab })
    )
  )
);

const CustomPropertyTable = withSuspenseFallback(
  lazy(() =>
    import(
      '../../components/common/CustomPropertyTable/CustomPropertyTable'
    ).then((module) => ({ default: module.CustomPropertyTable }))
  )
) as <T extends ExtentionEntitiesKeys>(
  props: CustomPropertyProps<T>
) => JSX.Element;

const EntityLineageTab = lazy(() =>
  import('../../components/Lineage/EntityLineageTab/EntityLineageTab').then(
    (module) => ({ default: module.EntityLineageTab })
  )
);

export const getMetricDetailsPageTabs = ({
  feedCount,
  activeTab,
  editLineagePermission,
  editCustomAttributePermission,
  viewCustomPropertiesPermission,
  getEntityFeedCount,
  fetchMetricDetails,
  metricDetails,
  handleFeedCount,
  labelMap,
  metricPermissions,
  assetIds,
  isAssetsLoading = false,
  onAddAsset,
  onAssetsUpdate,
}: MetricDetailPageTabProps) => {
  return [
    {
      label: (
        <TabsLabel
          id={EntityTabs.OVERVIEW}
          name={labelMap[EntityTabs.OVERVIEW] ?? i18n.t('label.overview')}
        />
      ),
      key: EntityTabs.OVERVIEW,
      children: <GenericTab type={PageType.Metric} />,
    },
    {
      label: (
        <TabsLabel
          id={EntityTabs.LINEAGE}
          name={labelMap[EntityTabs.LINEAGE] ?? i18n.t('label.lineage')}
        />
      ),
      key: EntityTabs.LINEAGE,
      children: (
        <Suspense fallback={<Loader />}>
          <EntityLineageTab
            deleted={Boolean(metricDetails?.deleted)}
            entity={metricDetails as SourceType}
            entityType={EntityType.METRIC}
            hasEditAccess={editLineagePermission}
          />
        </Suspense>
      ),
    },
    {
      label: (
        <TabsLabel
          count={assetIds?.length ?? 0}
          id={EntityTabs.ASSETS}
          isActive={activeTab === EntityTabs.ASSETS}
          name={labelMap[EntityTabs.ASSETS] ?? i18n.t('label.asset-plural')}
        />
      ),
      key: EntityTabs.ASSETS,
      children: (
        <MetricAssetsTab
          assetIds={assetIds}
          isLoading={isAssetsLoading}
          metric={metricDetails}
          permissions={metricPermissions ?? DEFAULT_ENTITY_PERMISSION}
          onAddAsset={() => onAddAsset?.()}
          onRemoveAsset={() => onAssetsUpdate?.()}
        />
      ),
    },
    {
      label: (
        <ActivityFeedTabLabel
          count={feedCount.totalCount}
          entityType={EntityType.METRIC}
          id={EntityTabs.ACTIVITY_FEED}
          isActive={activeTab === EntityTabs.ACTIVITY_FEED}
          name={
            labelMap[EntityTabs.ACTIVITY_FEED] ??
            i18n.t('label.activity-feed-and-task-plural')
          }
        />
      ),
      key: EntityTabs.ACTIVITY_FEED,
      children: (
        <ActivityFeedTab
          refetchFeed
          entityFeedTotalCount={feedCount.totalCount}
          entityType={EntityType.METRIC}
          feedCount={feedCount}
          layoutType={ActivityFeedLayoutType.THREE_PANEL}
          onFeedUpdate={getEntityFeedCount}
          onUpdateEntityDetails={fetchMetricDetails}
          onUpdateFeedCount={handleFeedCount}
        />
      ),
    },
    {
      label: (
        <TabsLabel
          id={EntityTabs.CUSTOM_PROPERTIES}
          name={
            labelMap[EntityTabs.CUSTOM_PROPERTIES] ??
            i18n.t('label.custom-property-plural')
          }
        />
      ),
      key: EntityTabs.CUSTOM_PROPERTIES,
      children: metricDetails && (
        <CustomPropertyTable<EntityType.METRIC>
          entityType={EntityType.METRIC}
          hasEditAccess={editCustomAttributePermission}
          hasPermission={viewCustomPropertiesPermission}
        />
      ),
    },
  ];
};

export const getMetricWidgetsFromKey = (widgetConfig: WidgetConfig) => {
  if (widgetConfig.i.startsWith(DetailPageWidgetKeys.RELATED_METRICS)) {
    return <RelatedMetrics />;
  }

  if (widgetConfig.i.startsWith(DetailPageWidgetKeys.METRIC_HIERARCHY)) {
    return <MetricHierarchyCard />;
  }

  if (widgetConfig.i.startsWith(DetailPageWidgetKeys.METRIC_DEFINITION)) {
    return <MetricDefinitionCard />;
  }

  if (widgetConfig.i.startsWith(DetailPageWidgetKeys.METRIC_DIMENSIONS)) {
    return (
      <MetricSemanticList<MetricDimension>
        dataTestId="metric-dimensions-widget"
        entityLabel={i18n.t('label.dimension')}
        entityLabelLowercase={i18n.t('label.dimension-lowercase')}
        fieldKey="dimensions"
        getBadge={(item) => item.type}
        title={i18n.t('label.dimension-plural')}
      />
    );
  }

  if (widgetConfig.i.startsWith(DetailPageWidgetKeys.METRIC_MEASURES)) {
    return (
      <MetricSemanticList<MetricMeasure>
        dataTestId="metric-measures-widget"
        entityLabel={i18n.t('label.measure')}
        entityLabelLowercase={i18n.t('label.measure-lowercase')}
        fieldKey="measures"
        getBadge={(item) => item.aggregation}
        title={i18n.t('label.measure-plural')}
      />
    );
  }

  return (
    <CommonWidgets entityType={EntityType.METRIC} widgetConfig={widgetConfig} />
  );
};
