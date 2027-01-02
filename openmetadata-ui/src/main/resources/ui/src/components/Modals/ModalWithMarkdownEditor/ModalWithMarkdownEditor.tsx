/*
 *  Copyright 2022 Collate.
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
  Button,
  Dialog,
  Modal,
  ModalOverlay,
  Typography,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { FunctionComponent, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { removeAttachmentsWithoutUrl } from '../../../utils/StringUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import DescriptionDraftActions from '../../common/DescriptionDraftActions/DescriptionDraftActions';
import { KeyDownStopPropagationWrapper } from '../../common/KeyDownStopPropagationWrapper/KeyDownStopPropagationWrapper';
import RichTextEditor from '../../common/RichTextEditor/RichTextEditor';
import { EditorContentRef } from '../../common/RichTextEditor/RichTextEditor.interface';
import { ModalWithMarkdownEditorProps } from './ModalWithMarkdownEditor.interface';

export const ModalWithMarkdownEditor: FunctionComponent<
  ModalWithMarkdownEditorProps
> = ({
  header,
  placeholder,
  value,
  onSave,
  onCancel,
  visible,
  draftTarget,
}: ModalWithMarkdownEditorProps) => {
  const { t } = useTranslation();
  const [isLoading, setIsLoading] = useState<boolean>(false);

  const markdownRef = useRef<EditorContentRef>({} as EditorContentRef);

  const handleSaveData = async () => {
    if (markdownRef.current) {
      setIsLoading(true);
      try {
        const content = markdownRef.current?.getEditorContent?.()?.trim() ?? '';
        await onSave?.(removeAttachmentsWithoutUrl(content));
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setIsLoading(false);
      }
    }
  };

  return (
    <ModalOverlay
      data-testid="markdown-editor"
      isDismissable={false}
      isOpen={visible}
      onOpenChange={(isOpen) => !isOpen && onCancel?.()}>
      <Modal>
        <Dialog
          aria-label={header}
          className="description-markdown-editor"
          panelClassName="tw:max-w-[90vw]!">
          <Dialog.Header className="tw:border-b tw:border-subtle tw:pb-5">
            <Box align="center" gap={3} justify="between">
              <Typography
                as="h4"
                className="tw:text-primary"
                data-testid="header"
                size="text-md"
                weight="semibold">
                {header}
              </Typography>
              {draftTarget?.entityFqn && (
                <DescriptionDraftActions
                  currentDescription={value ?? ''}
                  target={draftTarget}
                  onDraft={(markdown) =>
                    markdownRef.current?.setEditorContent(markdown)
                  }
                />
              )}
            </Box>
          </Dialog.Header>
          <Dialog.Content className="tw:max-h-none tw:pb-5">
            <KeyDownStopPropagationWrapper>
              <RichTextEditor
                autofocus
                initialValue={value}
                placeHolder={placeholder}
                ref={markdownRef}
              />
            </KeyDownStopPropagationWrapper>
          </Dialog.Content>
          <Dialog.Footer className="tw:mt-0">
            <KeyDownStopPropagationWrapper>
              <Box gap={3}>
                <Button
                  color="secondary"
                  data-testid="cancel"
                  isDisabled={isLoading}
                  onPress={onCancel}>
                  {t('label.cancel')}
                </Button>
                <Button
                  color="primary"
                  data-testid="save"
                  isLoading={isLoading}
                  onPress={handleSaveData}>
                  {t('label.save')}
                </Button>
              </Box>
            </KeyDownStopPropagationWrapper>
          </Dialog.Footer>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
};
