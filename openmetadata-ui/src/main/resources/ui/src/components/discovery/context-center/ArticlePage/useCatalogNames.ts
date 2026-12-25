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

import { useQueries } from '@tanstack/react-query';
import { Node } from '@tiptap/pm/model';
import { uniqBy } from 'lodash';
import { useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { getCatalogItemId } from '../../../../rest/catalogItemAPI';
import { CatalogItemFacts } from '../../../BlockEditor/Extensions/ArticleBlocks/catalogItem.types';
import { getCatalogItemQuery } from '../../../BlockEditor/Extensions/ArticleBlocks/catalogItem.utils';
import { CatalogName, CatalogReference } from './articleMarkdown.types';
import { findCatalogItems } from './catalogBlocks.utils';
import { toNamed } from './readMarkdown.utils';

/** How long someone stops typing before a name is looked up. */
const LOOKUP_DELAY = 400;

const toKey = ({ kind, fqn }: CatalogReference) => `${toNamed(kind)} ${fqn}`;

/** The names of the items an article shows, and the items behind names someone typed. */
export const useCatalogNames = (doc?: Node) => {
  const { t } = useTranslation();
  const [wanted, setWanted] = useState<CatalogReference[]>([]);
  const [asked, setAsked] = useState<CatalogReference[]>([]);
  const items = useMemo(() => findCatalogItems(doc), [doc]);

  useEffect(() => {
    const timer = setTimeout(() => setAsked(wanted), LOOKUP_DELAY);

    return () => clearTimeout(timer);
  }, [wanted]);

  const shown = useQueries({
    queries: items.map(({ kind, id }) => getCatalogItemQuery(kind, id, t)),
    combine: (results) => ({
      names: results.map(
        ({ data }) => (data as CatalogItemFacts | undefined)?.fqn
      ),
    }),
  });
  const found = useQueries({
    queries: asked.map(({ kind, fqn }) => ({
      queryKey: ['catalogItemId', toNamed(kind), fqn],
      queryFn: () => getCatalogItemId(toNamed(kind), fqn),
      retry: false,
    })),
    combine: (results) => ({
      ids: results.map(({ data }) => data),
      isDone: results.map(({ isFetched }) => isFetched),
    }),
  });

  const names = useMemo(
    () => [
      ...items.flatMap((item, index): CatalogName[] => {
        const fqn = shown.names[index];

        return fqn ? [{ ...item, fqn }] : [];
      }),
      ...asked.flatMap((reference, index): CatalogName[] => {
        const id = found.ids[index];

        return id ? [{ ...reference, id }] : [];
      }),
    ],
    [asked, found.ids, items, shown.names]
  );

  /** Whether a name was looked up and is not in the catalog. */
  const isUnknown = (fqn: string) =>
    asked.some(
      (reference, index) => reference.fqn === fqn && found.isDone[index]
    );

  const lookUp = (references: CatalogReference[]) => {
    const next = uniqBy(references, toKey);
    if (next.map(toKey).join('\n') !== wanted.map(toKey).join('\n')) {
      setWanted(next);
    }
  };

  return { names, isUnknown, lookUp };
};
