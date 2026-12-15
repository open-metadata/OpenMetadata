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

import { Table, Typography } from '@openmetadata/ui-core-components';
import { parse } from 'papaparse';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  MAX_COMPACT_CSV_ROWS,
  MAX_PREVIEW_CSV_ROWS,
} from './FilePreviewer.constants';
import { PreviewRendererProps } from './FilePreviewer.types';

interface ParsedCsv {
  columns: { id: string; label: string }[];
  rows: { id: string; cells: string[] }[];
  isTruncated: boolean;
}

const CsvRenderer = ({ compact, content, fileName }: PreviewRendererProps) => {
  const { t } = useTranslation();
  const [csv, setCsv] = useState<ParsedCsv>();

  useEffect(() => {
    let active = true;
    const maxRows = compact ? MAX_COMPACT_CSV_ROWS : MAX_PREVIEW_CSV_ROWS;

    content.text().then((text) => {
      if (!active) {
        return;
      }
      // Parse one row past the cap (plus the header) so truncation is detectable
      // without parsing the whole file.
      const { data } = parse<string[]>(text, {
        preview: maxRows + 2,
        skipEmptyLines: true,
      });
      const [headers = [], ...rows] = data;
      // A CSV row's position is its only identity, so ids are assigned here.
      setCsv({
        columns: headers.map((label, index) => ({ id: `col-${index}`, label })),
        rows: rows
          .slice(0, maxRows)
          .map((cells, index) => ({ id: `row-${index}`, cells })),
        isTruncated: !compact && rows.length > maxRows,
      });
    });

    return () => {
      active = false;
    };
  }, [compact, content]);

  if (!csv) {
    return null;
  }

  return (
    <div className={compact ? '' : 'tw:p-4'}>
      <Table
        stickyHeader
        aria-label={fileName ?? t('label.preview')}
        data-testid="csv-preview-table"
        size="sm"
        variant="muted">
        <Table.Header>
          {csv.columns.map((column, index) => (
            <Table.Head
              id={column.id}
              isRowHeader={index === 0}
              key={column.id}
              label={column.label}
            />
          ))}
        </Table.Header>
        <Table.Body>
          {csv.rows.map((row) => (
            <Table.Row id={row.id} key={row.id}>
              {csv.columns.map((column, colIndex) => (
                <Table.Cell key={column.id}>
                  <Typography className="tw:whitespace-nowrap" size="text-sm">
                    {row.cells[colIndex] ?? ''}
                  </Typography>
                </Table.Cell>
              ))}
            </Table.Row>
          ))}
        </Table.Body>
      </Table>
      {csv.isTruncated && (
        <div className="tw:text-center tw:text-sm tw:text-secondary tw:p-4">
          {t('message.file-preview-text-truncated')}
        </div>
      )}
    </div>
  );
};

export default CsvRenderer;
