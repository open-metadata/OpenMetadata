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

import { FileType } from '../../../generated/entity/data/contextFile';
import {
  MAX_PREVIEW_CSV_CELLS,
  MAX_PREVIEW_CSV_ROWS,
  MAX_PREVIEW_TEXT_CHARS,
} from './FilePreviewer.constants';
import { PreviewRendererId, ResolveRendererArgs } from './FilePreviewer.types';
import { parseCsvPreview, resolveRenderer } from './FilePreviewer.utils';

const resolve = (a: ResolveRendererArgs) => resolveRenderer(a);

describe('resolveRenderer', () => {
  it('maps pdf by fileType', () => {
    expect(resolve({ fileType: FileType.PDF })).toBe(PreviewRendererId.Pdf);
  });

  it('maps raster images by fileType', () => {
    expect(resolve({ fileType: FileType.Image, fileExtension: 'png' })).toBe(
      PreviewRendererId.Image
    );
  });

  it('maps svg to the image renderer (safe via <img> src, scripts inert)', () => {
    expect(resolve({ fileType: FileType.Image, fileExtension: 'svg' })).toBe(
      PreviewRendererId.Image
    );
    expect(
      resolve({ fileType: FileType.Image, mimeType: 'image/svg+xml' })
    ).toBe(PreviewRendererId.Image);
  });

  it('maps plain text by fileType', () => {
    expect(resolve({ fileType: FileType.Text })).toBe(PreviewRendererId.Text);
  });

  it('maps markdown within Text by extension or mime', () => {
    expect(resolve({ fileType: FileType.Text, fileExtension: 'md' })).toBe(
      PreviewRendererId.Markdown
    );
    expect(
      resolve({ fileType: FileType.Text, mimeType: 'text/markdown' })
    ).toBe(PreviewRendererId.Markdown);
  });

  it('maps CSV to the CSV table renderer', () => {
    expect(resolve({ fileType: FileType.CSV })).toBe(PreviewRendererId.Csv);
  });

  it('maps a .docx file to the Word renderer', () => {
    expect(
      resolve({ fileType: FileType.Document, fileExtension: 'docx' })
    ).toBe(PreviewRendererId.Word);
  });

  it.each(['json', '.YAML', 'sql', 'log', 'html'])(
    'reads a %s file as text, though it is stored without a type',
    (fileExtension) => {
      expect(resolve({ fileType: FileType.Other, fileExtension })).toBe(
        PreviewRendererId.Text
      );
    }
  );

  it.each([
    ['md', PreviewRendererId.Markdown],
    ['markdown', PreviewRendererId.Markdown],
    ['csv', PreviewRendererId.Csv],
    ['pdf', PreviewRendererId.Pdf],
    ['png', PreviewRendererId.Image],
    ['webp', PreviewRendererId.Image],
    ['svg', PreviewRendererId.Image],
    ['docx', PreviewRendererId.Word],
  ])(
    'resolves .%s when stored with FileType.Other',
    (fileExtension, expected) => {
      expect(resolve({ fileType: FileType.Other, fileExtension })).toBe(
        expected
      );
    }
  );

  it('falls back to mimeType when stored with FileType.Other', () => {
    expect(
      resolve({ fileType: FileType.Other, mimeType: 'text/markdown' })
    ).toBe(PreviewRendererId.Markdown);
    expect(resolve({ fileType: FileType.Other, mimeType: 'text/csv' })).toBe(
      PreviewRendererId.Csv
    );
  });

  it('extracts extension from fileName when fileExtension is missing', () => {
    expect(
      resolve({ fileType: FileType.Other, fileName: 'contacts.csv' })
    ).toBe(PreviewRendererId.Csv);
    expect(resolve({ fileType: FileType.Other, fileName: 'Finance.md' })).toBe(
      PreviewRendererId.Markdown
    );
    expect(resolve({ fileName: 'diagram.svg' })).toBe(PreviewRendererId.Image);
  });

  it('returns Unsupported for a title with no extension, so fileName must be the real file name', () => {
    // A free-form displayName like "Quarterly Report" has no dot, so
    // normalizeExtension yields '' and the file is classified Unsupported.
    // Call sites must pass file.name (the actual filename) as fileName,
    // not file.displayName (a user-provided title).
    expect(resolve({ fileName: 'Quarterly Report' })).toBe(
      PreviewRendererId.Unsupported
    );
    expect(
      resolve({ fileType: FileType.Other, fileName: 'Quarterly Report' })
    ).toBe(PreviewRendererId.Unsupported);
    // The same file resolved through its real name is previewable.
    expect(resolve({ fileName: 'report.pdf' })).toBe(PreviewRendererId.Pdf);
  });

  it.each([
    [FileType.Document, 'doc'],
    [FileType.Spreadsheet, 'xlsx'],
    [FileType.Presentation, 'pptx'],
  ])('returns Unsupported for a %s with extension %s', (fileType, ext) => {
    expect(resolve({ fileType, fileExtension: ext })).toBe(
      PreviewRendererId.Unsupported
    );
  });

  it('falls back to mime-based classification when fileType is absent', () => {
    expect(resolve({ mimeType: 'application/pdf' })).toBe(
      PreviewRendererId.Pdf
    );
    expect(resolve({ mimeType: 'image/svg+xml' })).toBe(
      PreviewRendererId.Image
    );
  });

  it('returns Unsupported for an empty input', () => {
    expect(resolve({})).toBe(PreviewRendererId.Unsupported);
  });
});

describe('parseCsvPreview', () => {
  it('widens the columns to fit rows longer than the header', () => {
    const { columns, rows } = parseCsvPreview('id,name\n1,foo,bar\n');

    expect(columns.map((column) => column.label)).toEqual(['id', 'name', '']);
    expect(rows[0].cells).toEqual(['1', 'foo', 'bar']);
  });

  it('cuts text over the character cap, drops the partial row and flags truncation', () => {
    const bigCell = 'x'.repeat(MAX_PREVIEW_TEXT_CHARS);
    const { rows, isTruncated } = parseCsvPreview(
      `id,notes\n1,short\n2,${bigCell}\n3,after\n`
    );

    expect(isTruncated).toBe(true);
    expect(rows.map((row) => row.cells[0])).toEqual(['1']);
  });

  it('flags truncation when blank lines separate more rows than the cap', () => {
    const body = Array.from(
      { length: MAX_PREVIEW_CSV_ROWS + 1 },
      (_, index) => `${index},x`
    ).join('\n\n');
    const { rows, isTruncated } = parseCsvPreview(`id,v\n${body}\n`);

    expect(isTruncated).toBe(true);
    expect(rows).toHaveLength(MAX_PREVIEW_CSV_ROWS);
  });

  it('limits rows so one wide row cannot pad the grid past the cell budget', () => {
    const wideRow = Array.from({ length: 1000 }, () => 'x').join(',');
    const shortRows = Array.from(
      { length: MAX_PREVIEW_CSV_ROWS - 1 },
      () => 'y'
    ).join('\n');
    const { columns, rows, isTruncated } = parseCsvPreview(
      `id\n${wideRow}\n${shortRows}\n`
    );

    expect(columns).toHaveLength(1000);
    expect(columns.length * rows.length).toBeLessThanOrEqual(
      MAX_PREVIEW_CSV_CELLS
    );
    expect(isTruncated).toBe(true);
  });

  it('caps the column count at the cell budget', () => {
    const { columns, rows, isTruncated } = parseCsvPreview(
      `${','.repeat(MAX_PREVIEW_CSV_CELLS)}\n`
    );

    expect(columns).toHaveLength(MAX_PREVIEW_CSV_CELLS);
    expect(rows).toHaveLength(0);
    expect(isTruncated).toBe(true);
  });

  it('does not flag a small file as truncated', () => {
    const { rows, isTruncated } = parseCsvPreview('a,b\n1,2\n');

    expect(isTruncated).toBe(false);
    expect(rows).toHaveLength(1);
  });
});
