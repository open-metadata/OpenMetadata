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

import { Badge, Table, Typography } from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { PreviewColumn, PreviewRow } from './PersonaCustomizeApp.types';

interface PreviewListingTableProps {
  title: string;
  rows: PreviewRow[];
  columns?: PreviewColumn[];
  onOpen: (row: PreviewRow) => void;
}

const PreviewListingTable = ({
  title,
  rows,
  columns: extraColumns = [],
  onOpen,
}: PreviewListingTableProps) => {
  const { t } = useTranslation();

  const columns = [
    { id: 'name', label: t('label.name') },
    ...extraColumns.map(({ id, labelKey }) => ({ id, label: t(labelKey) })),
    { id: 'description', label: t('label.description') },
  ];

  const renderCell = (row: PreviewRow, columnId: string) => {
    if (columnId === 'name') {
      return (
        <Typography
          className="tw:whitespace-nowrap"
          color={row.pageType ? 'brand' : undefined}
          size="text-sm"
          weight="medium">
          {row.name}
        </Typography>
      );
    }

    if (columnId === 'description') {
      return (
        <Typography
          className="tw:line-clamp-1"
          color="secondary"
          size="text-sm">
          {row.description || '--'}
        </Typography>
      );
    }

    return (
      <Badge color="gray" size="sm" type="color">
        {row.cells?.[columnId] ?? '--'}
      </Badge>
    );
  };

  return (
    <Table
      aria-label={title}
      data-testid="preview-listing-table"
      onRowAction={(id) => {
        const row = rows.find((item) => item.id === id);
        if (row) {
          onOpen(row);
        }
      }}>
      <Table.Header columns={columns}>
        {(column) => (
          <Table.Head
            id={column.id}
            isRowHeader={column.id === 'name'}
            key={column.id}
            label={column.label}
          />
        )}
      </Table.Header>
      <Table.Body items={rows}>
        {(row) => (
          <Table.Row
            className={row.pageType ? 'tw:cursor-pointer' : undefined}
            columns={columns}
            data-testid={`preview-row-${row.id}`}
            id={row.id}>
            {(column) => (
              <Table.Cell key={column.id}>
                {renderCell(row, column.id)}
              </Table.Cell>
            )}
          </Table.Row>
        )}
      </Table.Body>
    </Table>
  );
};

export default PreviewListingTable;
