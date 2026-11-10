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
import { Box, Table, Typography } from '@openmetadata/ui-core-components';
import { BusinessProcess } from '@openmetadata/ui-core-components/icons';
import { BusinessProcessSearchSource } from '../../../../interface/search.interface';
import { getRelativeTime } from '../../../../utils/date-time/DateTimeUtils';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import BusinessProcessRowMenu, { RowAction } from './BusinessProcessRowMenu';
import BusinessProcessStatusBadge from './BusinessProcessStatusBadge';

interface BusinessProcessListRowProps {
  row: BusinessProcessSearchSource;
  canCreate: boolean;
  canDelete: boolean;
  onOpen: (row: BusinessProcessSearchSource) => void;
  onAction: (row: BusinessProcessSearchSource, action: RowAction) => void;
}

const BusinessProcessListRow = ({
  row,
  canCreate,
  canDelete,
  onOpen,
  onAction,
}: BusinessProcessListRowProps) => {
  const editedBy = row.lastEditedBy ?? row.updatedBy;
  const owners = row.owners?.map(getEntityName).join(', ');

  return (
    <Table.Row
      className="tw:h-16! tw:cursor-pointer"
      data-testid={`business-process-row-${row.name}`}
      id={row.id}
      onAction={() => onOpen(row)}>
      <Table.Cell>
        <Box align="center" className="tw:min-w-0" gap={3}>
          <BusinessProcess className="tw:size-5 tw:shrink-0 tw:text-quaternary" />
          <Box className="tw:min-w-0" direction="col">
            <Typography
              ellipsis
              className="tw:text-primary"
              data-testid="entity-name"
              size="text-sm"
              weight="semibold">
              {getEntityName(row)}
            </Typography>
            {row.description && (
              <Typography ellipsis color="secondary" size="text-xs">
                {row.description}
              </Typography>
            )}
          </Box>
        </Box>
      </Table.Cell>
      <Table.Cell>
        {row.domains?.[0] ? getEntityName(row.domains[0]) : '-'}
      </Table.Cell>
      <Table.Cell>{owners || '-'}</Table.Cell>
      <Table.Cell>{row.stepCount ?? 0}</Table.Cell>
      <Table.Cell>
        <BusinessProcessStatusBadge row={row} />
      </Table.Cell>
      <Table.Cell>
        <Box direction="col">
          <Typography size="text-sm">
            {getRelativeTime(row.lastEditedAt ?? row.updatedAt)}
          </Typography>
          {editedBy && (
            <Typography color="secondary" size="text-xs">
              {editedBy}
            </Typography>
          )}
        </Box>
      </Table.Cell>
      <Table.Cell>
        <BusinessProcessRowMenu
          canCreate={canCreate}
          canDelete={canDelete}
          name={row.name}
          onAction={(action) => onAction(row, action)}
        />
      </Table.Cell>
    </Table.Row>
  );
};

export default BusinessProcessListRow;
