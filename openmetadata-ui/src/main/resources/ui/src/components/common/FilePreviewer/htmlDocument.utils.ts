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

import DOMPurify from 'dompurify';
import { Marked } from 'marked';

const FRONT_MATTER = /^---\r?\n([\s\S]*?)\r?\n---(?:\r?\n|$)/;

const fileMarkdown = new Marked({ gfm: true });

const TEXT_TAGS = [
  ...['h1', 'h2', 'h3', 'h4', 'h5', 'h6', 'p', 'br', 'hr', 'div', 'span', 'a'],
  ...['b', 'strong', 'i', 'em', 'u', 's', 'del', 'ins', 'mark', 'small', 'sub'],
  ...['sup', 'code', 'pre', 'kbd', 'blockquote', 'details', 'summary', 'img'],
  ...['ul', 'ol', 'li', 'dl', 'dt', 'dd', 'input', 'table', 'caption', 'col'],
  ...['colgroup', 'thead', 'tbody', 'tfoot', 'tr', 'th', 'td'],
];
const TEXT_ATTRIBUTES = [
  ...['href', 'src', 'alt', 'title', 'align', 'width', 'height', 'start'],
  ...['colspan', 'rowspan', 'open', 'type', 'checked', 'disabled'],
];

/**
 * What a file may show: text, tables and pictures. Anyone may upload one, so it gets no way to
 * style or cover the app, or to ask for input. Not `getSanitizeContent`, which puts entity links
 * back as they were written.
 */
const toSafeHtml = (html: string): string =>
  DOMPurify.sanitize(html, {
    ALLOWED_TAGS: TEXT_TAGS,
    ALLOWED_ATTR: TEXT_ATTRIBUTES,
    ALLOW_DATA_ATTR: false,
  });

/** Safe to show, with links that leave the page someone is reading the file on open. */
export const toDocumentHtml = (html: string): string => {
  const { body } = new DOMParser().parseFromString(
    toSafeHtml(html),
    'text/html'
  );
  // Only the boxes of a checklist.
  body
    .querySelectorAll('input:not([type="checkbox"])')
    .forEach((input) => input.remove());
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
