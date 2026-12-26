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
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import DeleteModal from '../../../common/DeleteModal/DeleteModal';
import { getBulkDeleteLabels } from '../../../ContextCenter/DocumentsView/documentsList.utils';
import { useDocumentActions } from './useDocumentActions';

interface DocumentDeleteModalsProps {
  actions: ReturnType<typeof useDocumentActions>;
  selectedCount: number;
}

/** Asks before one document, or the selected ones, are archived. */
const DocumentDeleteModals: FC<DocumentDeleteModalsProps> = ({
  actions,
  selectedCount,
}) => {
  const { t } = useTranslation();
  const { fileToDelete, isBulkDeleteOpen, isDeleting } = actions;
  const bulkLabels = getBulkDeleteLabels(selectedCount, t);

  return (
    <>
      {fileToDelete ? (
        <DeleteModal
          open
          entityTitle={getEntityName(fileToDelete)}
          isDeleting={isDeleting}
          message={t('message.soft-delete-archive-message', {
            entity: t('label.document').toLowerCase(),
          })}
          onCancel={() => actions.setFileToDelete(undefined)}
          onDelete={actions.confirmDelete}
        />
      ) : null}
      <DeleteModal
        entityTitle={bulkLabels.entityTitle}
        isDeleting={isDeleting}
        message={bulkLabels.message}
        open={isBulkDeleteOpen}
        onCancel={() => actions.setIsBulkDeleteOpen(false)}
        onDelete={actions.confirmBulkDelete}
      />
    </>
  );
};

export default DocumentDeleteModals;
