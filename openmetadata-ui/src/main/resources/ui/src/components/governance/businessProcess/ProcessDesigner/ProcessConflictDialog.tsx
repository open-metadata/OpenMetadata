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

/** what moved on since the designer loaded it: the draft's document, or the draft's links */
export type Conflict = 'draft' | 'links';

const MESSAGES: Record<Conflict, string> = {
  draft: 'message.business-process-saved-by-someone-else',
  links: 'message.business-process-links-changed-by-someone-else',
};

interface ProcessConflictDialogProps {
  conflict: Conflict;
  /** offered when someone saved over the draft; when only the links moved on, the user's diagram is saved */
  onDownloadMine: () => void;
  onReload: () => void;
  onClose: () => void;
}

const ProcessConflictDialog = ({
  conflict,
  onDownloadMine,
  onReload,
  onClose,
}: ProcessConflictDialogProps) => {
  const { t } = useTranslation();

  return (
    <ModalOverlay isOpen onOpenChange={(open) => !open && onClose()}>
      <Modal>
        <Dialog
          showCloseButton
          data-testid="business-process-conflict-dialog"
          onClose={onClose}>
          <Dialog.Content>
            <Typography as="p" size="text-sm">
              {t(MESSAGES[conflict])}
            </Typography>
          </Dialog.Content>
          <Dialog.Footer>
            {conflict === 'draft' && (
              <Button
                color="secondary"
                data-testid="business-process-download-mine"
                onPress={onDownloadMine}>
                {t('label.download-my-version')}
              </Button>
            )}
            <Button
              color="primary"
              data-testid="business-process-reload"
              onPress={onReload}>
              {t('label.reload')}
            </Button>
          </Dialog.Footer>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
};

export default ProcessConflictDialog;
