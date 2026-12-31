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

import { parse } from 'papaparse';
import { FileType } from '../../../generated/entity/data/contextFile';
import {
  IMAGE_EXTENSIONS,
  MARKDOWN_EXTENSIONS,
  MAX_PREVIEW_CSV_CELLS,
  MAX_PREVIEW_CSV_ROWS,
  MAX_PREVIEW_TEXT_CHARS,
  SVG_EXTENSION,
  SVG_MIME,
  TEXT_EXTENSIONS,
} from './FilePreviewer.constants';
import {
  CsvPreview,
  PreviewRendererId,
  ResolveRendererArgs,
} from './FilePreviewer.types';

const normalizeExtension = (
  fileExtension?: string,
  fileName?: string
): string => {
  const fromProp = fileExtension?.trim().toLowerCase().replace(/^\./, '');
  if (fromProp) {
    return fromProp;
  }
  const dotIndex = fileName?.lastIndexOf('.') ?? -1;

  return dotIndex > 0 && fileName
    ? fileName
        .slice(dotIndex + 1)
        .trim()
        .toLowerCase()
    : '';
};

const isMarkdown = (ext?: string, mime?: string): boolean =>
  (Boolean(ext) && MARKDOWN_EXTENSIONS.has(ext as string)) ||
  mime === 'text/markdown';

export const isSvgFile = ({
  fileExtension,
  fileName,
  mimeType,
}: Pick<
  ResolveRendererArgs,
  'fileExtension' | 'fileName' | 'mimeType'
>): boolean =>
  normalizeExtension(fileExtension, fileName) === SVG_EXTENSION ||
  mimeType?.toLowerCase().split(';')[0].trim() === SVG_MIME;

// Mirror of the backend ContextFileUploadSupport.detectFileType classifier, used
// when the entity did not carry a specific fileType (absent or Other). Same
// vocabulary and evaluation order as the backend, expressed as a rule table to
// stay under the complexity budget rather than a long if/else chain.
const MIME_RULES: { test: (mime: string) => boolean; type: FileType }[] = [
  { test: (mime) => mime === 'application/pdf', type: FileType.PDF },
  {
    test: (mime) => mime.includes('spreadsheet') || mime.includes('excel'),
    type: FileType.Spreadsheet,
  },
  {
    test: (mime) =>
      mime.includes('presentation') || mime.includes('powerpoint'),
    type: FileType.Presentation,
  },
  { test: (mime) => mime.startsWith('image/'), type: FileType.Image },
  {
    test: (mime) => mime === 'text/csv' || mime === 'application/csv',
    type: FileType.CSV,
  },
  {
    test: (mime) => mime.includes('document') || mime.includes('word'),
    type: FileType.Document,
  },
  { test: (mime) => mime.startsWith('text/'), type: FileType.Text },
];

const classifyByMime = (mime?: string): FileType => {
  if (!mime) {
    return FileType.Other;
  }

  return MIME_RULES.find((rule) => rule.test(mime))?.type ?? FileType.Other;
};

/** For what the server stored as a document, or as Other without a specific type. */
const resolveByExtension = (ext = ''): PreviewRendererId => {
  if (ext === 'pdf') {
    return PreviewRendererId.Pdf;
  }
  if (MARKDOWN_EXTENSIONS.has(ext)) {
    return PreviewRendererId.Markdown;
  }
  if (ext === 'csv') {
    return PreviewRendererId.Csv;
  }
  if (ext === 'docx') {
    return PreviewRendererId.Word;
  }
  if (IMAGE_EXTENSIONS.has(ext)) {
    return PreviewRendererId.Image;
  }

  return TEXT_EXTENSIONS.has(ext)
    ? PreviewRendererId.Text
    : PreviewRendererId.Unsupported;
};

export const resolveRenderer = ({
  fileType,
  fileExtension,
  fileName,
  mimeType,
}: ResolveRendererArgs): PreviewRendererId => {
  const ext = normalizeExtension(fileExtension, fileName);
  const mime = mimeType?.toLowerCase();
  const type =
    fileType && fileType !== FileType.Other ? fileType : classifyByMime(mime);

  switch (type) {
    case FileType.PDF:
      return PreviewRendererId.Pdf;
    case FileType.Image:
      return PreviewRendererId.Image;
    case FileType.Text:
      return isMarkdown(ext, mime)
        ? PreviewRendererId.Markdown
        : PreviewRendererId.Text;
    case FileType.CSV:
      return PreviewRendererId.Csv;
    default:
      return resolveByExtension(ext);
  }
};

// Caps both characters (one huge cell must not blow up the DOM) and rows. The
// row a character cut lands in may be partial, so it is dropped. papaparse's
// `preview` option is not used: it counts skipped blank lines, which would hide
// truncation; the character cap already bounds the parse.
export const parseCsvPreview = (text: string): CsvPreview => {
  const isCut = text.length > MAX_PREVIEW_TEXT_CHARS;
  const { data } = parse<string[]>(
    isCut ? text.slice(0, MAX_PREVIEW_TEXT_CHARS) : text,
    { skipEmptyLines: true }
  );
  const [headers = [], ...parsedRows] = data;
  const rows = isCut ? parsedRows.slice(0, -1) : parsedRows;
  // Columns span the widest row so cells past the header are still shown.
  // Every row is padded to that width, so rows are then limited by a cell
  // budget: one very wide row must not multiply across hundreds of short ones.
  const widest = Math.max(
    headers.length,
    ...rows.slice(0, MAX_PREVIEW_CSV_ROWS).map((cells) => cells.length)
  );
  const columnCount = Math.min(widest, MAX_PREVIEW_CSV_CELLS);
  const shownRows = rows.slice(
    0,
    Math.min(
      MAX_PREVIEW_CSV_ROWS,
      Math.floor(MAX_PREVIEW_CSV_CELLS / Math.max(columnCount, 1))
    )
  );

  // A CSV row's position is its only identity, so ids are positional.
  return {
    columns: Array.from({ length: columnCount }, (_, index) => ({
      id: `col-${index}`,
      label: headers[index] ?? '',
    })),
    rows: shownRows.map((cells, index) => ({ id: `row-${index}`, cells })),
    isTruncated:
      isCut || rows.length > shownRows.length || widest > columnCount,
  };
};
