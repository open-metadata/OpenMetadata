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

export const MAX_PREVIEW_TEXT_CHARS = 100000;
// ADR:2026-12-28-file-previews-never-render-untrusted-html
// Up to 4 UTF-8 bytes per code point plus one extra character so truncation is still detectable.
export const MAX_PREVIEW_TEXT_BYTES = MAX_PREVIEW_TEXT_CHARS * 4 + 4;
// ADR:2026-12-15-csv-previews-cap-at-500-rows-and-the-text-character-limit
export const MAX_PREVIEW_CSV_ROWS = 500;
export const MAX_PREVIEW_CSV_CELLS = 50000;
export const MAX_PDF_CANVAS_DIMENSION = 4096;

export const SVG_EXTENSION = 'svg';
export const SVG_MIME = 'image/svg+xml';

export const MARKDOWN_EXTENSIONS = new Set(['md', 'markdown']);

export const IMAGE_EXTENSIONS = new Set([
  'avif',
  'bmp',
  'gif',
  'ico',
  'jpeg',
  'jpg',
  'png',
  SVG_EXTENSION,
  'webp',
]);

/** Files that are plain text, whatever type they were stored with. */
export const TEXT_EXTENSIONS = new Set([
  'avsc',
  'cfg',
  'conf',
  'css',
  'htm',
  'html',
  'ini',
  'java',
  'js',
  'json',
  'jsonl',
  'log',
  'ndjson',
  'proto',
  'py',
  'r',
  'scala',
  'sh',
  'sql',
  'toml',
  'ts',
  'tsv',
  'txt',
  'xml',
  'yaml',
  'yml',
]);
