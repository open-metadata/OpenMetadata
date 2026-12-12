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

import { AxiosError } from 'axios';
import {
  Dispatch,
  SetStateAction,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { FOLDER_FILES_PAGE_SIZE } from '../../../constants/ContextCenter.constants';
import type { ContextFile } from '../../../generated/entity/data/contextFile';
import { Folder } from '../../../generated/entity/data/folder';
import {
  DocumentFileFilter,
  getFolderMatchCounts,
  listFolderFiles,
} from '../../../rest/assetAPI';
import { showErrorToast } from '../../../utils/ToastUtils';

/** One folder's loaded files in the tree. */
export interface FolderFilesState {
  files: ContextFile[];
  after?: string;
  isExpanded: boolean;
  isLoadingMore: boolean;
}

interface UseFolderTreeFilterArgs {
  fileFilter?: DocumentFileFilter;
  folders: Folder[];
  selectedFolderId?: string;
  expandedKeys: Set<string>;
  hasMoreFolders: boolean;
  isLoadingMoreFolders: boolean;
  onLoadMoreFolders?: () => void;
  totalFolderCount?: number;
  totalFileCount: number;
  setFolderFilesState: Dispatch<SetStateAction<Map<string, FolderFilesState>>>;
}

/**
 * Makes the Documents folder tree follow the active filters and search. The search server does
 * the filtering: one aggregation on folder.id gives each folder's match count, and folder reads go
 * through {@link listFolderFiles} with the same filter.
 */
export const useFolderTreeFilter = ({
  fileFilter,
  folders,
  selectedFolderId,
  expandedKeys,
  hasMoreFolders,
  isLoadingMoreFolders,
  onLoadMoreFolders,
  totalFolderCount,
  totalFileCount,
  setFolderFilesState,
}: UseFolderTreeFilterArgs) => {
  const [matchCounts, setMatchCounts] = useState<{
    counts: Map<string, number>;
    total: number;
    isTruncated: boolean;
  }>();
  // A failed count falls back to the whole tree rather than leaving it loading.
  const [hasCountError, setHasCountError] = useState(false);
  // Reads made under an earlier filter must not land in the tree of the current one.
  const fileFilterRef = useRef<DocumentFileFilter | undefined>(fileFilter);
  const filterGenerationRef = useRef(0);
  fileFilterRef.current = fileFilter;
  const filterKey = JSON.stringify(fileFilter ?? null);

  const refreshMatchCounts = useCallback(() => {
    const filter = fileFilterRef.current;
    if (!filter) {
      return;
    }
    const generation = filterGenerationRef.current;
    getFolderMatchCounts(filter)
      .then(
        (counts) =>
          generation === filterGenerationRef.current && setMatchCounts(counts)
      )
      .catch((err) => {
        showErrorToast(err as AxiosError);
        generation === filterGenerationRef.current && setHasCountError(true);
      });
  }, []);

  // A new filter starts the tree over: fresh counts, and expanded folders read again under it.
  useEffect(() => {
    filterGenerationRef.current += 1;
    const generation = filterGenerationRef.current;
    setFolderFilesState(new Map());
    setMatchCounts(undefined);
    setHasCountError(false);
    refreshMatchCounts();
    expandedKeys.forEach((folderId) => {
      // eslint-disable-next-line openmetadata-imports/no-api-calls-in-iteration -- one read per expanded folder
      listFolderFiles(folderId, FOLDER_FILES_PAGE_SIZE, fileFilter)
        .then((response) => {
          if (generation === filterGenerationRef.current) {
            setFolderFilesState((prev) =>
              new Map(prev).set(folderId, {
                files: response.data,
                after: response.after,
                isExpanded: false,
                isLoadingMore: false,
              })
            );
          }
        })
        .catch((err) => showErrorToast(err as AxiosError));
    });
    // Only a changed filter restarts the tree; expanding a folder reads it on its own.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [filterKey]);

  // Counts that stop at the aggregation cap cannot say which folders hold no match, so the tree
  // then keeps every folder (ADR:2026-12-07-the-filtered-documents-tree-counts-up-to-1000-folders).
  const folderMatches = matchCounts?.isTruncated ? undefined : matchCounts;

  // While filtering, a folder shows only if it holds matches (or is the one selected), with its
  // match count in place of its total.
  const visibleFolders = useMemo(
    () =>
      folderMatches
        ? folders
            .filter(
              (folder) =>
                folderMatches.counts.has(folder.id) ||
                folder.id === selectedFolderId
            )
            .map((folder) => ({
              ...folder,
              childrenCount: folderMatches.counts.get(folder.id) ?? 0,
            }))
        : folders,
    [folders, folderMatches, selectedFolderId]
  );

  // Matches can sit in folders past the loaded page, and a short filtered tree never scrolls.
  useEffect(() => {
    const loadedIds = new Set(folders.map((folder) => folder.id));
    const hasUnloadedMatch = [...(folderMatches?.counts.keys() ?? [])].some(
      (folderId) => !loadedIds.has(folderId)
    );
    if (hasUnloadedMatch && hasMoreFolders && !isLoadingMoreFolders) {
      onLoadMoreFolders?.();
    }
  }, [
    folderMatches,
    folders,
    hasMoreFolders,
    isLoadingMoreFolders,
    onLoadMoreFolders,
  ]);

  return {
    fileFilterRef,
    filterGenerationRef,
    visibleFolders,
    // The header counts what the tree shows: matches while filtering, everything otherwise.
    folderCount: folderMatches
      ? visibleFolders.length
      : totalFolderCount ?? folders.length,
    fileCount: matchCounts?.total ?? totalFileCount,
    isCountsLoading: Boolean(fileFilter) && !matchCounts && !hasCountError,
    refreshMatchCounts,
  };
};
