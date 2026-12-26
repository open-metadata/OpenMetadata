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
import { useCallback, useMemo, useState } from 'react';
import { KnowledgePage } from '../../../../interface/knowledge-center.interface';

/** The articles picked on the page that is shown; one that left the page is not picked any more. */
export const useArticleSelection = (articles: KnowledgePage[]) => {
  const [selectedIds, setSelectedIds] = useState<ReadonlySet<string>>(
    new Set()
  );
  const selected = useMemo(
    () => articles.filter(({ id }) => selectedIds.has(id)),
    [articles, selectedIds]
  );

  const toggle = useCallback(
    (id: string) =>
      setSelectedIds((current) => {
        const next = new Set(current);
        if (!next.delete(id)) {
          next.add(id);
        }

        return next;
      }),
    []
  );
  const clear = useCallback(() => setSelectedIds(new Set()), []);
  const isAllSelected =
    articles.length > 0 && selected.length === articles.length;
  const toggleAll = () =>
    setSelectedIds(new Set(isAllSelected ? [] : articles.map(({ id }) => id)));

  return { clear, isAllSelected, selected, selectedIds, toggle, toggleAll };
};

export type ArticleSelection = ReturnType<typeof useArticleSelection>;
