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
import { Box, ButtonUtility, Tabs } from '@openmetadata/ui-core-components';
import { Collapse, Expand } from '@openmetadata/ui-core-components/icons';

import { AxiosError } from 'axios';
import classNames from 'classnames';
import { lazy, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { FEED_COUNT_INITIAL_DATA } from '../../../constants/entity.constants';
import { EntityField } from '../../../constants/Feeds.constants';
import { AssetsOfEntity } from '../../../enums/Assets.enum';
import { EntityTabs, EntityType } from '../../../enums/entity.enum';
import { SearchIndex } from '../../../enums/search.enum';
import {
  ChangeDescription,
  Glossary,
} from '../../../generated/entity/data/glossary';
import {
  EntityStatus,
  GlossaryTerm,
} from '../../../generated/entity/data/glossaryTerm';
import { PageType } from '../../../generated/system/ui/page';
import { EntityReference } from '../../../generated/type/entityReference';
import { useCustomPages } from '../../../hooks/useCustomPages';
import { useFqn } from '../../../hooks/useFqn';
import { useGlossaryTermPendingAssets } from '../../../hooks/useGlossaryTermPendingAssets';
import { FeedCounts } from '../../../interface/feed.interface';
import { removeAssetsFromGlossaryTerm } from '../../../rest/glossaryAPI';
import { searchQuery } from '../../../rest/searchAPI';
import {
  checkIfExpandViewSupported,
  getDetailsTabWithNewLabel,
  getRenderedActiveTab,
  getTabLabelMapFromTabs,
} from '../../../utils/CustomizePage/CustomizePageEntityTabUtils';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getEntityVersionByField } from '../../../utils/EntityVersionUtilsPure';
import {
  fetchEntityActivityCountInto,
  fetchEntityTaskCountsInto,
  getFeedCounts,
} from '../../../utils/FeedUtilsPure';
import glossaryTermClassBase from '../../../utils/Glossary/GlossaryTermClassBase';
import { getQueryFilterToExcludeTerm } from '../../../utils/GlossaryPureUtils';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import {
  getGlossaryTermDetailsPath,
  getGlossaryTermsVersionsPath,
} from '../../../utils/RouterUtils';
import { getTermQuery } from '../../../utils/SearchPureUtils';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import { useRequiredParams } from '../../../utils/useRequiredParams';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import Loader from '../../common/Loader/Loader';
import { useGenericContext } from '../../Customization/GenericProvider/GenericContext';
import { GenericProvider } from '../../Customization/GenericProvider/GenericProvider';
import { AssetSelectionModal } from '../../DataAssets/AssetsSelectionModal/AssetSelectionModal';
import { EntityDetailsObjectInterface } from '../../Explore/ExplorePage.interface';
import GlossaryTermPendingAssets from '../../governance/glossary/GlossaryTermPendingAssets/GlossaryTermPendingAssets';
import { useGlossaryStore } from '../useGlossary.store';
import { GlossaryTermsV1Props } from './GlossaryTermsV1.interface';
import { AssetsTabRef } from './tabs/AssetsTabs.component';

const GlossaryHeader = withSuspenseFallback(
  lazy(() => import('../GlossaryHeader/GlossaryHeader.component'))
);

const GlossaryTermsV1 = ({
  glossaryTerm,
  handleGlossaryTermUpdate,
  handleGlossaryTermDelete,
  onAssetClick,
  isSummaryPanelOpen,
  updateVote,
  refreshActiveGlossaryTerm,
  isVersionView,
  isTabExpanded,
  toggleTabExpanded,
}: GlossaryTermsV1Props) => {
  const { tab: activeTab, version } = useRequiredParams<{
    tab: EntityTabs;
    version: string;
  }>();
  const { fqn: glossaryFqn } = useFqn();
  const navigate = useNavigate();
  const assetTabRef = useRef<AssetsTabRef>(null);
  const [assetModalVisible, setAssetModalVisible] = useState(false);
  const [feedCount, setFeedCount] = useState<FeedCounts>(
    FEED_COUNT_INITIAL_DATA
  );
  const [assetCount, setAssetCount] = useState<number>(0);
  const [previewAsset, setPreviewAsset] =
    useState<EntityDetailsObjectInterface>();
  const { onAddGlossaryTerm } = useGlossaryStore();
  const { permissions } = useGenericContext<GlossaryTerm>();
  const { customizedPage, isLoading } = useCustomPages(PageType.GlossaryTerm);
  const { t } = useTranslation();

  const assetPermissions = permissions;

  const {
    pendingAssets,
    hasMorePendingAssets,
    refresh: refreshPendingAssets,
  } = useGlossaryTermPendingAssets(
    isVersionView ? undefined : glossaryTerm.id,
    glossaryTerm.entityStatus === EntityStatus.Approved
  );

  const activeTabHandler = (tab: string) => {
    navigate(
      {
        pathname: version
          ? getGlossaryTermsVersionsPath(glossaryFqn, version, tab)
          : getGlossaryTermDetailsPath(glossaryFqn, tab),
      },
      { replace: true }
    );
  };

  const handleFeedCount = useCallback((data: FeedCounts) => {
    setFeedCount(data);
  }, []);

  const getEntityFeedCount = () => {
    getFeedCounts(
      EntityType.GLOSSARY_TERM,
      glossaryTerm.fullyQualifiedName ?? '',
      handleFeedCount
    );
  };

  const fetchTaskCounts = useCallback(() => {
    const fqn = glossaryTerm.fullyQualifiedName ?? '';
    if (fqn) {
      fetchEntityTaskCountsInto(fqn, setFeedCount);
    }
  }, [glossaryTerm.fullyQualifiedName]);

  const fetchActivityCount = useCallback(() => {
    const fqn = glossaryTerm.fullyQualifiedName ?? '';
    if (fqn) {
      fetchEntityActivityCountInto(EntityType.GLOSSARY_TERM, fqn, setFeedCount);
    }
  }, [glossaryTerm.fullyQualifiedName]);

  const fetchGlossaryTermAssets = async () => {
    if (glossaryTerm) {
      try {
        const res = await searchQuery({
          query: '',
          pageNumber: 1,
          pageSize: 0,
          queryFilter: getTermQuery({
            'tags.tagFQN': glossaryTerm.fullyQualifiedName ?? '',
          }),
          searchIndex: SearchIndex.ALL,
        });

        setAssetCount(res.hits.total.value ?? 0);
      } catch {
        setAssetCount(0);
      }
    }
  };

  const handleAssetSave = useCallback(() => {
    fetchGlossaryTermAssets();
    assetTabRef.current?.refreshAssets();
    refreshPendingAssets();
    activeTab !== EntityTabs.ASSETS && activeTabHandler(EntityTabs.ASSETS);
  }, [assetTabRef, activeTab, refreshPendingAssets]);

  const handlePendingAssetRemove = useCallback(
    async (asset: EntityReference) => {
      try {
        await removeAssetsFromGlossaryTerm(glossaryTerm, [asset]);
        showSuccessToast(
          t('message.pending-asset-removed', {
            entity: getEntityName(asset),
          })
        );
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        refreshPendingAssets();
      }
    },
    [glossaryTerm, refreshPendingAssets]
  );

  // Approval applies the held assets in the background; once the list empties they are tagged and
  // searchable, so the visible assets are read again.
  const previousPendingCount = useRef(pendingAssets.length);
  useEffect(() => {
    if (previousPendingCount.current > 0 && pendingAssets.length === 0) {
      fetchGlossaryTermAssets();
      assetTabRef.current?.refreshAssets();
    }
    previousPendingCount.current = pendingAssets.length;
  }, [pendingAssets.length]);

  // Same gate as removing a shown asset in the Assets tab.
  const canRemovePendingAssets = useMemo(
    () => getDerivedPermissionFlags(assetPermissions).canEditAll,
    [assetPermissions]
  );

  const pendingAssetsPanel = useMemo(
    () =>
      pendingAssets.length > 0 ? (
        <GlossaryTermPendingAssets
          assets={pendingAssets}
          canRemove={canRemovePendingAssets}
          hasMore={hasMorePendingAssets}
          termName={getEntityName(glossaryTerm)}
          onRemove={handlePendingAssetRemove}
        />
      ) : null,
    [
      pendingAssets,
      hasMorePendingAssets,
      glossaryTerm,
      canRemovePendingAssets,
      handlePendingAssetRemove,
    ]
  );

  const onTermUpdate = async (data: GlossaryTerm | Glossary) => {
    await handleGlossaryTermUpdate(data as GlossaryTerm);
    // For name change, do not update the feed. It will be updated when the page is redirected to
    // have the new value.
    if (glossaryTerm.name === data.name) {
      getEntityFeedCount();
    }
  };

  const handleAssetClick = useCallback(
    (asset?: EntityDetailsObjectInterface) => {
      setPreviewAsset(asset);
      onAssetClick?.(asset);
    },
    [onAssetClick]
  );

  const viewCustomPropertiesPermission = useMemo(
    () => getDerivedPermissionFlags(permissions).canViewCustomFields,
    [permissions]
  );

  const tabItems = useMemo(() => {
    const tabLabelMap = getTabLabelMapFromTabs(customizedPage?.tabs);

    const items = glossaryTermClassBase.getGlossaryTermDetailPageTabs({
      glossaryTerm,
      activeTab,
      isVersionView: isVersionView ?? false,
      assetCount,
      feedCount,
      permissions,
      assetPermissions,
      viewCustomPropertiesPermission,
      previewAsset,
      assetTabRef,
      tabLabelMap,
      handleAssetClick,
      handleAssetSave,
      getEntityFeedCount,
      refreshActiveGlossaryTerm,
      setAssetModalVisible,
      setPreviewAsset,
      pendingAssetsPanel,
    });

    return getDetailsTabWithNewLabel(
      items,
      customizedPage?.tabs,
      EntityTabs.OVERVIEW,
      isVersionView
    );
  }, [
    customizedPage?.tabs,
    glossaryTerm,
    viewCustomPropertiesPermission,
    activeTab,
    assetCount,
    feedCount.conversationCount,
    feedCount.totalTasksCount,
    isSummaryPanelOpen,
    isVersionView,
    assetPermissions,
    handleAssetSave,
    previewAsset,
    handleAssetClick,
    pendingAssetsPanel,
  ]);

  useEffect(() => {
    // Adding manual wait for ES to update assets when glossary term is renamed
    setTimeout(() => {
      fetchGlossaryTermAssets();
    }, 500);
    if (!isVersionView) {
      Promise.all([fetchTaskCounts(), fetchActivityCount()]);
    }
  }, [glossaryFqn, isVersionView]);

  const updatedGlossaryTerm = useMemo(() => {
    const name = isVersionView
      ? getEntityVersionByField(
          glossaryTerm.changeDescription as ChangeDescription,
          EntityField.NAME,
          glossaryTerm.name
        )
      : glossaryTerm.name;

    const displayName = isVersionView
      ? getEntityVersionByField(
          glossaryTerm.changeDescription as ChangeDescription,
          EntityField.DISPLAYNAME,
          glossaryTerm.displayName
        )
      : glossaryTerm.displayName;

    return {
      ...glossaryTerm,
      name,
      displayName,
    };
  }, [glossaryTerm, isVersionView]);

  const isExpandViewSupported = useMemo(
    () =>
      checkIfExpandViewSupported(tabItems[0], activeTab, PageType.GlossaryTerm),
    [tabItems[0], activeTab]
  );

  const renderedActiveTab = getRenderedActiveTab(tabItems, activeTab);
  const isRelationsGraphTab = renderedActiveTab === EntityTabs.RELATIONS_GRAPH;

  if (isLoading) {
    return <Loader />;
  }

  return (
    <GenericProvider
      customizedPage={customizedPage}
      data={updatedGlossaryTerm}
      isTabExpanded={isTabExpanded}
      isVersionView={isVersionView}
      permissions={permissions}
      type={EntityType.GLOSSARY_TERM}
      onUpdate={onTermUpdate}>
      <Box
        // The graph pins its toolbar to its own bottom edge, so while it is
        // open the page is held to the viewport instead of growing and scrolling.
        className={classNames({
          'content-height-with-resizable-panel': isRelationsGraphTab,
        })}
        data-testid="glossary-term"
        direction="col"
        gap={3}>
        <div>
          <GlossaryHeader
            hasMorePendingAssets={hasMorePendingAssets}
            pendingAssetCount={pendingAssets.length}
            updateVote={updateVote}
            onAddGlossaryTerm={onAddGlossaryTerm}
            onAssetAdd={() => setAssetModalVisible(true)}
            onDelete={handleGlossaryTermDelete}
            onProposalDecided={refreshActiveGlossaryTerm}
          />
        </div>

        <div
          className={classNames('glossary-term-page-tabs', {
            'tw:flex tw:min-h-0 tw:flex-1 tw:flex-col': isRelationsGraphTab,
          })}>
          <Tabs
            className={classNames('tw:gap-3', {
              'tw:min-h-0 tw:flex-1': isRelationsGraphTab,
            })}
            selectedKey={renderedActiveTab}
            onSelectionChange={(key) => activeTabHandler(String(key))}>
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
              {tabItems.map(({ key, label }) => (
                <Tabs.Item id={key} key={key}>
                  {label}
                </Tabs.Item>
              ))}
            </Tabs.List>
            {tabItems.map(({ key, children }) => (
              <Tabs.Panel
                className={
                  key === EntityTabs.RELATIONS_GRAPH
                    ? 'tw:flex tw:min-h-0 tw:flex-1 tw:flex-col tw:overflow-hidden'
                    : 'tw:h-[calc(100vh-176px-var(--navbar-height))] tw:overflow-y-auto tw:has-[.glossary-terms-empty-container]:flex tw:has-[.glossary-terms-empty-container]:flex-col'
                }
                id={key}
                key={key}>
                {children}
              </Tabs.Panel>
            ))}
          </Tabs>
        </div>
      </Box>
      {glossaryTerm.fullyQualifiedName && assetModalVisible && (
        <AssetSelectionModal
          entityFqn={glossaryTerm.fullyQualifiedName}
          open={assetModalVisible}
          queryFilter={getQueryFilterToExcludeTerm(
            glossaryTerm.fullyQualifiedName
          )}
          type={AssetsOfEntity.GLOSSARY}
          onCancel={() => setAssetModalVisible(false)}
          onSave={handleAssetSave}
        />
      )}
    </GenericProvider>
  );
};

export default GlossaryTermsV1;
