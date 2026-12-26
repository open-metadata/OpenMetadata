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
import { Box, Button } from '@openmetadata/ui-core-components';
import { UploadCloud01 } from '@openmetadata/ui-core-components/icons';
import { useQueryClient } from '@tanstack/react-query';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { Folder } from '../../../../generated/entity/data/folder';
import { deleteFolder } from '../../../../rest/assetAPI';
import contextCenterClassBase from '../../../../utils/ContextCenterClassBase';
import {
  CONTEXT_CENTER_DOCUMENTS_COUNT_QUERY_KEY,
  CONTEXT_CENTER_MENU_DOCUMENTS_QUERY_KEY,
} from '../../../../utils/ContextCenterQueryKeys';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import ContextCenterHeader from '../../../ContextCenter/ContextCenterHeader/ContextCenterHeader.component';
import DeleteFolderButton from '../DeleteFolderButton/DeleteFolderButton';

interface DocumentsListHeaderProps {
  canCreate: boolean;
  canDelete: boolean;
  /** The folder the list is filtered to; the breadcrumb leads back out of it. */
  folder?: Folder;
  searchText: string;
  onSearch: (text: string) => void;
  onUpload: () => void;
}

const DocumentsListHeader: FC<DocumentsListHeaderProps> = ({
  canCreate,
  canDelete,
  folder,
  searchText,
  onSearch,
  onUpload,
}) => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const listPath = contextCenterClassBase.getDocumentsListPath();
  const documents = t('label.document-plural');
  const breadcrumbs = folder
    ? [{ label: documents, href: listPath }, { label: getEntityName(folder) }]
    : [{ label: documents }];

  const handleFolderDeleted = () => {
    navigate(listPath, { replace: true });
    [
      CONTEXT_CENTER_DOCUMENTS_COUNT_QUERY_KEY,
      CONTEXT_CENTER_MENU_DOCUMENTS_QUERY_KEY,
    ].forEach((queryKey) => void queryClient.invalidateQueries({ queryKey }));
  };

  return (
    <ContextCenterHeader
      actionsSlot={
        <Box align="center" gap={2}>
          {folder && canDelete ? (
            <DeleteFolderButton
              message={t('message.delete-entity-message', {
                entity: getEntityName(folder),
              })}
              name={getEntityName(folder)}
              onDelete={() => deleteFolder(folder.id)}
              onDeleted={handleFolderDeleted}
            />
          ) : null}
          {canCreate ? (
            <Button
              color="primary"
              iconLeading={UploadCloud01}
              size="sm"
              onPress={onUpload}>
              {t('label.upload-file')}
            </Button>
          ) : null}
        </Box>
      }
      breadcrumbs={breadcrumbs}
      searchPlaceholder={t('label.search-entity', { entity: documents })}
      searchQuery={searchText}
      subtitle={t('message.context-center-documents-subtitle')}
      title={folder ? getEntityName(folder) : documents}
      onSearch={onSearch}
    />
  );
};

export default DocumentsListHeader;
