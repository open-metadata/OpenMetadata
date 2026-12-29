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

import { useInfiniteQuery } from '@tanstack/react-query';
import { useMemo } from 'react';
import { PageType } from '../../../../interface/knowledge-center.interface';
import { getListKnowledgePages } from '../../../../rest/knowledgeCenterAPI';
import { CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY } from '../../../../utils/ContextCenterQueryKeys';

const PAGE_SIZE = 100;

/** Every folder a person can see, read a page at a time. */
export const useArticleFolders = () => {
  const { data, fetchNextPage, hasNextPage, isFetching, isLoading } =
    useInfiniteQuery({
      queryKey: [...CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY, 'all-folders'],
      queryFn: ({ pageParam }) =>
        getListKnowledgePages({
          pageType: PageType.FOLDER,
          limit: PAGE_SIZE,
          after: pageParam,
        }),
      initialPageParam: undefined as string | undefined,
      getNextPageParam: ({ paging }) => paging.after,
    });
  const folders = useMemo(
    () => (data?.pages ?? []).flatMap((page) => page.data),
    [data]
  );

  return {
    folders,
    isLoading,
    loadMore: () => {
      if (hasNextPage && !isFetching) {
        void fetchNextPage();
      }
    },
  };
};
