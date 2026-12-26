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

import { Box } from '@openmetadata/ui-core-components';
import { EntityTags } from 'Models';
import { useTranslation } from 'react-i18next';
import DataProductsContainer from '../../../components/DataProducts/DataProductsContainer/DataProductsContainer.component';
import TagsContainerV2 from '../../../components/Tag/TagsContainerV2/TagsContainerV2';
import { DisplayType } from '../../../components/Tag/TagsViewer/TagsViewer.interface';
import { AIRegistryEntityType } from '../../../constants/aiRegistry.constants';
import { EntityType } from '../../../enums/entity.enum';
import { DataProduct } from '../../../generated/entity/domains/dataProduct';
import { TagSource } from '../../../generated/type/tagLabel';
import { useEntityRules } from '../../../hooks/useEntityRules';
import { RegistryAsset } from '../../../rest/aiRegistryAPI';
import { getEntityReferenceFromEntity } from '../../../utils/EntityReferenceUtils';
import entityRightPanelClassBase from '../../../utils/EntityRightPanelClassBase';
import { isCertificationTag, isTierTag } from '../../../utils/TablePureUtils';
import { createTagObject } from '../../../utils/TagsPureUtils';
import { useRegistryEditor } from './RegistryDetailEditor';

export default function RegistryMetadata({
  asset,
  type,
  fqn,
}: {
  asset: RegistryAsset;
  type: AIRegistryEntityType;
  fqn: string;
}) {
  const { t } = useTranslation();
  const { historical, permissions, editField, update } = useRegistryEditor();
  const { entityRules, isRulesLoaded } = useEntityRules(type as EntityType);
  const Articles = entityRightPanelClassBase.getKnowLedgeArticlesWidget();
  const tags = asset.tags ?? [];
  const pinnedTags = tags.filter(
    (tag) => isTierTag(tag.tagFQN) || isCertificationTag(tag.tagFQN)
  );
  const editableTags = tags.filter((tag) => !pinnedTags.includes(tag));

  // The editor already toasts a failed PATCH; swallow it so the panel stays put.
  const save = (next: RegistryAsset) => update(next).catch(() => undefined);

  const onTagsChange = (selected: EntityTags[]) =>
    save({ ...asset, tags: [...pinnedTags, ...createTagObject(selected)] });

  const onDataProductsChange = (dataProducts: DataProduct[]) =>
    save({
      ...asset,
      dataProducts: dataProducts.map((product) =>
        getEntityReferenceFromEntity(product, EntityType.DATA_PRODUCT)
      ),
    } as RegistryAsset);

  const tagsContainer = (tagType: TagSource, permission: boolean) => (
    <TagsContainerV2
      newLook
      displayType={DisplayType.READ_MORE}
      entityFqn={fqn}
      entityType={type}
      permission={!historical && permission}
      selectedTags={editableTags}
      showTaskHandler={false}
      tagType={tagType}
      onSelectionChange={onTagsChange}
    />
  );

  return (
    <aside
      aria-label={t('label.metadata')}
      className="tw:shrink-0 tw:@2xl:w-85">
      <Box align="stretch" direction="col" gap={6}>
        {type !== 'promptTemplate' && (
          <Box data-testid="KnowledgePanel.DataProducts" direction="col">
            <DataProductsContainer
              newLook
              activeDomains={asset.domains}
              dataProducts={
                ('dataProducts' in asset && asset.dataProducts) || []
              }
              hasPermission={Boolean(editField('dataProducts'))}
              multiple={isRulesLoaded && entityRules.canAddMultipleDataProducts}
              requireDomainForDataProduct={
                !isRulesLoaded || entityRules.requireDomainForDataProduct
              }
              onSave={onDataProductsChange}
            />
          </Box>
        )}
        <Box data-testid="KnowledgePanel.Tags" direction="col">
          {tagsContainer(TagSource.Classification, permissions.canEditTags)}
        </Box>
        <Box data-testid="KnowledgePanel.GlossaryTerms" direction="col">
          {tagsContainer(TagSource.Glossary, permissions.canEditGlossaryTerms)}
        </Box>
        {!historical && Articles && (
          <Articles
            deleted={asset.deleted}
            entityId={asset.id}
            entityPermissions={permissions.permissions}
            entityType={type}
          />
        )}
      </Box>
    </aside>
  );
}
