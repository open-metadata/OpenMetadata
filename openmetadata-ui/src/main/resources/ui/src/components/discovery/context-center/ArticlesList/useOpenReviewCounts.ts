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
import { EntityType } from '../../../../enums/entity.enum';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';
import { getOpenReviewCounts } from '../../../../rest/inlineReviewAPI';
import { useReadOnReturn } from '../useReadOnReturn';

/** The open comments and suggestions of the listed articles, by article id. */
export const useOpenReviewCounts = (articles: KnowledgePage[]) => {
  const ids = articles.map(({ id }) => id);

  const { data, refetch } = useQuery({
    queryKey: ['openReviewCounts', ids],
    queryFn: () => getOpenReviewCounts(EntityType.KNOWLEDGE_PAGE, ids),
    enabled: ids.length > 0,
    select: (counts) =>
      Object.fromEntries(
        counts.map(({ entityId, count }) => [entityId, count])
      ),
  });
  // Comments are answered on the article's page, while the list stays mounted behind it.
  useReadOnReturn(() => ids.length > 0 && refetch());

  return data;
};
