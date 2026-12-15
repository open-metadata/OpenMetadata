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

import { render, screen } from '@testing-library/react';
import CsvRenderer from './CsvRenderer';
import {
  MAX_COMPACT_CSV_ROWS,
  MAX_PREVIEW_CSV_ROWS,
} from './FilePreviewer.constants';

const TRUNCATED = 'message.file-preview-text-truncated';

const csvWithRows = (count: number) =>
  new Blob([
    ['id,name', ...Array.from({ length: count }, (_, i) => `${i},n${i}`)].join(
      '\n'
    ),
  ]);

describe('CsvRenderer', () => {
  it('renders the header row as columns and quoted cells intact', async () => {
    render(
      <CsvRenderer
        content={new Blob(['name,notes\nalice,"hello, world"\nbob\n'])}
        objectUrl=""
      />
    );

    expect(
      await screen.findByRole('columnheader', { name: 'name' })
    ).toBeInTheDocument();
    expect(
      screen.getByRole('columnheader', { name: 'notes' })
    ).toBeInTheDocument();
    expect(screen.getByText('hello, world')).toBeInTheDocument();
    expect(screen.getByText('bob')).toBeInTheDocument();
    expect(screen.getAllByRole('row')).toHaveLength(3);
    expect(screen.queryByText(TRUNCATED)).not.toBeInTheDocument();
  });

  it('caps rows and shows the truncation notice for large files', async () => {
    render(
      <CsvRenderer
        content={csvWithRows(MAX_PREVIEW_CSV_ROWS + 5)}
        objectUrl=""
      />
    );

    expect(await screen.findByText(TRUNCATED)).toBeInTheDocument();
    expect(screen.getAllByRole('row')).toHaveLength(MAX_PREVIEW_CSV_ROWS + 1);
  });

  it('shows only a few rows and no notice in compact mode', async () => {
    render(
      <CsvRenderer
        compact
        content={csvWithRows(MAX_COMPACT_CSV_ROWS + 5)}
        objectUrl=""
      />
    );

    expect(await screen.findByTestId('csv-preview-table')).toBeInTheDocument();
    expect(screen.getAllByRole('row')).toHaveLength(MAX_COMPACT_CSV_ROWS + 1);
    expect(screen.queryByText(TRUNCATED)).not.toBeInTheDocument();
  });
});
