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

import { act, render, screen } from '@testing-library/react';
import CsvRenderer from './CsvRenderer';
import {
  MAX_PREVIEW_CSV_ROWS,
  MAX_PREVIEW_TEXT_BYTES,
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

  it('names a blank header cell so the column header stays accessible', async () => {
    render(<CsvRenderer content={new Blob([',a\n0,x\n'])} objectUrl="" />);

    expect(
      await screen.findByRole('columnheader', { name: 'label.column-entity' })
    ).toBeInTheDocument();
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

  it('renders nothing for an empty CSV without crashing', async () => {
    const emptyBlob = new Blob(['']);
    const textPromise = Promise.resolve('');
    const textSpy = jest.spyOn(emptyBlob, 'text').mockReturnValue(textPromise);
    const { container } = render(
      <CsvRenderer content={emptyBlob} objectUrl="" />
    );

    await act(async () => {
      await textPromise;
    });

    expect(textSpy).toHaveBeenCalledTimes(1);
    expect(container.querySelector('table')).toBeNull();
  });

  it('pre-slices oversized blobs past MAX_PREVIEW_TEXT_BYTES and marks truncated', async () => {
    const hugeCsv = new Blob([
      `a,b\n1,${'x'.repeat(MAX_PREVIEW_TEXT_BYTES + 100)}\n`,
    ]);
    render(<CsvRenderer content={hugeCsv} objectUrl="" />);

    expect(await screen.findByText(TRUNCATED)).toBeInTheDocument();
  });

  it('handles blob text read failures gracefully', async () => {
    const rejected = Promise.reject(new Error('read failed'));
    const textSpy = jest.fn(() => rejected);
    const badBlob = {
      size: 10,
      text: textSpy,
    } as unknown as Blob;
    const { container } = render(
      <CsvRenderer content={badBlob} objectUrl="" />
    );

    await act(async () => {
      await rejected.catch(() => undefined);
    });

    expect(textSpy).toHaveBeenCalledTimes(1);
    expect(container.querySelector('table')).toBeNull();
  });
});
