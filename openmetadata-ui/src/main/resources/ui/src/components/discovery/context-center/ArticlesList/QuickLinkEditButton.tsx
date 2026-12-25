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
import { ButtonUtility } from '@openmetadata/ui-core-components';
import { Edit01 } from '@openmetadata/ui-core-components/icons';
import { FC, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { useEntityPermissions } from '../../../../hooks/useEntityPermissions/useEntityPermissions';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { QuickLinkFormModal } from '../../../KnowledgeCenter/QuickLinkFormModal/QuickLinkFormModal';

interface QuickLinkEditButtonProps {
  quickLink: KnowledgePage;
  onSaved: () => void;
}

/** A quick link has no page of its own, so it is edited from the list. */
const QuickLinkEditButton: FC<QuickLinkEditButtonProps> = ({
  quickLink,
  onSaved,
}) => {
  const { t } = useTranslation();
  const [isOpen, setIsOpen] = useState(false);
  const {
    canEditAll,
    canEditDescription,
    canEditDisplayName,
    canEditTags,
    permissions,
  } = useEntityPermissions(
    ResourceEntity.KNOWLEDGE_PAGE,
    quickLink.fullyQualifiedName,
    { deleted: Boolean(quickLink.deleted) }
  );
  const canEdit = [
    canEditAll,
    canEditDescription,
    canEditDisplayName,
    canEditTags,
  ].some(Boolean);

  const handleSaved = () => {
    setIsOpen(false);
    onSaved();
  };

  return canEdit ? (
    <>
      <ButtonUtility
        color="tertiary"
        data-testid="edit-quick-link-btn"
        icon={Edit01}
        size="xs"
        tooltip={t('label.edit')}
        onClick={() => setIsOpen(true)}
      />
      {isOpen && (
        <QuickLinkFormModal
          isOpen
          permissions={permissions}
          quickLink={quickLink}
          onCancel={() => setIsOpen(false)}
          onSave={handleSaved}
        />
      )}
    </>
  ) : null;
};

export default QuickLinkEditButton;
