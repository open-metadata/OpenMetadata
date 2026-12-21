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

import {
  Box,
  Button,
  ButtonUtility,
  Tabs,
} from '@openmetadata/ui-core-components';
import { Collapse, Expand } from '@openmetadata/ui-core-components/icons';

import { AxiosError } from 'axios';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { ROUTES } from '../../../constants/constants';
import { CustomizeEntityType } from '../../../constants/Customize.constants';
import { FEED_COUNT_INITIAL_DATA } from '../../../constants/entity.constants';
import { AssetsOfEntity } from '../../../enums/Assets.enum';
import { EntityTabs, EntityType } from '../../../enums/entity.enum';
import { Tag } from '../../../generated/entity/classification/tag';
import { Metric } from '../../../generated/entity/data/metric';
import { Operation } from '../../../generated/entity/policies/policy';
import { PageType } from '../../../generated/system/ui/page';
import LimitWrapper from '../../../hoc/LimitWrapper';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useCustomPages } from '../../../hooks/useCustomPages';
import { useFqn } from '../../../hooks/useFqn';
import { useLifecycleRequests } from '../../../hooks/useLifecycleRequests';
import { useMetricLinkedAssets } from '../../../hooks/useMetricLinkedAssets';
import { FeedCounts } from '../../../interface/feed.interface';
import { restoreMetric } from '../../../rest/metricsAPI';
import {
  checkIfExpandViewSupported,
  getDetailsTabWithNewLabel,
  getRenderedActiveTab,
  getTabLabelMapFromTabs,
} from '../../../utils/CustomizePage/CustomizePageEntityTabUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import {
  fetchEntityActivityCountInto,
  fetchEntityTaskCountsInto,
  getFeedCounts,
} from '../../../utils/FeedUtilsPure';
import metricDetailsClassBase from '../../../utils/MetricEntityUtils/MetricDetailsClassBase';
import { getMetricAssetSelectionQueryFilter } from '../../../utils/MetricEntityUtils/MetricPureUtils';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { getEntityDetailsPath } from '../../../utils/RouterUtils';
import {
  updateCertificationTag,
  updateTierTag,
} from '../../../utils/TagsPureUtils';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import { useRequiredParams } from '../../../utils/useRequiredParams';
import { withActivityFeed } from '../../AppRouter/withActivityFeed';
import Loader from '../../common/Loader/Loader';
import { GenericProvider } from '../../Customization/GenericProvider/GenericProvider';
import { AssetSelectionModal } from '../../DataAssets/AssetsSelectionModal/AssetSelectionModal';
import { DataAssetsHeader } from '../../DataAssets/DataAssetsHeader/DataAssetsHeader.component';
import { EntityName } from '../../Modals/EntityNameModal/EntityNameModal.interface';
import PageLayoutV1 from '../../PageLayoutV1/PageLayoutV1';
import './metric.less';
import { MetricDetailsProps } from './MetricDetails.interface';
const MetricDetails: React.FC<MetricDetailsProps> = ({
  metricDetails,
  metricPermissions,
  fetchMetricDetails,
  onFollowMetric,
  onMetricUpdate,
  onToggleDelete,
  onUnFollowMetric,
  onUpdateMetricDetails,
  onVersionChange,
  onUpdateVote,
}: MetricDetailsProps) => {
  const { t } = useTranslation();
  const { currentUser } = useApplicationStore();
  const { tab: activeTab = EntityTabs.OVERVIEW } = useRequiredParams<{
    tab: EntityTabs;
  }>();

  const navigate = useNavigate();

  const { entityFqn: decodedMetricFqn } = useFqn({ type: EntityType.METRIC });

  const [feedCount, setFeedCount] = useState<FeedCounts>(
    FEED_COUNT_INITIAL_DATA
  );
  const { customizedPage, isLoading } = useCustomPages(PageType.Metric);
  const [isTabExpanded, setIsTabExpanded] = useState(false);
  const [isAssetModalOpen, setIsAssetModalOpen] = useState(false);
  const {
    assetIds,
    isPending: isAssetsLoading,
    refresh: refreshAssets,
  } = useMetricLinkedAssets(metricDetails.id);

  const {
    owners,
    deleted,
    followers = [],
  } = useMemo(() => metricDetails, [metricDetails]);

  const { isFollowing } = useMemo(
    () => ({
      isFollowing: followers?.some(({ id }) => id === currentUser?.id),
      followersCount: followers?.length ?? 0,
    }),
    [followers, currentUser]
  );

  const followMetric = async () =>
    isFollowing ? await onUnFollowMetric() : await onFollowMetric();

  const handleUpdateDisplayName = async (data: EntityName) => {
    const { name, displayName } = data;
    const updatedData = {
      ...metricDetails,
      displayName: displayName?.trim(),
      name: name?.trim(),
    };
    await onMetricUpdate(updatedData, 'displayName');

    // If name changed, navigate to the new URL
    if (name && name.trim() !== metricDetails.name) {
      navigate(
        getEntityDetailsPath(EntityType.METRIC, name.trim(), activeTab),
        { replace: true }
      );
    }
  };

  const onCertificationUpdate = useCallback(
    async (newCertification?: Tag) => {
      const certificationTag = updateCertificationTag(newCertification);
      const updatedData = {
        ...metricDetails,
        certification: certificationTag,
      };

      await onMetricUpdate(updatedData, 'certification');
    },
    [metricDetails, onMetricUpdate]
  );

  const handleRestoreMetric = async () => {
    try {
      const { version: newVersion } = await restoreMetric(metricDetails.id);
      showSuccessToast(
        t('message.restore-entities-success', {
          entity: t('label.metric'),
        })
      );
      onToggleDelete(newVersion);

      return true;
    } catch (error) {
      showErrorToast(
        error as AxiosError,
        t('message.restore-entities-error', {
          entity: t('label.metric'),
        })
      );

      return false;
    }
  };

  const handleTabChange = (activeKey: string) => {
    if (activeKey !== activeTab) {
      navigate(
        getEntityDetailsPath(EntityType.METRIC, decodedMetricFqn, activeKey),
        { replace: true }
      );
    }
  };

  const onOwnerUpdate = useCallback(
    async (newOwners?: Metric['owners']) => {
      const updatedMetricDetails = {
        ...metricDetails,
        owners: newOwners,
      };
      await onMetricUpdate(updatedMetricDetails, 'owners');
    },
    [owners]
  );

  const onTierUpdate = (newTier?: Tag) => {
    const tierTag = updateTierTag(metricDetails?.tags ?? [], newTier);
    const updatedMetricDetails = {
      ...metricDetails,
      tags: tierTag,
    };

    return onMetricUpdate(updatedMetricDetails, 'tags');
  };

  const handleFeedCount = useCallback((data: FeedCounts) => {
    setFeedCount(data);
  }, []);

  const getEntityFeedCount = () =>
    getFeedCounts(EntityType.METRIC, decodedMetricFqn, handleFeedCount);

  const fetchTaskCounts = useCallback(() => {
    if (decodedMetricFqn) {
      fetchEntityTaskCountsInto(decodedMetricFqn, setFeedCount);
    }
  }, [decodedMetricFqn]);

  const fetchActivityCount = useCallback(() => {
    if (decodedMetricFqn) {
      fetchEntityActivityCountInto(
        EntityType.METRIC,
        decodedMetricFqn,
        setFeedCount
      );
    }
  }, [decodedMetricFqn]);

  // A soft-deleted metric stays on this page, so it is shown as deleted as soon as the delete
  // job is accepted. If the job then fails, fetchMetricDetails restores the server's state.
  const afterDeleteAction = useCallback(
    (isSoftDelete?: boolean, version?: number) =>
      isSoftDelete ? onToggleDelete(version) : navigate(ROUTES.METRICS),
    [onToggleDelete]
  );

  // Named-flag derivation (Task 8 Batch 9), collapsing the 6-field block below into one
  // deleted-gated getDerivedPermissionFlags call (DocumentationTab.component.tsx /
  // TopicDetails.component.tsx precedent) — with one deliberate exception:
  // viewSampleDataPermission ANDed `!deleted` in the OLD code (unlike its view-flag siblings
  // viewAllPermission/viewCustomPropertiesPermission, which never did), so it can't just
  // become the bare `canViewSampleData` flag (which — like every named view flag — is never
  // deleted-gated) without silently regressing that one field. Applying `!deleted` explicitly
  // at this one call site preserves the old asymmetric behavior exactly.
  const flags = useMemo(
    () => getDerivedPermissionFlags(metricPermissions, deleted),
    [metricPermissions, deleted]
  );
  const {
    canEditCustomFields: editCustomAttributePermission,
    canEditAll: editAllPermission,
    canEditLineage: editLineagePermission,
    canViewAll: viewAllPermission,
    canViewCustomFields: viewCustomPropertiesPermission,
  } = flags;
  const viewSampleDataPermission = flags.canViewSampleData && !deleted;

  // Linking and unlinking assets are both EditAll on the metric, so AssetsTabs' Create
  // (add + select) and EditAll (remove) gates collapse onto the same deleted-aware flag.
  const assetPermissions = useMemo(
    () => ({
      ...metricPermissions,
      Create: editAllPermission,
      EditAll: editAllPermission,
    }),
    [metricPermissions, editAllPermission]
  );

  const lifecycleRequests = useLifecycleRequests({
    entityType: EntityType.METRIC,
    entityId: metricDetails.id,
    entityFqn: metricDetails.fullyQualifiedName,
    entityStatus: metricDetails.entityStatus,
    canRequest: flags.can(Operation.CreateTask) && !deleted,
    openTaskCount: feedCount.openTaskCount,
  });

  const openAssetModal = useCallback(() => setIsAssetModalOpen(true), []);

  const assetSelectionQueryFilter = useMemo(
    () => getMetricAssetSelectionQueryFilter(assetIds ?? []),
    [assetIds]
  );

  const handleAssetSave = useCallback(() => {
    refreshAssets();
    if (activeTab !== EntityTabs.ASSETS) {
      navigate(
        getEntityDetailsPath(
          EntityType.METRIC,
          decodedMetricFqn,
          EntityTabs.ASSETS
        ),
        { replace: true }
      );
    }
  }, [refreshAssets, activeTab, decodedMetricFqn]);

  useEffect(() => {
    fetchTaskCounts();
    fetchActivityCount();
  }, [metricPermissions, decodedMetricFqn]);

  const tabs = useMemo(() => {
    const tabLabelMap = getTabLabelMapFromTabs(customizedPage?.tabs);
    const tabs = metricDetailsClassBase.getMetricDetailPageTabs({
      activeTab,
      feedCount,
      metricDetails,
      fetchMetricDetails,
      handleFeedCount,
      editLineagePermission,
      editCustomAttributePermission,
      viewAllPermission,
      viewCustomPropertiesPermission,
      getEntityFeedCount,
      labelMap: tabLabelMap,
      metricPermissions: assetPermissions,
      assetIds,
      isAssetsLoading,
      onAddAsset: openAssetModal,
      onAssetsUpdate: refreshAssets,
    });

    return getDetailsTabWithNewLabel(
      tabs,
      customizedPage?.tabs,
      EntityTabs.OVERVIEW
    );
  }, [
    activeTab,
    feedCount.totalCount,
    metricDetails,
    fetchMetricDetails,
    deleted,
    getEntityFeedCount,
    handleFeedCount,
    editCustomAttributePermission,
    editLineagePermission,
    editAllPermission,
    viewSampleDataPermission,
    viewAllPermission,
    viewCustomPropertiesPermission,
    assetPermissions,
    assetIds,
    isAssetsLoading,
    openAssetModal,
    refreshAssets,
  ]);

  const toggleTabExpanded = () => {
    setIsTabExpanded(!isTabExpanded);
  };

  const isExpandViewSupported = useMemo(
    () => checkIfExpandViewSupported(tabs[0], activeTab, PageType.Metric),
    [tabs[0], activeTab]
  );

  if (isLoading) {
    return <Loader />;
  }

  return (
    <PageLayoutV1
      className="metric-details-page"
      pageTitle={getEntityName(metricDetails)}>
      <Box direction="col" gap={3}>
        <div>
          <DataAssetsHeader
            isDqAlertSupported
            isRecursiveDelete
            afterDeleteAction={afterDeleteAction}
            afterDomainUpdateAction={onUpdateMetricDetails}
            dataAsset={metricDetails}
            entityType={EntityType.METRIC}
            hardDeleteMessagePostFix={` ${t(
              'message.delete-metric-children-message',
              {
                metricName: getEntityName(metricDetails),
                deleteType: t('label.permanently-lowercase'),
              }
            )}`}
            headerActions={
              editAllPermission && (
                <Button
                  color="primary"
                  data-testid="metric-add-assets-button"
                  size="sm"
                  onPress={openAssetModal}>
                  {t('label.add-entity', { entity: t('label.asset') })}
                </Button>
              )
            }
            lifecycleRequests={lifecycleRequests}
            openTaskCount={feedCount.openTaskCount}
            permissions={metricPermissions}
            softDeleteMessagePostFix={` ${t(
              'message.delete-metric-children-message',
              {
                metricName: getEntityName(metricDetails),
                deleteType: t('label.soft-lowercase'),
              }
            )}`}
            onCertificationUpdate={onCertificationUpdate}
            onDeleteFailure={fetchMetricDetails}
            onDisplayNameUpdate={handleUpdateDisplayName}
            onFollowClick={followMetric}
            onMetricUpdate={onMetricUpdate}
            onOwnerUpdate={onOwnerUpdate}
            onRestoreDataAsset={handleRestoreMetric}
            onTierUpdate={onTierUpdate}
            onUpdateVote={onUpdateVote}
            onVersionClick={onVersionChange}
          />
        </div>
        <GenericProvider<Metric>
          customizedPage={customizedPage}
          data={metricDetails}
          isTabExpanded={isTabExpanded}
          permissions={metricPermissions}
          type={EntityType.METRIC as CustomizeEntityType}
          onUpdate={onMetricUpdate}>
          <Tabs
            className="tw:gap-3"
            data-testid="tabs"
            selectedKey={getRenderedActiveTab(tabs, activeTab)}
            onSelectionChange={(key) => handleTabChange(String(key))}>
            <Tabs.List
              actions={
                isExpandViewSupported && (
                  <ButtonUtility
                    data-testid="tab-expand-button"
                    icon={isTabExpanded ? Collapse : Expand}
                    size="lg"
                    tooltip={
                      isTabExpanded ? t('label.collapse') : t('label.expand')
                    }
                    onClick={toggleTabExpanded}
                  />
                )
              }
              size="sm"
              type="underline"
              variant="card">
              {tabs.map(({ key, label }) => (
                <Tabs.Item id={key} key={key}>
                  {label}
                </Tabs.Item>
              ))}
            </Tabs.List>
            {tabs.map(({ key, children }) => (
              <Tabs.Panel id={key} key={key}>
                {children}
              </Tabs.Panel>
            ))}
          </Tabs>
        </GenericProvider>
      </Box>
      {isAssetModalOpen && (
        <AssetSelectionModal
          open
          useQueryPost
          entityFqn={decodedMetricFqn}
          queryFilter={assetSelectionQueryFilter}
          type={AssetsOfEntity.METRIC}
          onCancel={() => setIsAssetModalOpen(false)}
          onSave={handleAssetSave}
        />
      )}
      <LimitWrapper resource="metric">
        <></>
      </LimitWrapper>
    </PageLayoutV1>
  );
};

export default withActivityFeed<MetricDetailsProps>(MetricDetails);
