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
  Button,
  Dialog,
  Modal,
  ModalOverlay,
  Typography,
} from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';

interface BusinessProcessDeleteDialogProps {
  name: string;
  isDeleting: boolean;
  onConfirm: () => void;
  onClose: () => void;
}

const BusinessProcessDeleteDialog = ({
  name,
  isDeleting,
  onConfirm,
  onClose,
}: BusinessProcessDeleteDialogProps) => {
  const { t } = useTranslation();

  return (
    <ModalOverlay
      isDismissable
      isOpen
      onOpenChange={(open) => !open && onClose()}>
      <Modal>
        <Dialog
          showCloseButton
          data-testid="business-process-delete-dialog"
          title={t('label.delete')}
          onClose={onClose}>
          <Dialog.Content>
            <Typography as="p" size="text-sm">
              {t('message.business-process-delete-confirm', { name })}
            </Typography>
          </Dialog.Content>
          <Dialog.Footer>
            <Button
              color="secondary"
              data-testid="business-process-delete-cancel"
              onPress={onClose}>
              {t('label.cancel')}
            </Button>
            <Button
              color="primary-destructive"
              data-testid="business-process-delete-confirm"
              isLoading={isDeleting}
              onPress={onConfirm}>
              {t('label.delete')}
            </Button>
          </Dialog.Footer>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
};

export default BusinessProcessDeleteDialog;
