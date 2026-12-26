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
import { FC, useCallback, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { PAGE_SIZE_LARGE } from '../../../../constants/constants';
import { EntityType } from '../../../../enums/entity.enum';
import { DataProduct } from '../../../../generated/entity/domains/dataProduct';
import { useEntityRules } from '../../../../hooks/useEntityRules';
import { fetchDataProductsElasticSearch } from '../../../../rest/dataProductAPI';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import DataProductsSelectList from '../../../DataProducts/DataProductsSelectList/DataProductsSelectList';
import { ArticlePropertyProps } from './ArticlePage.types';
import PropertyChips from './PropertyChips';
import PropertyItem from './PropertyItem';

/** The data products of an article. They come from its domain, unless the rule for that is off. */
const DataProductsProperty: FC<ArticlePropertyProps> = ({
  article: { dataProducts = [], domains = [] },
  canEdit,
  isSaving,
  onSave,
}) => {
  const { t } = useTranslation();
  const [isOpen, setIsOpen] = useState(false);
  const { entityRules, isRulesLoaded } = useEntityRules(
    EntityType.KNOWLEDGE_PAGE
  );
  const needsDomain = !isRulesLoaded || entityRules.requireDomainForDataProduct;
  const isMissingDomain = needsDomain && domains.length === 0;
  const canPick = canEdit && !isMissingDomain;

  const fetchOptions = useCallback(
    (search: string, page: number) =>
      fetchDataProductsElasticSearch(
        search,
        needsDomain
          ? domains.map(({ fullyQualifiedName }) => fullyQualifiedName ?? '')
          : [],
        page,
        PAGE_SIZE_LARGE
      ),
    [domains, needsDomain]
  );

  const handleSubmit = (picked: DataProduct[]) =>
    onSave({
      dataProducts: picked.map(
        ({ id, name, displayName, fullyQualifiedName }) => ({
          id,
          name,
          displayName,
          fullyQualifiedName,
          type: EntityType.DATA_PRODUCT,
        })
      ),
    });

  return (
    <PropertyItem
      emptyText={
        canEdit && isMissingDomain
          ? t('message.select-domain-to-add-data-product')
          : undefined
      }
      isEmpty={dataProducts.length === 0}
      isSaving={isSaving}
      label={t('label.data-product-plural')}
      renderPicker={
        canPick
          ? (getButton) => (
              <DataProductsSelectList
                fetchOptions={fetchOptions}
                isOpen={isOpen}
                multiple={
                  isRulesLoaded && entityRules.canAddMultipleDataProducts
                }
                selectedDataProducts={dataProducts}
                onOpenChange={setIsOpen}
                onSubmit={handleSubmit}>
                {getButton()}
              </DataProductsSelectList>
            )
          : undefined
      }>
      <PropertyChips
        values={dataProducts.map((product) => ({
          key: product.id,
          name: getEntityName(product),
        }))}
      />
    </PropertyItem>
  );
};

export default DataProductsProperty;
