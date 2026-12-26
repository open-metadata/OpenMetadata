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
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { useCallback, useMemo } from 'react';
import { ContextMemory } from '../../../../generated/entity/context/contextMemory';
import { ContextFile } from '../../../../generated/entity/data/contextFile';
import {
  getContextFileById,
  getContextFileText,
  searchContextFilePassages,
} from '../../../../rest/assetAPI';
import { isLoadFailure } from '../../../../utils/APIUtils';
import { CONTEXT_CENTER_DOCUMENT_QUERY_KEY } from '../../../../utils/ContextCenterQueryKeys';
import {
  DocumentPageState,
  findPassageRange,
  getDocumentPageState,
} from './documentPage.utils';

const PROCESSING_POLL_MS = 5000;

/** The file a page shows, read again while it is being processed. */
export const useDocument = (id: string) => {
  const queryClient = useQueryClient();
  const queryKey = useMemo(
    () => [...CONTEXT_CENTER_DOCUMENT_QUERY_KEY, id],
    [id]
  );
  const {
    data: file,
    error,
    isLoading,
    refetch,
  } = useQuery<ContextFile, AxiosError>({
    queryKey,
    queryFn: () => getContextFileById(id),
    refetchInterval: ({ state }) =>
      state.data &&
      getDocumentPageState(state.data) === DocumentPageState.Processing
        ? PROCESSING_POLL_MS
        : false,
  });

  const setFile = useCallback(
    (updated: ContextFile) => queryClient.setQueryData(queryKey, updated),
    [queryClient, queryKey]
  );

  // A write answers with stored fields only, so what the read computed is kept.
  const setStoredFile = useCallback(
    (updated: ContextFile) =>
      queryClient.setQueryData<ContextFile>(
        queryKey,
        (current) =>
          current && {
            ...updated,
            folder: current.folder,
            memoryCount: current.memoryCount,
            neverExtracted: current.neverExtracted,
          }
      ),
    [queryClient, queryKey]
  );

  return {
    file,
    isLoading,
    /** Set when the file could not be read, to try that again. */
    retry: isLoadFailure(error) && !file ? () => void refetch() : undefined,
    setFile,
    setStoredFile,
  };
};

/** The text agents read from a file, and where the selected memory's passage sits in it. */
export const useDocumentText = (file: ContextFile, memory?: ContextMemory) => {
  const queryKey = [
    ...CONTEXT_CENTER_DOCUMENT_QUERY_KEY,
    file.id,
    'text',
    file.headContentId,
  ];
  const isReadable = getDocumentPageState(file) === DocumentPageState.Processed;
  const {
    data: text,
    isError: hasFailed,
    isLoading,
    refetch: reload,
  } = useQuery({
    queryKey,
    queryFn: () => getContextFileText(file.id),
    enabled: isReadable,
  });

  const passageQuery = memory?.answer ?? memory?.title;
  const { data: passage, isFetching: isFindingPassage } = useQuery({
    queryKey: [...queryKey, 'passage', memory?.id],
    queryFn: async () => {
      const { passages } = await searchContextFilePassages(
        file.id,
        passageQuery ?? '',
        1
      );

      // React Query stores no undefined, and "none found" is an answer worth keeping.
      return passages[0]?.text ?? null;
    },
    enabled: isReadable && Boolean(passageQuery),
    // Passage search needs embeddings; without them the text still shows, unmarked.
    retry: false,
  });

  const passageRange = useMemo(
    () => (text && passage ? findPassageRange(text, passage) : undefined),
    [passage, text]
  );

  return { text, hasFailed, isLoading, isFindingPassage, passageRange, reload };
};
