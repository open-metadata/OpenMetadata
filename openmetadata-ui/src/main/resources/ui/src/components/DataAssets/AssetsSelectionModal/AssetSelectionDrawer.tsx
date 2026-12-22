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
import { SlideoutMenu, Typography } from '@openmetadata/ui-core-components';
import { isUndefined } from 'lodash';
import { useCallback } from 'react';
import { useTranslation } from 'react-i18next';
import { AssetsOfEntity } from '../../../enums/Assets.enum';
import { QueryFilterInterface } from '../../../pages/ExplorePage/ExplorePage.interface';
import AssetSelectionContentBody from './AssetSelectionContentBody';
import AssetSelectionFooter from './AssetSelectionFooter';
import { useAssetSelectionState } from './useAssetSelectionState';

interface AssetSelectionDrawerProps {
  entityFqn: string;
  open: boolean;
  type?: AssetsOfEntity;
  queryFilter?: QueryFilterInterface;
  emptyPlaceHolderText?: string;
  infoBannerText?: string;
  onSave?: () => void;
  onCancel: () => void;
  title?: string;
}

export const AssetSelectionDrawer = ({
  entityFqn,
  open,
  type = AssetsOfEntity.GLOSSARY,
  queryFilter,
  emptyPlaceHolderText,
  infoBannerText,
  onSave,
  onCancel,
  title,
}: AssetSelectionDrawerProps) => {
  const { t } = useTranslation();

  const state = useAssetSelectionState({
    entityFqn,
    type,
    queryFilter,
    open,
    variant: 'drawer',
    onSave,
    onCancel,
  });

  // Closing while a saved change waits to be indexed would skip the page's refresh.
  const handleCancel = useCallback(() => {
    if (!state.isRefreshPending) {
      onCancel();
    }
  }, [onCancel, state.isRefreshPending]);

  const handleOpenChange = useCallback(
    (isOpen: boolean) => {
      if (!isOpen) {
        handleCancel();
      }
    },
    [handleCancel]
  );

  return (
    <SlideoutMenu
      aria-label={
        title ?? t('label.add-entity', { entity: t('label.asset-plural') })
      }
      data-testid="asset-selection-modal"
      isOpen={open}
      width={670}
      onOpenChange={handleOpenChange}>
      <SlideoutMenu.Header data-testid="drawer-header" onClose={handleCancel}>
        <Typography as="h4" data-testid="drawer-heading">
          {title ?? t('label.add-entity', { entity: t('label.asset-plural') })}
        </Typography>
      </SlideoutMenu.Header>
      <SlideoutMenu.Content className="tw:overflow-hidden">
        {open && (
          <AssetSelectionContentBody
            activeFilter={state.activeFilter}
            aggregations={state.aggregations}
            assetJobResponse={state.assetJobResponse}
            assetsFilter={state.assetsFilter}
            cancelDomainAssetMove={state.cancelDomainAssetMove}
            clearFilters={state.clearFilters}
            confirmDomainAssetMove={state.confirmDomainAssetMove}
            dryRunWarnings={state.dryRunWarnings}
            emptyPlaceHolderText={emptyPlaceHolderText}
            exportJob={state.exportJob}
            failedStatus={state.failedStatus}
            filters={state.filters}
            getErrorStatusAndMessage={state.getErrorStatusAndMessage}
            handleCardClick={state.handleCardClick}
            handleQuickFiltersValueSelect={state.handleQuickFiltersValueSelect}
            infoBannerText={infoBannerText}
            isExactName={state.isExactName}
            isLoading={state.isLoading}
            isSaveLoading={state.isSaveLoading}
            items={state.items}
            quickFilterQuery={state.quickFilterQuery}
            search={state.search}
            selectedItems={state.selectedItems}
            setSearch={state.setSearch}
            totalCount={state.totalCount}
            onExactNameChange={state.onExactNameChange}
            onScroll={state.onScroll}
            onSelectAll={state.onSelectAll}
          />
        )}
      </SlideoutMenu.Content>
      <SlideoutMenu.Footer>
        <AssetSelectionFooter
          errorCount={state.failedStatus?.failedRequest?.length ?? 0}
          hasAssetJobResponse={!isUndefined(state.assetJobResponse)}
          isLoading={state.isLoading || isUndefined(state.activeEntity)}
          isRefreshPending={state.isRefreshPending}
          isSaveLoading={state.isSaveLoading}
          selectedCount={state.selectedItems?.size ?? 0}
          onCancel={handleCancel}
          onSave={state.onSaveAction}
        />
      </SlideoutMenu.Footer>
    </SlideoutMenu>
  );
};
