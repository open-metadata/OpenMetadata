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
  Box,
  ButtonUtility,
  Typography,
} from '@openmetadata/ui-core-components';
import { Edit01 } from '@openmetadata/ui-core-components/icons';
import { lazy, useCallback, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { SUMMARY_DESCRIPTION_MAX_PREVIEW_CHARACTERS } from '../../../constants/constants';
import { NO_DATA_PLACEHOLDER_CLASS_NAME } from '../../../constants/EntitySummaryPanelUtils.constant';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import DescriptionSourceBadge from '../DescriptionSourceBadge/DescriptionSourceBadge';
import { EntityAttachmentProvider } from '../EntityDescription/EntityAttachmentProvider/EntityAttachmentProvider';
import RichTextEditorPreviewerV1 from '../RichTextEditor/RichTextEditorPreviewerV1';
import { DescriptionSectionProps } from './DescriptionSection.interface';
import './DescriptionSection.less';

const ModalWithMarkdownEditor = withSuspenseFallback(
  lazy(() =>
    import('../../Modals/ModalWithMarkdownEditor/ModalWithMarkdownEditor').then(
      (m) => ({ default: m.ModalWithMarkdownEditor })
    )
  )
);

interface DescriptionDisplayProps {
  description: string;
  metadataBlock: React.ReactNode;
  editorModal: React.ReactNode;
}

const DescriptionDisplay: React.FC<DescriptionDisplayProps> = ({
  description,
  metadataBlock,
  editorModal,
}) => (
  <div className="description-display">
    <RichTextEditorPreviewerV1
      markdown={description}
      maxLength={SUMMARY_DESCRIPTION_MAX_PREVIEW_CHARACTERS}
      readMoreSize="xs"
    />
    {metadataBlock}
    {editorModal}
  </div>
);

const DescriptionSection: React.FC<DescriptionSectionProps> = ({
  description,
  onDescriptionUpdate,
  showEditButton = true,
  hasPermission = false,
  entityFqn,
  entityType,
  changeSummaryEntry,
}) => {
  const { t } = useTranslation();
  const [isEditDescription, setIsEditDescription] = useState(false);

  // Callback to handle the edit button from description
  const handleEditDescription = useCallback(() => {
    setIsEditDescription(true);
  }, []);

  // Callback to handle the cancel button
  const handleCancelEditDescription = useCallback(() => {
    setIsEditDescription(false);
  }, []);

  // Callback to handle the description change from modal
  const handleDescriptionChange = useCallback(
    async (updatedDescription: string) => {
      if (onDescriptionUpdate) {
        await onDescriptionUpdate(updatedDescription);
      }
      setIsEditDescription(false);
    },
    [onDescriptionUpdate]
  );

  const canShowEditButton =
    showEditButton && hasPermission && onDescriptionUpdate;
  const shouldShowMetadata = changeSummaryEntry?.changeSource != null;

  const headerBadge = (
    <DescriptionSourceBadge
      changeSummaryEntry={changeSummaryEntry}
      showAcceptedBy={false}
      showTimestamp={false}
    />
  );

  const metadataBlock = shouldShowMetadata ? (
    <div className="description-metadata tw:mt-2.5">
      <DescriptionSourceBadge
        changeSummaryEntry={changeSummaryEntry}
        showBadge={false}
      />
    </div>
  ) : null;

  const descriptionHeader = (
    <Box align="center" className="description-header tw:mb-3" gap={2}>
      <Box
        align="center"
        className="description-title-row tw:min-w-0"
        gap={2}
        wrap="wrap">
        <Typography size="text-xs" weight="semibold">
          {t('label.description')}
        </Typography>
        {headerBadge}
      </Box>
      {canShowEditButton && (
        <ButtonUtility
          data-testid="edit-description"
          icon={Edit01}
          tooltip={t('label.edit-entity', {
            entity: t('label.description'),
          })}
          onClick={handleEditDescription}
        />
      )}
    </Box>
  );

  const editorModal = (
    <ModalWithMarkdownEditor
      header={t('label.edit-entity', {
        entity: t('label.description'),
      })}
      placeholder={t('label.enter-entity', {
        entity: t('label.description'),
      })}
      value={description || ''}
      visible={Boolean(isEditDescription)}
      onCancel={handleCancelEditDescription}
      onSave={handleDescriptionChange}
    />
  );

  if (!description?.trim()) {
    return (
      <EntityAttachmentProvider entityFqn={entityFqn} entityType={entityType}>
        <div className="description-section tw:mt-3 tw:border-b-[0.6px] tw:border-subtle tw:px-3.5 tw:pb-4">
          {descriptionHeader}
          <div className="description-content">
            <Typography className={NO_DATA_PLACEHOLDER_CLASS_NAME}>
              {t('label.no-entity-added', {
                entity: t('label.description-lowercase'),
              })}
            </Typography>
            {metadataBlock}
            {editorModal}
          </div>
        </div>
      </EntityAttachmentProvider>
    );
  }

  return (
    <EntityAttachmentProvider entityFqn={entityFqn} entityType={entityType}>
      <div className="description-section tw:mt-3 tw:border-b-[0.6px] tw:border-subtle tw:px-3.5 tw:pb-4">
        {descriptionHeader}
        <div className="description-content">
          <DescriptionDisplay
            description={description}
            editorModal={editorModal}
            metadataBlock={metadataBlock}
          />
        </div>
      </div>
    </EntityAttachmentProvider>
  );
};

export default DescriptionSection;
