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

import { Node, Schema } from '@tiptap/pm/model';
import { getCatalogItemId } from '../../../../rest/catalogItemAPI';
import {
  getItemPath,
  getItemType,
} from '../../../BlockEditor/Extensions/ArticleBlocks/catalogItem.utils';
import { CatalogName, CatalogReference } from './articleMarkdown.types';
import { createMarkdownReader } from './readMarkdown.utils';

const findNames = async (missing: CatalogReference[]) => {
  const names = await Promise.allSettled(
    missing.map(
      async (reference): Promise<CatalogName> => ({
        ...reference,
        id: await getCatalogItemId(
          getItemPath(getItemType(reference)),
          reference.fqn
        ),
      })
    )
  );

  return names.flatMap((name) =>
    name.status === 'fulfilled' ? [name.value] : []
  );
};

/** Reads Markdown, or a piece of it, as blocks. What names nothing in the catalog stays as text. */
export const readNamedMarkdown = async (
  schema: Schema,
  source: string,
  isPiece = false
): Promise<Node> => {
  const read = (names: CatalogName[]) =>
    createMarkdownReader({ schema, names, images: new Map() })(source, isPiece);
  const { doc, missing } = read([]);

  return missing.length > 0 ? read(await findNames(missing)).doc : doc;
};
