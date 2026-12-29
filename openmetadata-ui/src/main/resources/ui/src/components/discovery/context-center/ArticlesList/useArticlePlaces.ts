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
import { SearchIndex } from '../../../../enums/search.enum';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { searchQueryPost } from '../../../../rest/searchAPI';
import { CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY } from '../../../../utils/ContextCenterQueryKeys';
import { getAllAncestorFqns, PagesByFqn } from './articlePlace.utils';

const NO_PAGES: PagesByFqn = new Map();

/** Posted, as the names of many nested pages do not fit in a URL. */
const readPages = async (fqns: string[]): Promise<PagesByFqn> => {
  const { hits } = await searchQueryPost({
    pageSize: fqns.length,
    query: '',
    queryFilter: {
      query: { bool: { must: [{ terms: { fullyQualifiedName: fqns } }] } },
    },
    searchIndex: SearchIndex.KNOWLEDGE_PAGE_INDEX,
  });

  return new Map(
    hits.hits
      .map(({ _source }) => _source as unknown as KnowledgePage)
      .map((page) => [page.fullyQualifiedName, page])
  );
};

/** The folders and articles the listed articles are inside of, read together for the whole page. */
export const useArticlePlaces = (
  articles: KnowledgePage[]
): PagesByFqn | undefined => {
  const fqns = getAllAncestorFqns(articles);
  const { data, isError } = useQuery({
    queryKey: [...CONTEXT_CENTER_MENU_ARTICLES_QUERY_KEY, 'places', fqns],
    queryFn: () => readPages(fqns),
    enabled: fqns.length > 0,
  });

  // Each article still names its own parent when the others cannot be read.
  return isError ? NO_PAGES : data;
};
