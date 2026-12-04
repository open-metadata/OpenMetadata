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
import { NormalizedCsvUpload } from '../../../../utils/CSV/CsvUpload.utils';
import CsvUploadChecks from './CsvUploadChecks';

const upload = (
  overrides: Partial<NormalizedCsvUpload> = {}
): NormalizedCsvUpload => ({
  csv: 'name*\na\n',
  rowCount: 1,
  notes: [],
  issues: [],
  issueRowCount: 0,
  ...overrides,
});

describe('CsvUploadChecks', () => {
  it('renders nothing when the browser changed nothing and found no problems', () => {
    const { container } = render(<CsvUploadChecks upload={upload()} />);

    expect(container).toBeEmptyDOMElement();
  });

  it('renders nothing when the file could not be read in the browser', () => {
    const { container } = render(<CsvUploadChecks />);

    expect(container).toBeEmptyDOMElement();
  });

  it('lists what was fixed without a problems panel when every row is fine', () => {
    render(
      <CsvUploadChecks
        upload={upload({
          notes: [
            { kind: 'delimiter', delimiter: ';' },
            { kind: 'blank-rows', count: 2 },
          ],
        })}
      />
    );

    expect(screen.getByTestId('csv-upload-notes')).toHaveTextContent(
      'message.csv-upload-converted-delimiter'
    );
    expect(screen.getByTestId('csv-upload-notes')).toHaveTextContent(
      'message.csv-upload-removed-blank-rows'
    );
    expect(screen.queryByTestId('csv-upload-issues')).not.toBeInTheDocument();
  });

  it('lists the first problems and counts the rest', () => {
    const issues = Array.from({ length: 7 }, (_issue, index) => ({
      kind: 'required' as const,
      row: index + 1,
      column: 'name*',
    }));
    render(<CsvUploadChecks upload={upload({ issues, issueRowCount: 7 })} />);

    const panel = screen.getByTestId('csv-upload-issues');

    expect(panel.querySelectorAll('li')).toHaveLength(6);
    expect(panel).toHaveTextContent('message.csv-upload-more-problems');
    expect(screen.queryByTestId('csv-upload-notes')).not.toBeInTheDocument();
  });
});
