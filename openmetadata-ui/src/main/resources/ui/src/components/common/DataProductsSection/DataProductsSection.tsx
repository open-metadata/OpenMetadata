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
import classNames from 'classnames';
import {
  ButtonUtility,
  DataProductTag,
  Typography,
} from '@openmetadata/ui-core-components';
import { Edit01 } from '@openmetadata/ui-core-components/icons';
import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { PAGE_SIZE_LARGE } from '../../../constants/constants';
import { NO_DATA_PLACEHOLDER_CLASS_NAME } from '../../../constants/EntitySummaryPanelUtils.constant';
import { DataProduct } from '../../../generated/entity/domains/dataProduct';
import { EntityReference } from '../../../generated/entity/type';
import { useDomainStyles } from '../../../hooks/governance/domain/useDomainStyles';
import { useEditableSection } from '../../../hooks/useEditableSection';
import { useEntityRules } from '../../../hooks/useEntityRules';
import { fetchDataProductsElasticSearch } from '../../../rest/dataProductAPI';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { updateEntityField } from '../../../utils/EntityUpdateUtils';
import { getDataProductDetailsPath } from '../../../utils/RouterUtils';
import DataProductsSelectList from '../../DataProducts/DataProductsSelectList/DataProductsSelectList';
import Loader from '../Loader/Loader';
import { DataProductsSectionProps } from './DataProductsSection.interface';

const SECTION_CLASS = 'data-products-section';
const HEADER_CLASS =
  'data-products-header tw:flex tw:items-center tw:gap-2 tw:px-3.5 tw:pb-3';
const CONTENT_CLASS = 'data-products-content tw:px-3.5 tw:pb-4';
const SHOW_MORE_CLASS = classNames(
  'show-more-data-products-button tw:flex tw:h-auto tw:w-full tw:cursor-pointer tw:items-center tw:justify-start',
  'tw:border-none tw:bg-transparent tw:p-0 tw:text-(length:--tw-text-xs) tw:font-normal tw:text-(--theme-primary-7)',
  'tw:transition-all tw:duration-200 tw:ease-[ease] tw:hover:underline tw:focus:outline-none'
);

const DataProductsSectionV1: React.FC<DataProductsSectionProps> = ({
  dataProducts = [],
  activeDomains = [],
  showEditButton = true,
  hasPermission = false,
  entityId,
  entityType,
  onDataProductsUpdate,
  maxVisibleDataProducts = 3,
}) => {
  const { t } = useTranslation();
  const entityStyles = useDomainStyles();
  const [showAllDataProducts, setShowAllDataProducts] = useState(false);
  const [displayActiveDomains, setDisplayActiveDomains] =
    useState<EntityReference[]>(activeDomains);
  const { entityRules, isRulesLoaded } = useEntityRules(entityType);

  // Hold the strict domain-scoped behavior until the rules have actually loaded
  // (an empty rule set from the backend is indistinguishable from "not fetched
  // yet"), otherwise a cross-domain product could be selected before an enabled
  // rule resolves and then rejected by the backend on save.
  const requireDomainForDataProduct =
    !isRulesLoaded || entityRules.requireDomainForDataProduct;

  const {
    isLoading,
    popoverOpen,
    displayData: displayDataProducts,
    setDisplayData: setDisplayDataProducts,
    setIsLoading,
    startEditing,
    cancelEditing,
    completeEditing,
  } = useEditableSection<EntityReference[]>(dataProducts);

  useEffect(() => {
    setDisplayActiveDomains((prev) => {
      const prevIds = prev
        .map((item) => item.id)
        .sort((a, b) => (a ?? '').localeCompare(b ?? ''))
        .join(',');
      const newIds = activeDomains
        .map((item) => item.id)
        .sort((a, b) => (a ?? '').localeCompare(b ?? ''))
        .join(',');

      if (prevIds !== newIds) {
        return activeDomains;
      }

      return prev;
    });
  }, [activeDomains]);

  const fetchAPI = useCallback(
    async (searchValue: string, page = 1) => {
      const searchText = searchValue ?? '';
      // When the "Data Product Domain Validation" rule is disabled, list Data
      // Products across all domains instead of scoping to the asset's domains.
      const domainFQNs = requireDomainForDataProduct
        ? displayActiveDomains?.map(
            (domain) => domain.fullyQualifiedName ?? ''
          ) ?? []
        : [];

      return fetchDataProductsElasticSearch(
        searchText,
        domainFQNs,
        page,
        PAGE_SIZE_LARGE
      );
    },
    [displayActiveDomains, requireDomainForDataProduct]
  );

  const handleSaveWithDataProducts = useCallback(
    async (dataProductsToSave: DataProduct[]) => {
      setIsLoading(true);

      const updatedDataProducts: EntityReference[] = dataProductsToSave.map(
        (dp) => ({
          id: dp.id,
          fullyQualifiedName: dp.fullyQualifiedName,
          name: dp.name,
          displayName: dp.displayName,
          type: 'dataProduct',
        })
      );

      const result = await updateEntityField({
        entityId,
        entityType,
        fieldName: 'dataProducts',
        currentValue: displayDataProducts,
        newValue: updatedDataProducts,
        entityLabel: t('label.data-product-plural'),
        onSuccess: (dataProds) => {
          setDisplayDataProducts(dataProds);
          if (onDataProductsUpdate) {
            onDataProductsUpdate(dataProds);
          }
        },
        t,
      });

      if (result.success) {
        completeEditing();
      } else {
        setIsLoading(false);
      }
    },
    [
      entityId,
      entityType,
      displayDataProducts,
      onDataProductsUpdate,
      t,
      setDisplayDataProducts,
      setIsLoading,
      completeEditing,
    ]
  );

  // The picker owns the toggle; a button onClick would reopen it after a close.
  const handlePopoverOpenChange = (open: boolean) =>
    open ? startEditing() : cancelEditing();

  const emptyContent = useMemo(() => {
    if (isLoading) {
      return <Loader size="small" />;
    }
    if (
      requireDomainForDataProduct &&
      (!displayActiveDomains || displayActiveDomains.length === 0)
    ) {
      return (
        <Typography className={NO_DATA_PLACEHOLDER_CLASS_NAME}>
          {t('message.select-domain-to-add-data-product')}
        </Typography>
      );
    }

    return (
      <Typography className={NO_DATA_PLACEHOLDER_CLASS_NAME}>
        {t('label.no-entity-assigned', {
          entity: t('label.data-product-plural'),
        })}
      </Typography>
    );
  }, [isLoading, displayActiveDomains, requireDomainForDataProduct, t]);

  const dataProductsDisplay = useMemo(
    () => (
      <div className="data-products-display">
        <div
          className="data-products-list tw:flex tw:flex-wrap tw:gap-2"
          data-testid="data-products-list">
          {(showAllDataProducts
            ? displayDataProducts
            : displayDataProducts.slice(0, maxVisibleDataProducts)
          ).map((dataProduct) => (
            <DataProductTag
              color={entityStyles.get(dataProduct.id)?.color}
              data-testid="data-product-item"
              href={getDataProductDetailsPath(
                dataProduct.fullyQualifiedName ?? ''
              )}
              icon={entityStyles.get(dataProduct.id)?.iconURL}
              key={dataProduct.id || dataProduct.fullyQualifiedName}
              label={getEntityName(dataProduct)}
              size="sm"
            />
          ))}
          {displayDataProducts.length > maxVisibleDataProducts && (
            <button
              className={SHOW_MORE_CLASS}
              type="button"
              onClick={() => setShowAllDataProducts(!showAllDataProducts)}>
              {showAllDataProducts
                ? t('label.less')
                : `+${displayDataProducts.length - maxVisibleDataProducts} ${t(
                    'label.more-lowercase'
                  )}`}
            </button>
          )}
        </div>
      </div>
    ),
    [
      showAllDataProducts,
      displayDataProducts,
      maxVisibleDataProducts,
      entityStyles,
      t,
    ]
  );

  const dataProductsContent = useMemo(() => {
    if (isLoading) {
      return <Loader size="small" />;
    }

    return dataProductsDisplay;
  }, [isLoading, dataProductsDisplay]);

  const canAssignDataProduct =
    displayActiveDomains?.length > 0 || !requireDomainForDataProduct;

  const canShowEditButton =
    showEditButton && hasPermission && !isLoading && canAssignDataProduct;

  // The picker opens from the edit button, like the glossary and tag pickers.
  const editButton = canShowEditButton && (
    <DataProductsSelectList
      fetchOptions={fetchAPI}
      isOpen={popoverOpen}
      multiple={isRulesLoaded && entityRules.canAddMultipleDataProducts}
      selectedDataProducts={displayDataProducts}
      onOpenChange={handlePopoverOpenChange}
      onSubmit={handleSaveWithDataProducts}>
      <ButtonUtility
        data-testid="edit-data-products"
        icon={Edit01}
        tooltip={t('label.edit-entity', {
          entity: t('label.data-product-plural'),
        })}
      />
    </DataProductsSelectList>
  );

  if (!displayDataProducts?.length) {
    return (
      <div className={SECTION_CLASS}>
        <div className={HEADER_CLASS}>
          <Typography size="text-xs" weight="semibold">
            {t('label.data-product-plural')}
          </Typography>
          {editButton}
        </div>
        <div className={CONTENT_CLASS}>{emptyContent}</div>
      </div>
    );
  }

  return (
    <div className={SECTION_CLASS}>
      <div className={HEADER_CLASS}>
        <Typography size="text-xs" weight="semibold">
          {t('label.data-product-plural')}
        </Typography>
        {editButton}
      </div>
      <div className={CONTENT_CLASS}>{dataProductsContent}</div>
    </div>
  );
};

export default DataProductsSectionV1;
