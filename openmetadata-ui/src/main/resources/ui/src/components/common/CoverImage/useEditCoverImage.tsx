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
import { Button } from '@openmetadata/ui-core-components';
import { Image01 } from '@openmetadata/ui-core-components/icons';
import { useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityType } from '../../../enums/entity.enum';
import { DataProduct } from '../../../generated/entity/domains/dataProduct';
import {
  CoverImage as CoverImageConfig,
  Domain,
} from '../../../generated/entity/domains/domain';
import domainClassBase from '../../../utils/Domain/DomainClassBase';
import { getEntityName } from '../../../utils/EntityNameUtils';
import EditCoverImageModal from './EditCoverImageModal';

interface UseEditCoverImageOptions<T extends Domain | DataProduct> {
  entity: T;
  entityType: EntityType.DOMAIN | EntityType.DATA_PRODUCT;
  canEdit: boolean;
  onUpdate: (entity: T) => Promise<void>;
}

/**
 * Banner "Edit cover" action plus its modal for Domain / Data Product details.
 * Hidden where the cover field is unavailable (OSS has no attachment upload).
 */
export const useEditCoverImage = <T extends Domain | DataProduct>({
  entity,
  entityType,
  canEdit,
  onUpdate,
}: UseEditCoverImageOptions<T>) => {
  const { t } = useTranslation();
  const [isOpen, setIsOpen] = useState(false);
  const field = useMemo(() => domainClassBase.getCoverImageField(), []);

  const handleSave = async (coverImage?: CoverImageConfig) => {
    await onUpdate({ ...entity, style: { ...entity.style, coverImage } });
    setIsOpen(false);
  };

  const coverAction =
    canEdit && field ? (
      <Button
        color="secondary"
        data-testid="edit-cover-button"
        iconLeading={Image01}
        size="sm"
        onPress={() => setIsOpen(true)}>
        {t('label.edit-entity', { entity: t('label.cover-image') })}
      </Button>
    ) : undefined;

  const coverModal =
    isOpen && field ? (
      <EditCoverImageModal
        coverImage={entity.style?.coverImage}
        entityFqn={entity.fullyQualifiedName ?? ''}
        entityName={getEntityName(entity)}
        entityType={entityType}
        field={field}
        onCancel={() => setIsOpen(false)}
        onSave={handleSave}
      />
    ) : null;

  return { coverAction, coverModal };
};
