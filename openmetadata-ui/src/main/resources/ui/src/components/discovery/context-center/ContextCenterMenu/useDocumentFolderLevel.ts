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
import { useQuery } from '@tanstack/react-query';
import { useCallback, useState } from 'react';
import { FOLDER_PAGE_SIZE } from '../../../../constants/ContextCenter.constants';
import { ContextFile } from '../../../../generated/entity/data/contextFile';
import { Folder } from '../../../../generated/entity/data/folder';
import { listContextFiles, listFolders } from '../../../../rest/assetAPI';
import { MENU_FILES_SIZE } from '../../../../utils/ContextCenterMenuUtils';
import { CONTEXT_CENTER_MENU_DOCUMENTS_QUERY_KEY } from '../../../../utils/ContextCenterQueryKeys';

const NO_FOLDERS: Folder[] = [];
const NO_FILES: ContextFile[] = [];

/** The open document stays listed in its folder even when it is past the first few files. */
const withActiveFile = (
  files: ContextFile[],
  folderId?: string,
  activeFile?: ContextFile
): ContextFile[] => {
  const isInFolder = Boolean(folderId) && activeFile?.folder?.id === folderId;
  const isListed = files.some(({ id }) => id === activeFile?.id);

  return activeFile && isInFolder && !isListed ? [...files, activeFile] : files;
};

/** The folders and first few files directly inside a folder; the top level holds only folders. */
export const useDocumentFolderLevel = (
  folderId?: string,
  activeFile?: ContextFile
) => {
  const [folderLimit, setFolderLimit] = useState(FOLDER_PAGE_SIZE);

  const {
    data: folderPage,
    isLoadingError: haveFoldersFailed,
    isLoading: isLoadingFolders,
    refetch: refetchFolders,
  } = useQuery({
    queryKey: [
      ...CONTEXT_CENTER_MENU_DOCUMENTS_QUERY_KEY,
      'folders',
      folderId ?? 'root',
      folderLimit,
    ],
    queryFn: () =>
      listFolders({
        ...(folderId ? { parentId: folderId } : { root: true }),
        // `childrenCount` leaves subfolders out for some callers, so `children` is read as well.
        fields: 'childrenCount,children',
        limit: folderLimit,
      }),
    placeholderData: (previous) => previous,
  });

  const {
    data: filePage,
    isLoadingError: haveFilesFailed,
    isLoading: isLoadingFiles,
    refetch: refetchFiles,
  } = useQuery({
    queryKey: [...CONTEXT_CENTER_MENU_DOCUMENTS_QUERY_KEY, 'files', folderId],
    queryFn: () => listContextFiles({ folderId, limit: MENU_FILES_SIZE }),
    enabled: Boolean(folderId),
  });

  const folders = folderPage?.data ?? NO_FOLDERS;
  const files = filePage?.data ?? NO_FILES;
  const fileTotal = filePage?.paging.total ?? 0;

  return {
    folders,
    files: withActiveFile(files, folderId, activeFile),
    fileTotal,
    hasMoreFiles: fileTotal > files.length,
    hasMoreFolders: Boolean(folderPage?.paging.after),
    hasFailed: haveFoldersFailed || haveFilesFailed,
    isLoading: isLoadingFolders || isLoadingFiles,
    onRetry: () => {
      if (haveFoldersFailed) {
        void refetchFolders();
      }
      if (haveFilesFailed) {
        void refetchFiles();
      }
    },
    showMoreFolders: useCallback(
      () => setFolderLimit((limit) => limit + FOLDER_PAGE_SIZE),
      []
    ),
  };
};
