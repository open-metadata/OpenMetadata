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
import { Trash01 } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { FC, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { showErrorToast, showSuccessToast } from '../../../../utils/ToastUtils';
import DeleteModal from '../../../common/DeleteModal/DeleteModal';

interface DeleteFolderButtonProps {
  /** What deleting this folder does, shown before it is confirmed. */
  message: string;
  name: string;
  /** Deletes the folder; a rejection is shown and leaves the dialog open. */
  onDelete: () => Promise<void>;
  onDeleted: () => void;
}

const DeleteFolderButton: FC<DeleteFolderButtonProps> = ({
  message,
  name,
  onDelete,
  onDeleted,
}) => {
  const { t } = useTranslation();
  const [isOpen, setIsOpen] = useState(false);
  const [isDeleting, setIsDeleting] = useState(false);

  const handleDelete = async () => {
    setIsDeleting(true);
    try {
      await onDelete();
      showSuccessToast(
        t('server.entity-deleted-successfully', { entity: t('label.folder') })
      );
      onDeleted();
    } catch (error) {
      showErrorToast(error as AxiosError);
      setIsDeleting(false);
    }
  };

  return (
    <>
      <Button
        color="tertiary-destructive"
        data-testid="delete-folder"
        iconLeading={Trash01}
        size="sm"
        onPress={() => setIsOpen(true)}>
        {t('label.delete-entity', { entity: t('label.folder') })}
      </Button>
      <DeleteModal
        entityTitle={name}
        isDeleting={isDeleting}
        message={message}
        open={isOpen}
        onCancel={() => setIsOpen(false)}
        onDelete={handleDelete}
      />
    </>
  );
};

export default DeleteFolderButton;
