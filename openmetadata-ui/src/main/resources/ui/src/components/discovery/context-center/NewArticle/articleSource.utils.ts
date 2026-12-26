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
import { DOMParser as BlockParser, Node } from '@tiptap/pm/model';
import { Transform } from '@tiptap/pm/transform';
import { TFunction } from 'i18next';
import { getArticleExtensions } from '../ArticlePage/articleExtensions';
import { readNamedMarkdown } from '../ArticlePage/readNamedMarkdown.utils';
import { ArticleSource } from './NewArticle.types';

/** Addresses that still lead somewhere once the text has left the place it was written in. */
const KEPT_ADDRESS = /^(?:https?:|data:image\/|\/api\/)/i;

/** A picture beside the file it was imported from can not be found from an article. */
const leaveOutLostPictures = (doc: Node) => {
  const lost: number[] = [];
  doc.descendants(({ attrs, type }, position) => {
    if (type.name === 'fileAttachment' && !KEPT_ADDRESS.test(attrs.url)) {
      lost.unshift(position);
    }
  });
  const kept = new Transform(doc);
  // From the end, so that the places before stay where they are.
  lost.forEach((position) => kept.delete(position, position + 1));

  return { doc: kept.doc, omittedPictures: lost.length };
};

/** The text as an article stores it, with every block the editor knows. */
export const toArticleContent = async (
  t: TFunction,
  { text, format, omittedPictures = 0 }: Omit<ArticleSource, 'title'>
) => {
  const schema = getSchema(getArticleExtensions(t));
  const read = leaveOutLostPictures(
    format === 'markdown'
      ? await readNamedMarkdown(schema, text)
      : BlockParser.fromSchema(schema).parse(
          new DOMParser().parseFromString(text, 'text/html').body
        )
  );

  return {
    content: getHTMLFromFragment(read.doc.content, schema),
    omittedPictures: omittedPictures + read.omittedPictures,
  };
};
