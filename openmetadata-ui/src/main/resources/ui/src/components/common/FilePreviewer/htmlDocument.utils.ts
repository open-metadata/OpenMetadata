/*
 *  Copyright 2024 Collate.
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

import { Marked } from 'marked';
import { getSanitizeContent } from '../../../utils/sanitize.utils';

const FRONT_MATTER = /^---\r?\n([\s\S]*?)\r?\n---(?:\r?\n|$)/;

const fileMarkdown = new Marked({ gfm: true });

/** Safe to show, with links that leave the page someone is reading the file on open. */
export const toDocumentHtml = (html: string): string => {
  const { body } = new DOMParser().parseFromString(
    getSanitizeContent(html),
    'text/html'
  );
  body.querySelectorAll('a[href]').forEach((link) => {
    link.setAttribute('target', '_blank');
    link.setAttribute('rel', 'noopener noreferrer');
  });

  return body.innerHTML;
};

/**
 * A Markdown file as HTML. It is read as GitHub reads it, unlike a description, where line breaks
 * and underscores mean something else. What a file says about itself at its start stays as written.
 */
export const readMarkdownFile = (text: string): string =>
  toDocumentHtml(
    fileMarkdown.parse(
      text.replace(
        FRONT_MATTER,
        (_match, values: string) => `\`\`\`yaml\n${values}\n\`\`\`\n\n`
      ),
      { async: false }
    ) as string
  );
