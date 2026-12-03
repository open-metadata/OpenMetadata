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
import { Box, Typography } from '@openmetadata/ui-core-components';
import { Icon as ImageIcon } from '@openmetadata/ui-core-components/icon';
import { COMMON_RESIZABLE_PANEL_CONFIG } from '../constants/ResizablePanel.constants';

import { DataProduct as DataProductIcon } from '@openmetadata/ui-core-components/icons';
import { lazy } from 'react';
import { ActivityFeedLayoutType } from '../components/ActivityFeed/ActivityFeedTab/ActivityFeedTab.interface';
import withSuspenseFallback, {
  TAB_CONTENT_FALLBACK,
} from '../components/AppRouter/withSuspenseFallback';
import type {
  CustomPropertyProps,
  ExtentionEntitiesKeys,
} from '../components/common/CustomPropertyTable/CustomPropertyTable.interface';
import RichTextEditorPreviewerV1 from '../components/common/RichTextEditor/RichTextEditorPreviewerV1';
import TabsLabel from '../components/common/TabsLabel/TabsLabel.component';
import { GenericTab } from '../components/Customization/GenericTab/GenericTab';
import { CommonWidgets } from '../components/DataAssets/CommonWidgets/CommonWidgets';
import { DataProductDomainWidget } from '../components/DataProducts/DataProductDomainWidget/DataProductDomainWidget';
import { DataProductMembershipRequests } from '../components/DataProducts/DataProductMembershipRequests/DataProductMembershipRequests';
import { EntityDetailsObjectInterface } from '../components/Explore/ExplorePage.interface';
import type { AssetsTabRef } from '../components/Glossary/GlossaryTerms/tabs/AssetsTabs.component';
import { OperationPermission } from '../context/PermissionProvider/PermissionProvider.interface';
import { AssetsOfEntity } from '../enums/Assets.enum';
import { DetailPageWidgetKeys } from '../enums/CustomizeDetailPage.enum';
import { EntityTabs, EntityType } from '../enums/entity.enum';
import type { EntityReference } from '../generated/entity/data/table';
import type { DataProduct } from '../generated/entity/domains/dataProduct';
import { Operation } from '../generated/entity/policies/policy';
import { PageType } from '../generated/system/ui/page';
import { FeedCounts } from '../interface/feed.interface';
import { WidgetConfig } from '../pages/CustomizablePage/CustomizablePage.interface';
import { LazyDataQualityDashboard } from './Domain/LazyDomainComponents';
import { getEntityName } from './EntityNameUtils';
import { t } from './i18next/LocalUtil';
import {
  getPrioritizedEditPermission,
  getPrioritizedViewPermission,
} from './PermissionsUtils';

const CustomPropertyTable = withSuspenseFallback(
  lazy(() =>
    import('../components/common/CustomPropertyTable/CustomPropertyTable').then(
      (module) => ({ default: module.CustomPropertyTable })
    )
  )
) as <T extends ExtentionEntitiesKeys>(
  props: CustomPropertyProps<T>
) => JSX.Element;

const ActivityFeedProvider = withSuspenseFallback(
  lazy(
    () =>
      import(
        '../components/ActivityFeed/ActivityFeedProvider/ActivityFeedProvider'
      )
  )
);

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

const AssetsTabs = withSuspenseFallback(
  lazy(
    () =>
      import('../components/Glossary/GlossaryTerms/tabs/AssetsTabs.component')
  )
);

const ContractTab = withSuspenseFallback(
  lazy(() =>
    import('../components/DataContract/ContractTab/ContractTab').then(
      (module) => ({ default: module.ContractTab })
    )
  )
);

const EntitySummaryPanel = withSuspenseFallback(
  lazy(
    () =>
      import(
        '../components/Explore/EntitySummaryPanel/EntitySummaryPanel.component'
      )
  )
);

const InputOutputPortsTab = withSuspenseFallback(
  lazy(() =>
    import('../components/DataProducts/InputOutputPortsTab').then((module) => ({
      default: module.InputOutputPortsTab,
    }))
  ),
  TAB_CONTENT_FALLBACK
);

const ResizablePanels = withSuspenseFallback(
  lazy(() => import('../components/common/ResizablePanels/ResizablePanels'))
);

export interface DataProductDetailPageTabProps {
  dataProduct: DataProduct;
  isVersionsView: boolean;
  dataProductPermission: OperationPermission;
  assetCount: number;
  inputPortsCount?: number;
  outputPortsCount?: number;
  activeTab: EntityTabs;
  assetTabRef: React.RefObject<AssetsTabRef>;
  previewAsset?: EntityDetailsObjectInterface;
  setPreviewAsset: (asset?: EntityDetailsObjectInterface) => void;
  setAssetModalVisible: (visible: boolean) => void;
  handleAssetClick: (asset?: EntityDetailsObjectInterface) => void;
  handleAssetSave: () => void;
  feedCount: FeedCounts;
  getEntityFeedCount: () => void;
  // Reloads the data product after a task on it is decided, so its status and fields are current.
  onUpdateEntityDetails?: () => void;
  labelMap?: Record<EntityTabs, string>;
}

/**
 * Get data product icon based on optional icon URL
 * Matches the DomainUtils pattern for consistency
 * @param iconURL - Optional icon URL
 * @returns JSX element representing the icon
 */
export const getDataProductIconByUrl = (iconURL?: string) => (
  <ImageIcon
    fallback={
      <DataProductIcon
        className="tw:text-quaternary data-product-default-icon"
        size={24}
      />
    }
    iconValue={iconURL}
    imageClassName="tw:h-6 tw:w-6 tw:text-quaternary"
    size={24}
  />
);

export const getDataProductWidgetsFromKey = (widgetConfig: WidgetConfig) => {
  if (widgetConfig.i === DetailPageWidgetKeys.DOMAIN) {
    return <DataProductDomainWidget />;
  }

  return (
    <CommonWidgets
      entityType={EntityType.DATA_PRODUCT}
      showTaskHandler={false}
      widgetConfig={widgetConfig}
    />
  );
};

type DataProductNonVersionTabsProps = Pick<
  DataProductDetailPageTabProps,
  | 'activeTab'
  | 'assetCount'
  | 'assetTabRef'
  | 'dataProduct'
  | 'dataProductPermission'
  | 'feedCount'
  | 'getEntityFeedCount'
  | 'handleAssetClick'
  | 'handleAssetSave'
  | 'labelMap'
  | 'onUpdateEntityDetails'
  | 'previewAsset'
  | 'setAssetModalVisible'
  | 'setPreviewAsset'
> & { totalPortsCount: number };

const getDataProductPreviewSecondPanel = (
  previewAsset: DataProductDetailPageTabProps['previewAsset'],
  setPreviewAsset: DataProductDetailPageTabProps['setPreviewAsset']
) => ({
  wrapInCard: false,
  children: previewAsset && (
    <EntitySummaryPanel
      entityDetails={previewAsset}
      handleClosePanel={() => setPreviewAsset(undefined)}
      key={previewAsset.details.id ?? previewAsset.details.fullyQualifiedName}
    />
  ),
  ...COMMON_RESIZABLE_PANEL_CONFIG.ENTITY_SUMMARY_PANEL,
  className:
    'entity-summary-resizable-right-panel-container domain-resizable-panel-container',
});

const getDataProductNonVersionTabs = ({
  activeTab,
  assetCount,
  assetTabRef,
  dataProduct,
  dataProductPermission,
  feedCount,
  getEntityFeedCount,
  handleAssetClick,
  handleAssetSave,
  labelMap,
  onUpdateEntityDetails,
  previewAsset,
  setAssetModalVisible,
  setPreviewAsset,
  totalPortsCount,
}: DataProductNonVersionTabsProps) => [
  {
    label: (
      <ActivityFeedTabLabel
        count={feedCount.totalCount}
        entityType={EntityType.DATA_PRODUCT}
        id={EntityTabs.ACTIVITY_FEED}
        isActive={activeTab === EntityTabs.ACTIVITY_FEED}
        name={
          labelMap?.[EntityTabs.ACTIVITY_FEED] ??
          t('label.activity-feed-and-task-plural')
        }
      />
    ),
    key: EntityTabs.ACTIVITY_FEED,
    children: (
      <ActivityFeedProvider>
        <ActivityFeedTab
          entityType={EntityType.DATA_PRODUCT}
          feedCount={feedCount}
          layoutType={ActivityFeedLayoutType.THREE_PANEL}
          owners={dataProduct.owners}
          onFeedUpdate={getEntityFeedCount}
          onUpdateEntityDetails={onUpdateEntityDetails}
        />
      </ActivityFeedProvider>
    ),
  },
  {
    label: (
      <TabsLabel
        count={totalPortsCount}
        id={EntityTabs.INPUT_OUTPUT_PORTS}
        isActive={activeTab === EntityTabs.INPUT_OUTPUT_PORTS}
        name={
          labelMap?.[EntityTabs.INPUT_OUTPUT_PORTS] ??
          t('label.input-output-port-plural')
        }
      />
    ),
    key: EntityTabs.INPUT_OUTPUT_PORTS,
    children: (
      <ResizablePanels
        className="h-full domain-height-with-resizable-panel"
        firstPanel={{
          className: 'domain-resizable-panel-container tw:overflow-auto!',
          wrapInCard: false,
          children: (
            <InputOutputPortsTab
              assetCount={assetCount}
              dataProduct={dataProduct}
              dataProductFqn={dataProduct.fullyQualifiedName ?? ''}
              permissions={dataProductPermission}
              onPortClick={handleAssetClick}
              onPortsUpdate={handleAssetSave}
            />
          ),
          minWidth: 800,
          flex: 0.67,
        }}
        hideSecondPanel={!previewAsset}
        pageTitle={t('label.data-product')}
        secondPanel={getDataProductPreviewSecondPanel(
          previewAsset,
          setPreviewAsset
        )}
      />
    ),
  },
  {
    label: (
      <TabsLabel
        count={assetCount ?? 0}
        id={EntityTabs.ASSETS}
        isActive={activeTab === EntityTabs.ASSETS}
        name={labelMap?.[EntityTabs.ASSETS] ?? t('label.asset-plural')}
      />
    ),
    key: EntityTabs.ASSETS,
    children: (
      <ResizablePanels
        className="h-full domain-height-with-resizable-panel"
        firstPanel={{
          className: 'domain-resizable-panel-container',
          wrapInCard: false,
          children: (
            <div className="tw:@container">
              <div className="tw:flex tw:flex-col tw:items-start tw:gap-4 tw:@5xl:flex-row-reverse">
                <div className="tw:w-full tw:@5xl:w-80 tw:@5xl:shrink-0">
                  <DataProductMembershipRequests productId={dataProduct.id} />
                </div>
                <div className="tw:w-full tw:min-w-0 tw:@5xl:flex-1">
                  <AssetsTabs
                    assetCount={assetCount}
                    entityFqn={dataProduct.fullyQualifiedName}
                    isSummaryPanelOpen={Boolean(previewAsset)}
                    permissions={dataProductPermission}
                    ref={assetTabRef}
                    type={AssetsOfEntity.DATA_PRODUCT}
                    onAddAsset={() => setAssetModalVisible(true)}
                    onAssetClick={handleAssetClick}
                    onRemoveAsset={handleAssetSave}
                  />
                </div>
              </div>
            </div>
          ),
          minWidth: 800,
          flex: 0.67,
        }}
        hideSecondPanel={!previewAsset}
        pageTitle={t('label.data-product')}
        secondPanel={getDataProductPreviewSecondPanel(
          previewAsset,
          setPreviewAsset
        )}
      />
    ),
  },
  {
    label: (
      <TabsLabel
        id={EntityTabs.CONTRACT}
        name={labelMap?.[EntityTabs.CONTRACT] ?? t('label.contract')}
      />
    ),
    key: EntityTabs.CONTRACT,
    children: <ContractTab />,
  },
  {
    label: (
      <TabsLabel
        id={EntityTabs.DATA_OBSERVABILITY}
        isActive={activeTab === EntityTabs.DATA_OBSERVABILITY}
        name={
          labelMap?.[EntityTabs.DATA_OBSERVABILITY] ??
          t('label.data-observability')
        }
      />
    ),
    key: EntityTabs.DATA_OBSERVABILITY,
    children: (
      <LazyDataQualityDashboard
        isGovernanceView
        hiddenFilters={['dataProducts']}
        initialFilters={
          dataProduct.fullyQualifiedName
            ? {
                dataProductFqns: [dataProduct.fullyQualifiedName],
              }
            : undefined
        }
      />
    ),
  },
];

export const getDataProductDetailTabs = ({
  dataProduct,
  isVersionsView,
  dataProductPermission,
  assetCount,
  inputPortsCount,
  outputPortsCount,
  activeTab,
  assetTabRef,
  previewAsset,
  setPreviewAsset,
  setAssetModalVisible,
  handleAssetClick,
  handleAssetSave,
  feedCount,
  getEntityFeedCount,
  labelMap,
  onUpdateEntityDetails,
}: DataProductDetailPageTabProps) => {
  const totalPortsCount = (inputPortsCount ?? 0) + (outputPortsCount ?? 0);

  return [
    {
      label: (
        <TabsLabel
          id={EntityTabs.DOCUMENTATION}
          name={
            labelMap?.[EntityTabs.DOCUMENTATION] ?? t('label.documentation')
          }
        />
      ),
      key: EntityTabs.DOCUMENTATION,
      children: <GenericTab type={PageType.DataProduct} />,
    },
    ...(isVersionsView
      ? []
      : getDataProductNonVersionTabs({
          activeTab,
          assetCount,
          assetTabRef,
          dataProduct,
          dataProductPermission,
          feedCount,
          getEntityFeedCount,
          handleAssetClick,
          handleAssetSave,
          labelMap,
          onUpdateEntityDetails,
          previewAsset,
          setAssetModalVisible,
          setPreviewAsset,
          totalPortsCount,
        })),
    {
      label: (
        <TabsLabel
          id={EntityTabs.CUSTOM_PROPERTIES}
          name={
            labelMap?.[EntityTabs.CUSTOM_PROPERTIES] ??
            t('label.custom-property-plural')
          }
        />
      ),
      key: EntityTabs.CUSTOM_PROPERTIES,
      children: (
        <CustomPropertyTable<EntityType.DATA_PRODUCT>
          entityType={EntityType.DATA_PRODUCT}
          hasEditAccess={
            getPrioritizedEditPermission(
              dataProductPermission,
              Operation.EditCustomFields
            ) && !isVersionsView
          }
          hasPermission={getPrioritizedViewPermission(
            dataProductPermission,
            Operation.ViewCustomFields
          )}
          isVersionView={isVersionsView}
        />
      ),
    },
  ];
};

export const DataProductListItemRenderer = (props: EntityReference) => {
  return (
    <Box
      inline
      align="stretch"
      className="layout-space"
      direction="col"
      gap={0}
      itemClassName="layout-space-item">
      <Box
        inline
        align="center"
        className="layout-space layout-space-horizontal"
        gap={2}
        itemClassName="layout-space-item">
        <DataProductIcon className="tw:shrink-0" size={16} />
        <Typography>{getEntityName(props)}</Typography>
      </Box>
      {props.description && (
        <Typography
          as="div"
          className="data-product-list-description"
          ellipsis={{
            tooltip: props.description,
            rows: 2,
          }}>
          <RichTextEditorPreviewerV1 markdown={props.description} />
        </Typography>
      )}
    </Box>
  );
};
