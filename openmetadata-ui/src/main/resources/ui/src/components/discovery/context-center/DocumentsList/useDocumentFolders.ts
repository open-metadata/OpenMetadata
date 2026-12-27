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
  useInfiniteQuery,
  useQuery,
  useQueryClient,
} from '@tanstack/react-query';
import { useMemo } from 'react';
import { getFolderById, listFolders } from '../../../../rest/assetAPI';
import { isLoadFailure, isMissingOrClosed } from '../../../../utils/APIUtils';
import { CONTEXT_CENTER_MENU_DOCUMENTS_QUERY_KEY } from '../../../../utils/ContextCenterQueryKeys';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import { FolderOption } from '../../../ContextCenter/DocumentsView/DocumentsView.interface';

/** The folder the Documents list is filtered to. */
export const useSelectedFolder = (folderId?: string) => {
  const {
    data: folder,
    error,
    refetch,
  } = useQuery({
    queryKey: [...CONTEXT_CENTER_MENU_DOCUMENTS_QUERY_KEY, 'folder', folderId],
    queryFn: () => getFolderById(folderId ?? ''),
    enabled: Boolean(folderId),
  });

  return {
    folder: folderId ? folder : undefined,
    /** It was deleted, or is closed to the reader. */
    isMissing: Boolean(folderId) && isMissingOrClosed(error),
    /** Set when it could not be read, to try that again. */
    retry: isLoadFailure(error) && !folder ? () => void refetch() : undefined,
  };
};

/** Every folder a document can be moved to, read a page at a time as the picker scrolls. */
export const useMoveTargets = () => {
  const queryClient = useQueryClient();
  const queryKey = [...CONTEXT_CENTER_MENU_DOCUMENTS_QUERY_KEY, 'move-targets'];
  const { data, fetchNextPage, hasNextPage, isFetchingNextPage } =
    useInfiniteQuery({
      queryKey,
      queryFn: ({ pageParam }) => listFolders({ after: pageParam }),
      initialPageParam: undefined as string | undefined,
      getNextPageParam: ({ paging }) => paging.after,
    });

  const folders = useMemo<FolderOption[]>(
    () =>
      (data?.pages ?? []).flatMap((page) =>
        page.data.map((folder) => ({
          id: folder.id,
          name: getEntityName(folder),
        }))
      ),
    [data]
  );

  return {
    folders,
    hasMoreFolders: hasNextPage,
    isLoadingMoreFolders: isFetchingNextPage,
    loadMoreFolders: () => {
      if (hasNextPage && !queryClient.isFetching({ queryKey })) {
        void fetchNextPage();
      }
    },
  };
};
