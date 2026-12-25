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

import { getHTMLFromFragment, getSchema } from '@tiptap/core';
import { DOMParser as BlockParser } from '@tiptap/pm/model';
import { TFunction } from 'i18next';
import { getArticleExtensions } from '../ArticlePage/articleExtensions';
import { readNamedMarkdown } from '../ArticlePage/readNamedMarkdown.utils';
import { ArticleSource } from './NewArticle.types';

/** The text as an article stores it, with every block the editor knows. */
export const toArticleContent = async (
  t: TFunction,
  { text, format }: Pick<ArticleSource, 'format' | 'text'>
) => {
  const schema = getSchema(getArticleExtensions(t));
  const doc =
    format === 'markdown'
      ? await readNamedMarkdown(schema, text)
      : BlockParser.fromSchema(schema).parse(
          new DOMParser().parseFromString(text, 'text/html').body
        );

  return getHTMLFromFragment(doc.content, schema);
};
