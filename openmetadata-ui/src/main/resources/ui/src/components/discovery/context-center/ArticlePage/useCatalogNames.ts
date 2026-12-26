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
import { getCatalogItemId } from '../../../../rest/catalogItemAPI';
import { isMissingOrClosed } from '../../../../utils/APIUtils';
import { CatalogItemFacts } from '../../../BlockEditor/Extensions/ArticleBlocks/catalogItem.types';
import {
  getCatalogItemQuery,
  getItemPath,
  getItemType,
} from '../../../BlockEditor/Extensions/ArticleBlocks/catalogItem.utils';
import { CatalogName, CatalogReference } from './articleMarkdown.types';
import { findCatalogItems } from './catalogBlocks.utils';

/** How long someone stops typing before a name is looked up. */
const LOOKUP_DELAY = 400;

const toKey = (reference: CatalogReference) =>
  `${getItemType(reference)} ${reference.fqn}`;

/** The names of the items an article shows, and the items behind names someone typed. */
export const useCatalogNames = (doc?: Node) => {
  const [wanted, setWanted] = useState<CatalogReference[]>([]);
  const [asked, setAsked] = useState<CatalogReference[]>([]);
  const items = useMemo(() => findCatalogItems(doc), [doc]);

  useEffect(() => {
    const timer = setTimeout(() => setAsked(wanted), LOOKUP_DELAY);

    return () => clearTimeout(timer);
  }, [wanted]);

  const shown = useQueries({
    queries: items.map(getCatalogItemQuery),
    combine: (results) => ({
      names: results.map(
        ({ data }) => (data as CatalogItemFacts | undefined)?.fqn
      ),
    }),
  });
  const found = useQueries({
    queries: asked.map((reference) => ({
      queryKey: ['catalogItemId', getItemType(reference), reference.fqn],
      queryFn: () =>
        getCatalogItemId(getItemPath(getItemType(reference)), reference.fqn),
      retry: false,
    })),
    combine: (results) => ({
      ids: results.map(({ data }) => data),
      isMissing: results.map(({ error }) => isMissingOrClosed(error)),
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
      (reference, index) => reference.fqn === fqn && found.isMissing[index]
    );

  const lookUp = (references: CatalogReference[]) => {
    const next = uniqBy(references, toKey);
    if (next.map(toKey).join('\n') !== wanted.map(toKey).join('\n')) {
      setWanted(next);
    }
  };

  return { names, isUnknown, lookUp };
};
