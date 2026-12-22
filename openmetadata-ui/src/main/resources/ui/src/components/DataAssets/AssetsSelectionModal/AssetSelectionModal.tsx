/*
 *  Copyright 2023 Collate.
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
import { Dialog, Modal, ModalOverlay } from '@openmetadata/ui-core-components';
import { isUndefined } from 'lodash';
import { useTranslation } from 'react-i18next';
import { AssetsOfEntity } from '../../../enums/Assets.enum';
import AssetSelectionContentBody from './AssetSelectionContentBody';
import AssetSelectionFooter from './AssetSelectionFooter';
import { AssetSelectionModalProps } from './AssetSelectionModal.interface';
import { useAssetSelectionState } from './useAssetSelectionState';

export const AssetSelectionModal = ({
  entityFqn,
  onCancel,
  onSave,
  open,
  type = AssetsOfEntity.GLOSSARY,
  queryFilter,
  emptyPlaceHolderText,
  useQueryPost,
}: AssetSelectionModalProps) => {
  const { t } = useTranslation();

  const state = useAssetSelectionState({
    entityFqn,
    onCancel,
    onSave,
    open,
    type,
    variant: 'modal',
    queryFilter,
    useQueryPost,
  });

  // Closing while a saved change waits to be indexed would skip the page's refresh.
  const handleCancel = () => {
    if (!state.isRefreshPending) {
      onCancel?.();
    }
  };

  return (
    <ModalOverlay
      isOpen={open}
      onOpenChange={(isOpen) => !isOpen && handleCancel()}>
      <Modal>
        <Dialog
          data-testid="asset-selection-modal"
          title={t('label.add-entity', { entity: t('label.asset-plural') })}
          width={675}
          onClose={handleCancel}>
          <Dialog.Content>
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
              handleQuickFiltersValueSelect={
                state.handleQuickFiltersValueSelect
              }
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
          </Dialog.Content>
          <Dialog.Footer>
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
          </Dialog.Footer>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
};
