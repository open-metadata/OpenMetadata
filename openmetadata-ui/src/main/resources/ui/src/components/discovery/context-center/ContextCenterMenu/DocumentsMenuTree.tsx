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
import { Tree } from '@openmetadata/ui-core-components';
import { useQuery } from '@tanstack/react-query';
import { FC, useEffect } from 'react';
import type { Selection } from 'react-aria-components';
import { useTranslation } from 'react-i18next';
import { useLocation } from 'react-router-dom';
import { Folder } from '../../../../generated/entity/data/folder';
import { useContextCenterMenuStore } from '../../../../hooks/useContextCenterMenuStore';
import { getContextFileById } from '../../../../rest/assetAPI';
import contextCenterClassBase from '../../../../utils/ContextCenterClassBase';
import {
  getActiveDocumentId,
  getFolderKey,
  getFqnChain,
  MENU_LIST_PARAMS,
} from '../../../../utils/ContextCenterMenuUtils';
import { CONTEXT_CENTER_MENU_DOCUMENTS_QUERY_KEY } from '../../../../utils/ContextCenterQueryKeys';
import DocumentFolderLevel from './DocumentFolderLevel';

export interface DocumentsMenuTreeProps {
  /** Whether the person may add folders and files; the + is hidden without it. */
  canCreate: boolean;
  onUpload: (folder: Folder) => void;
}

const DocumentsMenuTree: FC<DocumentsMenuTreeProps> = ({
  canCreate,
  onUpload,
}) => {
  const { t } = useTranslation();
  const { pathname, search } = useLocation();
  const expandedKeys = useContextCenterMenuStore(
    (state) => state.expandedKeys.documents
  );
  const setExpandedKeys = useContextCenterMenuStore(
    (state) => state.setExpandedKeys
  );
  const expandKeys = useContextCenterMenuStore((state) => state.expandKeys);

  const activeDocumentId = getActiveDocumentId(pathname);
  const { data: activeFile } = useQuery({
    queryKey: [
      ...CONTEXT_CENTER_MENU_DOCUMENTS_QUERY_KEY,
      'active',
      activeDocumentId,
    ],
    queryFn: () => getContextFileById(activeDocumentId ?? ''),
    enabled: Boolean(activeDocumentId),
  });
  const activeFolderFqn = activeFile?.folder?.fullyQualifiedName;

  // Opening a document opens the tree down to its folder once; the person can close it afterwards.
  useEffect(() => {
    if (activeFolderFqn) {
      expandKeys('documents', getFqnChain(activeFolderFqn).map(getFolderKey));
    }
  }, [activeFolderFqn, expandKeys]);

  const activeFolderId =
    pathname === contextCenterClassBase.getDocumentsListPath()
      ? new URLSearchParams(search).get(MENU_LIST_PARAMS.FOLDER) ?? undefined
      : undefined;

  return (
    <Tree
      aria-label={t('label.document-plural')}
      data-testid="documents-menu-tree"
      expandedKeys={new Set(expandedKeys)}
      selectionMode="none"
      onExpandedChange={(keys: Selection) => {
        if (keys !== 'all') {
          setExpandedKeys('documents', Array.from(keys).map(String));
        }
      }}>
      <DocumentFolderLevel
        activeFile={activeFile}
        activeFolderId={activeFolderId}
        canCreate={canCreate}
        onUpload={onUpload}
      />
    </Tree>
  );
};

export default DocumentsMenuTree;
