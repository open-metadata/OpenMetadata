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

import {
  Button,
  Dialog,
  Modal,
  ModalOverlay,
  Typography,
} from '@openmetadata/ui-core-components';
import { isEmpty } from 'lodash';
import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { SearchIndex } from '../../../enums/search.enum';
import { DataProduct } from '../../../generated/entity/domains/dataProduct';
import { EntityReference } from '../../../generated/entity/type';
import { searchQuery } from '../../../rest/searchAPI';
import { getTermQuery } from '../../../utils/SearchPureUtils';
import { DomainLabel } from '../../common/DomainLabel/DomainLabel.component';
import { useGenericDomainLabel } from '../../common/DomainLabel/useGenericDomainLabel';
import { useGenericContext } from '../../Customization/GenericProvider/GenericContext';

export const DataProductDomainWidget = () => {
  const { t } = useTranslation();
  const { data: dataProduct, onUpdate } = useGenericContext<DataProduct>();
  const domainProps = useGenericDomainLabel<DataProduct>();
  const [assetCount, setAssetCount] = useState<number>(0);
  const [pendingDomains, setPendingDomains] = useState<
    EntityReference | EntityReference[] | null
  >(null);
  const [isConfirmModalOpen, setIsConfirmModalOpen] = useState(false);
  const [isLoading, setIsLoading] = useState(false);
  // DomainLabel optimistically shows the picked domain once onUpdate resolves,
  // which happens as soon as the confirm modal opens. Remounting it on cancel
  // or a failed confirm drops that local state so it re-reads the unchanged
  // dataProduct.domains.
  const [domainLabelKey, setDomainLabelKey] = useState(0);

  const fetchAssetCount = useCallback(async () => {
    if (!dataProduct?.fullyQualifiedName) {
      return;
    }
    try {
      const queryFilter = getTermQuery({
        'dataProducts.fullyQualifiedName': dataProduct.fullyQualifiedName,
      });
      const res = await searchQuery({
        query: '',
        pageNumber: 1,
        pageSize: 0,
        queryFilter,
        searchIndex: SearchIndex.ALL,
      });
      setAssetCount(res.hits.total.value ?? 0);
    } catch {
      setAssetCount(0);
    }
  }, [dataProduct?.fullyQualifiedName]);

  useEffect(() => {
    fetchAssetCount();
  }, [fetchAssetCount]);

  const performDomainUpdate = useCallback(
    async (selectedDomain: EntityReference | EntityReference[]) => {
      if (!dataProduct || !onUpdate) {
        return;
      }

      setIsLoading(true);
      try {
        let rawDomains: EntityReference[];
        if (Array.isArray(selectedDomain)) {
          rawDomains = selectedDomain;
        } else if (isEmpty(selectedDomain)) {
          rawDomains = [];
        } else {
          rawDomains = [selectedDomain];
        }

        const domains: EntityReference[] = rawDomains.map((d) => ({
          id: d.id,
          type: d.type,
          name: d.name,
          fullyQualifiedName: d.fullyQualifiedName,
        }));

        await onUpdate({ ...dataProduct, domains });
      } finally {
        setIsLoading(false);
        setIsConfirmModalOpen(false);
        setPendingDomains(null);
      }
    },
    [dataProduct, onUpdate]
  );

  const handleDomainUpdate = useCallback(
    async (selectedDomain: EntityReference | EntityReference[]) => {
      if (assetCount > 0) {
        setPendingDomains(selectedDomain);
        setIsConfirmModalOpen(true);
      } else {
        await performDomainUpdate(selectedDomain);
      }
    },
    [assetCount, performDomainUpdate]
  );

  const handleConfirm = useCallback(async () => {
    if (pendingDomains !== null) {
      try {
        await performDomainUpdate(pendingDomains);
      } catch {
        // The page's onUpdate already toasts the error; only drop the unsaved
        // domain DomainLabel is still showing.
        setDomainLabelKey((key) => key + 1);
      }
    }
  }, [pendingDomains, performDomainUpdate]);

  const handleCancel = useCallback(() => {
    setIsConfirmModalOpen(false);
    setPendingDomains(null);
    setDomainLabelKey((key) => key + 1);
  }, []);

  const getNewDomainName = () => {
    if (!pendingDomains) {
      return '';
    }
    const domains = Array.isArray(pendingDomains)
      ? pendingDomains
      : [pendingDomains];

    return domains.map((d) => d.displayName ?? d.name).join(', ') || 'None';
  };

  return (
    <>
      <DomainLabel
        {...domainProps}
        showDomainHeading
        isClearable={false}
        key={domainLabelKey}
        multiple={false}
        variant="widget"
        onUpdate={handleDomainUpdate}
      />

      <ModalOverlay
        isDismissable={false}
        isOpen={isConfirmModalOpen}
        onOpenChange={(open) => !open && !isLoading && handleCancel()}>
        <Modal data-testid="domain-change-confirmation-modal">
          <Dialog
            dividers="scroll"
            title={t('label.change-entity', { entity: t('label.domain') })}
            width={520}>
            <Dialog.Content>
              <Typography as="p" size="text-sm">
                {t('message.domain-change-asset-migration-warning', {
                  count: assetCount,
                  domain: getNewDomainName(),
                })}
              </Typography>
            </Dialog.Content>
            <Dialog.Footer>
              <Button
                color="secondary"
                isDisabled={isLoading}
                onPress={handleCancel}>
                {t('label.cancel')}
              </Button>
              <Button
                showTextWhileLoading
                color="primary"
                isLoading={isLoading}
                onPress={handleConfirm}>
                {t('label.confirm')}
              </Button>
            </Dialog.Footer>
          </Dialog>
        </Modal>
      </ModalOverlay>
    </>
  );
};
