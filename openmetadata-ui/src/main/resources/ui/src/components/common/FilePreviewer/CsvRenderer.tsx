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
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { MAX_PREVIEW_TEXT_BYTES } from './FilePreviewer.constants';
import { CsvPreview, PreviewRendererProps } from './FilePreviewer.types';
import { parseCsvPreview } from './FilePreviewer.utils';

const CsvRenderer = ({ content, fileName }: PreviewRendererProps) => {
  const { t } = useTranslation();
  const [csv, setCsv] = useState<CsvPreview>();

  useEffect(() => {
    let active = true;
    const truncatedBySize = content.size > MAX_PREVIEW_TEXT_BYTES;
    const slice = truncatedBySize
      ? content.slice(0, MAX_PREVIEW_TEXT_BYTES)
      : content;

    slice
      .text()
      .then((text) => {
        if (active) {
          const parsed = parseCsvPreview(text);
          setCsv(truncatedBySize ? { ...parsed, isTruncated: true } : parsed);
        }
      })
      .catch(() => {
        if (active) {
          setCsv({ columns: [], rows: [], isTruncated: false });
        }
      });

    return () => {
      active = false;
    };
  }, [content]);

  if (!csv || csv.columns.length === 0) {
    return null;
  }

  return (
    <div className="tw:p-4">
      <Table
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
              label={
                column.label || t('label.column-entity', { entity: index + 1 })
              }
            />
          ))}
        </Table.Header>
        <Table.Body>
          {csv.rows.map((row) => (
            <Table.Row id={row.id} key={row.id}>
              {csv.columns.map((column, colIndex) => (
                <Table.Cell key={column.id}>
                  <Typography
                    className="tw:block tw:w-max tw:max-w-96 tw:break-words"
                    size="text-sm">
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
