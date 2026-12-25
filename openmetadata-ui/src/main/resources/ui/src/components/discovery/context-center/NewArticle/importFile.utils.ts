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

import { readWordDocument } from '../../../../rest/articleStartAPI';
import { ImportedFile } from './NewArticle.types';
import { readWebArchive } from './webArchive.utils';

const FRONT_MATTER = /^---\n([\s\S]*?)\n---[ \t]*(?:\n|$)/;
const FRONT_MATTER_TITLE = /^title:[ \t]*(.+)$/m;
const FIRST_HEADING = /^\s*# (.+)(?:\n|$)/;

export class UnreadableFileError extends Error {}

const getBaseName = (fileName: string) => fileName.replace(/\.[^.]*$/, '');

const unquote = (value = '') => value.trim().replace(/^(["'])(.*)\1$/, '$2');

/** Takes the title out of the text, since an article shows it above the text. */
export const readMarkdownFile = (
  fileName: string,
  source: string
): ImportedFile => {
  const text = source.replace(/^\uFEFF/, '').replace(/\r\n?/g, '\n');
  const [frontMatter = '', fields = ''] = FRONT_MATTER.exec(text) ?? [];
  const body = text.slice(frontMatter.length);
  const [heading = '', headingText] = FIRST_HEADING.exec(body) ?? [];
  const title = unquote(FRONT_MATTER_TITLE.exec(fields)?.[1]);

  return {
    title: title || headingText?.trim() || getBaseName(fileName),
    text: title ? body : body.slice(heading.length),
    format: 'markdown',
    omittedPictures: 0,
  };
};

/** The title of a page is above the text, so its headings start one level down. */
const lowerHeadings = (body: HTMLElement) =>
  body.querySelectorAll('h1, h2, h3, h4, h5, h6').forEach((heading) => {
    const lower = body.ownerDocument.createElement(
      heading.tagName === 'H1' ? 'h2' : 'h3'
    );
    lower.append(...heading.childNodes);
    heading.replaceWith(lower);
  });

export const readConfluenceFile = (
  fileName: string,
  source: string
): ImportedFile => {
  const html = readWebArchive(source);
  if (html === undefined) {
    throw new UnreadableFileError(fileName);
  }
  const { body, title } = new DOMParser().parseFromString(html, 'text/html');
  const first = body.querySelector('h1');
  if (first?.textContent?.trim() === title.trim()) {
    first?.remove();
  }
  const pictures = body.querySelectorAll('img');
  pictures.forEach((picture) => picture.remove());
  lowerHeadings(body);

  return {
    title: title.trim() || getBaseName(fileName),
    text: body.innerHTML.trim(),
    format: 'html',
    omittedPictures: pictures.length,
  };
};

const readWordFile = async (file: File): Promise<ImportedFile> => {
  const { title, content, omittedPictures } = await readWordDocument(file);

  return {
    title: title || getBaseName(file.name),
    text: content,
    format: 'html',
    omittedPictures: omittedPictures ?? 0,
  };
};

export const readImportedFile = async (file: File): Promise<ImportedFile> => {
  const extension = file.name.toLowerCase().split('.').pop();
  switch (extension) {
    case 'md':
    case 'markdown':
      return readMarkdownFile(file.name, await file.text());
    case 'doc':
      return readConfluenceFile(file.name, await file.text());
    case 'docx':
      return readWordFile(file);
    default:
      throw new UnreadableFileError(file.name);
  }
};
