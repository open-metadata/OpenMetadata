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
  Input,
  Modal,
  ModalOverlay,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { BusinessProcess } from '../../../../generated/entity/data/businessProcess';
import { createBusinessProcess } from '../../../../rest/businessProcessAPI';
import { showErrorToast } from '../../../../utils/ToastUtils';

interface AddBusinessProcessModalProps {
  onClose: () => void;
  onCreated: (businessProcess: BusinessProcess) => void;
}

const AddBusinessProcessModal = ({
  onClose,
  onCreated,
}: AddBusinessProcessModalProps) => {
  const { t } = useTranslation();
  const [name, setName] = useState('');
  const [displayName, setDisplayName] = useState('');
  const [isSaving, setIsSaving] = useState(false);

  const handleCreate = async () => {
    setIsSaving(true);
    try {
      onCreated(
        await createBusinessProcess({
          name: name.trim(),
          displayName: displayName.trim() || undefined,
        })
      );
    } catch (error) {
      showErrorToast(error as AxiosError);
      setIsSaving(false);
    }
  };

  return (
    <ModalOverlay
      isDismissable
      isOpen
      onOpenChange={(open) => !open && onClose()}>
      <Modal>
        <Dialog
          showCloseButton
          data-testid="add-business-process-dialog"
          dividers="scroll"
          title={t('label.add-entity', { entity: t('label.process') })}
          onClose={onClose}>
          <Dialog.Content>
            <Input
              isRequired
              data-testid="business-process-name"
              label={t('label.name')}
              value={name}
              onChange={setName}
            />
            <Input
              data-testid="business-process-display-name"
              label={t('label.display-name')}
              value={displayName}
              onChange={setDisplayName}
            />
          </Dialog.Content>
          <Dialog.Footer>
            <Button color="secondary" onPress={onClose}>
              {t('label.cancel')}
            </Button>
            <Button
              color="primary"
              data-testid="save-business-process"
              isDisabled={!name.trim()}
              isLoading={isSaving}
              onPress={handleCreate}>
              {t('label.create')}
            </Button>
          </Dialog.Footer>
        </Dialog>
      </Modal>
    </ModalOverlay>
  );
};

export default AddBusinessProcessModal;
