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
import { useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { useCallback, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ContextFile } from '../../../../generated/entity/data/contextFile';
import { BulkOperationResult } from '../../../../generated/type/bulkOperationResult';
import {
  bulkDeleteDriveFiles,
  bulkMoveFilesToFolder,
  deleteDriveFile,
  downloadDriveFiles,
} from '../../../../rest/assetAPI';
import { downloadBlob } from '../../../../utils/ContextCenterPureUtils';
import {
  CONTEXT_CENTER_ARCHIVE_COUNT_QUERY_KEY,
  CONTEXT_CENTER_DOCUMENTS_COUNT_QUERY_KEY,
  CONTEXT_CENTER_MENU_DOCUMENTS_QUERY_KEY,
} from '../../../../utils/ContextCenterQueryKeys';
import { showErrorToast, showSuccessToast } from '../../../../utils/ToastUtils';
import { getSuccessfulIds } from '../../../ContextCenter/DocumentsView/documentsList.utils';

interface DocumentActionsOptions {
  /** The folder the list shows; a document moved elsewhere leaves the list. */
  folderId?: string;
  selectedIds: Set<string>;
  onClearSelection: () => void;
  /** Reads the list again; the given documents are no longer part of it. */
  onChanged: (removedIds?: string[]) => void;
}

/** What a person can do to the listed documents, one at a time or to the whole selection. */
export const useDocumentActions = ({
  folderId,
  selectedIds,
  onClearSelection,
  onChanged,
}: DocumentActionsOptions) => {
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  const [fileToDelete, setFileToDelete] = useState<ContextFile>();
  const [isBulkDeleteOpen, setIsBulkDeleteOpen] = useState(false);
  const [isDeleting, setIsDeleting] = useState(false);

  const refresh = useCallback(
    (removedIds?: string[]) => {
      [
        CONTEXT_CENTER_ARCHIVE_COUNT_QUERY_KEY,
        CONTEXT_CENTER_DOCUMENTS_COUNT_QUERY_KEY,
        CONTEXT_CENTER_MENU_DOCUMENTS_QUERY_KEY,
      ].forEach((queryKey) => void queryClient.invalidateQueries({ queryKey }));
      onChanged(removedIds);
    },
    [onChanged, queryClient]
  );

  const reportBulkResult = useCallback(
    (result: BulkOperationResult, successKey: string, errorKey: string) => {
      const entity = t('label.document-plural');
      if (getSuccessfulIds(result).size > 0) {
        showSuccessToast(t(successKey, { entity }));
      }
      if (result.numberOfRowsFailed) {
        showErrorToast(t(errorKey, { entity }));
      }
    },
    [t]
  );

  const confirmDelete = async () => {
    if (fileToDelete) {
      setIsDeleting(true);
      try {
        await deleteDriveFile(fileToDelete.id, false);
        showSuccessToast(
          t('server.entity-deleted-success', { entity: t('label.document') })
        );
        setFileToDelete(undefined);
        refresh([fileToDelete.id]);
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setIsDeleting(false);
      }
    }
  };

  const confirmBulkDelete = async () => {
    setIsDeleting(true);
    try {
      const result = await bulkDeleteDriveFiles([...selectedIds], false);
      reportBulkResult(
        result,
        'server.entity-deleted-success',
        'server.delete-entity-error'
      );
      setIsBulkDeleteOpen(false);
      onClearSelection();
      refresh([...getSuccessfulIds(result)]);
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setIsDeleting(false);
    }
  };

  const bulkMove = async (targetFolderId: string) => {
    try {
      const result = await bulkMoveFilesToFolder(
        [...selectedIds],
        targetFolderId
      );
      reportBulkResult(
        result,
        'message.entity-moved-successfully',
        'server.move-entity-error'
      );
      onClearSelection();
      const hasLeft = Boolean(folderId) && folderId !== targetFolderId;
      refresh(hasLeft ? [...getSuccessfulIds(result)] : undefined);
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  const bulkDownload = async () => {
    try {
      downloadBlob(
        await downloadDriveFiles([...selectedIds]),
        'context-center-documents.zip'
      );
      onClearSelection();
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  const handleMoved = (file: ContextFile, targetFolderId: string | null) =>
    refresh(folderId && folderId !== targetFolderId ? [file.id] : undefined);

  return {
    bulkDownload,
    bulkMove,
    confirmBulkDelete,
    confirmDelete,
    fileToDelete,
    handleMoved,
    isBulkDeleteOpen,
    isDeleting,
    refresh,
    setFileToDelete,
    setIsBulkDeleteOpen,
  };
};
