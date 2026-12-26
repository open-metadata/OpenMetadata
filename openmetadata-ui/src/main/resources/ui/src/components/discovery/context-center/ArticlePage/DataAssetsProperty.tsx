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
import { ArticleDataAsset } from '@openmetadata/ui-core-components/icons';
import { FC, useCallback, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { RELATED_DATA_ASSETS_QUERY_FILTER } from '../../../../constants/KnowledgeCenter.constant';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { DataAssetOption } from '../../../DataAssets/DataAssetAsyncSelectList/DataAssetAsyncSelectList.interface';
import DataAssetSelectList from '../../../DataAssets/DataAssetSelectList/DataAssetSelectList';
import { ArticlePropertyProps } from './ArticlePage.types';
import { replaceDataAssets, toAssetOptions } from './articleProperties.utils';
import PropertyChips from './PropertyChips';
import PropertyItem from './PropertyItem';

/** The data assets of an article. The picker reports every tick, so they are saved once, as it closes. */
const DataAssetsProperty: FC<ArticlePropertyProps> = ({
  article,
  canEdit,
  isSaving,
  onSave,
}) => {
  const { t } = useTranslation();
  const [picked, setPicked] = useState<DataAssetOption[]>();
  const current = useMemo(() => toAssetOptions(article), [article]);

  const handleOpenChange = useCallback(
    (isOpen: boolean) => {
      if (!isOpen && picked) {
        setPicked(undefined);
        void onSave({ relatedEntities: replaceDataAssets(article, picked) });
      }
    },
    [article, onSave, picked]
  );

  return (
    <PropertyItem
      isEmpty={current.length === 0}
      isSaving={isSaving}
      label={t('label.data-asset-plural')}
      renderPicker={
        canEdit
          ? (getButton) => (
              <DataAssetSelectList
                popoverPlacement="bottom start"
                queryFilter={RELATED_DATA_ASSETS_QUERY_FILTER}
                renderTrigger={({ isOpen, open, close }) =>
                  getButton(isOpen ? close : open)
                }
                value={picked ?? current}
                onChange={(options = []) => setPicked([options].flat())}
                onOpenChange={handleOpenChange}
              />
            )
          : undefined
      }>
      <PropertyChips
        Icon={ArticleDataAsset}
        values={current.map(({ reference }) => ({
          key: reference.id,
          name: reference.fullyQualifiedName ?? getEntityName(reference),
        }))}
      />
    </PropertyItem>
  );
};

export default DataAssetsProperty;
