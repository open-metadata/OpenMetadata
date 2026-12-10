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
import {
  Badge,
  Box,
  Button,
  Card,
  CoverImageUploadField,
  CoverImageUploadRenderPreviewContext,
  CoverImageUploadValue,
  Dialog,
  FieldProp,
  Modal,
  ModalOverlay,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  Image01,
  Trash01,
  UploadCloud02,
} from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { FC, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityType } from '../../../enums/entity.enum';
import { CoverImage as CoverImageType } from '../../../generated/entity/domains/domain';
import { bytesToSize } from '../../../utils/StringUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import imageClassBase from '../../BlockEditor/Extensions/image/ImageClassBase';
import { CoverImage } from './CoverImage.component';

const MODAL_WIDTH = 640;

export interface EditCoverImageModalProps {
  coverImage?: CoverImageType;
  entityFqn: string;
  entityName: string;
  entityType: EntityType.DOMAIN | EntityType.DATA_PRODUCT;
  // Upload limits and labels shared with the create form's cover field.
  field: FieldProp;
  onCancel: () => void;
  onSave: (coverImage?: CoverImageType) => Promise<void>;
}

const toInitialValue = (coverImage?: CoverImageType): CoverImageUploadValue =>
  coverImage?.url
    ? {
        url: coverImage.url,
        position: coverImage.position ? { y: coverImage.position } : undefined,
      }
    : null;

const EditCoverImageModal: FC<EditCoverImageModalProps> = ({
  coverImage,
  entityFqn,
  entityName,
  entityType,
  field,
  onCancel,
  onSave,
}) => {
  const { t } = useTranslation();
  const [value, setValue] = useState<CoverImageUploadValue>(() =>
    toInitialValue(coverImage)
  );
  const [isDirty, setIsDirty] = useState(false);
  const [isSaving, setIsSaving] = useState(false);

  const handleChange = (next: CoverImageUploadValue) => {
    setValue(next);
    setIsDirty(true);
  };

  const uploadCover = async (): Promise<string | undefined> => {
    if (!value || 'url' in value) {
      return value?.url;
    }
    const { onImageUpload } =
      imageClassBase.getBlockEditorAttachmentProps() ?? {};
    try {
      return await onImageUpload?.(value.file, entityType, entityFqn);
    } catch (error) {
      showErrorToast(error as AxiosError);

      throw error;
    }
  };

  const handleSave = async () => {
    setIsSaving(true);
    try {
      const url = await uploadCover();
      await onSave(
        url ? { url, position: value?.position?.y || undefined } : undefined
      );
    } catch {
      // Upload errors are toasted above; onSave (the page's onUpdate) toasts its own.
    } finally {
      setIsSaving(false);
    }
  };

  const renderPreview = ({
    src,
    value: selected,
    onReplace,
    onRemove,
  }: CoverImageUploadRenderPreviewContext) => {
    const file = 'file' in selected ? selected.file : undefined;

    return (
      <Box direction="col" gap={3}>
        <Typography size="text-sm" weight="medium">
          {t(file ? 'label.preview' : 'label.current-cover')}
        </Typography>
        <div className="tw:relative">
          <CoverImage
            imageUrl={'url' in selected ? selected.url : src}
            position={selected.position}
          />
          {file && (
            <Badge
              className="tw:absolute tw:top-2.5 tw:left-2.5"
              color="gray"
              size="sm"
              type="pill-color">
              {t('label.new')}
            </Badge>
          )}
        </div>
        {file && (
          <Typography color="secondary" size="text-xs">
            {t('message.cover-image-crop-hint')}
          </Typography>
        )}
        <Card size="sm" variant="muted">
          <Card.Content>
            <Box align="center" gap={3}>
              <Box
                align="center"
                className="tw:size-10 tw:shrink-0 tw:rounded-lg tw:bg-brand-secondary tw:text-brand-secondary"
                justify="center">
                <Image01 className="tw:size-5" />
              </Box>
              <Box className="tw:min-w-0 tw:flex-1" direction="col">
                <Typography ellipsis size="text-sm" weight="medium">
                  {file?.name ?? t('label.cover-image')}
                </Typography>
                {file && (
                  <Typography color="secondary" size="text-xs">
                    {bytesToSize(file.size)}
                  </Typography>
                )}
              </Box>
              <Button
                color="secondary"
                data-testid="edit-cover-replace"
                iconLeading={UploadCloud02}
                size="sm"
                onPress={onReplace}>
                {t('label.replace')}
              </Button>
              <Button
                color="secondary-destructive"
                data-testid="edit-cover-remove"
                iconLeading={Trash01}
                size="sm"
                onPress={onRemove}>
                {t('label.remove')}
              </Button>
            </Box>
          </Card.Content>
        </Card>
        <Typography color="secondary" size="text-xs">
          {t('message.remove-cover-image-restores-default')}
        </Typography>
      </Box>
    );
  };

  return (
    <ModalOverlay
      isOpen
      isDismissable={!isSaving}
      isKeyboardDismissDisabled={isSaving}
      onOpenChange={(isOpen) => !isOpen && onCancel()}>
      <Modal>
        <Dialog
          data-testid="edit-cover-image-modal"
          dividers="scroll"
          width={MODAL_WIDTH}
          onClose={onCancel}>
          <Dialog.Header
            title={t('label.edit-entity', { entity: t('label.cover-image') })}>
            <Typography color="secondary" size="text-sm">
              {t('message.cover-image-shown-on-page', { name: entityName })}
            </Typography>
          </Dialog.Header>
          <Dialog.Content>
            <Box direction="col" gap={5}>
              {!value && (
                <Box direction="col" gap={3}>
                  <Typography size="text-sm" weight="medium">
                    {t('label.current-cover')}
                  </Typography>
                  <div className="tw:relative">
                    <CoverImage />
                    <Badge
                      className="tw:absolute tw:top-2.5 tw:left-2.5"
                      color="gray"
                      size="sm"
                      type="pill-color">
                      {t('label.default-gradient')}
                    </Badge>
                  </div>
                  <Typography size="text-sm" weight="medium">
                    {t('label.upload-a-new-cover')}
                  </Typography>
                </Box>
              )}
              <CoverImageUploadField
                {...field.props}
                data-testid="edit-cover-upload"
                labels={field.props?.coverImageLabels}
                placeholder={field.placeholder}
                renderPreview={renderPreview}
                repositionable={false}
                value={value}
                onChange={handleChange}
                onValidationError={(message) => showErrorToast(message)}
              />
            </Box>
          </Dialog.Content>
          <Dialog.Footer>
            <Button
              color="secondary"
              data-testid="edit-cover-cancel"
              isDisabled={isSaving}
              size="md"
              onPress={onCancel}>
              {t('label.cancel')}
            </Button>
            <Button
              color="primary"
              data-testid="edit-cover-save"
              isDisabled={!isDirty}
              isLoading={isSaving}
              size="md"
              onPress={handleSave}>
              {t('label.save')}
            </Button>
          </Dialog.Footer>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
};

export default EditCoverImageModal;
