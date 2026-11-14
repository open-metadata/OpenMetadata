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
import { Typography } from '@openmetadata/ui-core-components';
import { BusinessProcess } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { KeyboardEvent } from 'react';
import { useTranslation } from 'react-i18next';
import { BusinessProcessSearchSource } from '../../../../interface/search.interface';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import {
  formatAgo,
  initialsOf,
  LIST_GRID_CLASS,
} from './BusinessProcessListPage.utils';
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
  const { t } = useTranslation();
  const editedBy = row.lastEditedBy ?? row.updatedBy;
  const firstOwner = row.owners?.[0] && getEntityName(row.owners[0]);
  const owners = row.owners?.map(getEntityName).join(', ');

  const openOnKey = (event: KeyboardEvent<HTMLDivElement>) => {
    if (
      event.target === event.currentTarget &&
      (event.key === 'Enter' || event.key === ' ')
    ) {
      event.preventDefault();
      onOpen(row);
    }
  };

  return (
    <div
      className={classNames(
        LIST_GRID_CLASS,
        'tw:relative tw:cursor-pointer tw:border-b tw:border-secondary tw:py-3.5',
        'tw:outline-focus-ring tw:hover:bg-secondary_subtle tw:focus-visible:outline-2 tw:focus-visible:-outline-offset-2'
      )}
      data-testid={`business-process-row-${row.name}`}
      role="row"
      tabIndex={0}
      onClick={() => onOpen(row)}
      onKeyDown={openOnKey}>
      <div className="tw:flex tw:min-w-0 tw:items-center tw:gap-3" role="cell">
        <div className="tw:flex tw:size-10 tw:shrink-0 tw:items-center tw:justify-center tw:rounded-lg tw:border tw:border-secondary tw:bg-primary tw:text-utility-brand-600">
          <BusinessProcess className="tw:size-5" />
        </div>
        <div className="tw:flex tw:min-w-0 tw:flex-col tw:gap-0.5">
          <Typography
            ellipsis
            className="tw:text-primary"
            data-testid="entity-name"
            size="text-sm"
            weight="semibold">
            {getEntityName(row)}
          </Typography>
          {row.description && (
            <span className="tw:truncate tw:text-[13px] tw:text-tertiary">
              {row.description}
            </span>
          )}
        </div>
      </div>
      <span className="tw:truncate tw:text-sm tw:text-secondary" role="cell">
        {row.domains?.[0] ? getEntityName(row.domains[0]) : '-'}
      </span>
      <div className="tw:flex tw:min-w-0 tw:items-center tw:gap-2" role="cell">
        {firstOwner && (
          <span className="tw:flex tw:size-6 tw:shrink-0 tw:items-center tw:justify-center tw:rounded-full tw:bg-utility-gray-100 tw:text-[10px] tw:font-semibold tw:text-secondary">
            {initialsOf(firstOwner)}
          </span>
        )}
        <span className="tw:truncate tw:text-sm tw:text-secondary">
          {owners || '-'}
        </span>
      </div>
      <span
        className="tw:text-sm tw:text-secondary tw:tabular-nums"
        role="cell">
        {row.stepCount ?? 0}
      </span>
      <span role="cell">
        <BusinessProcessStatusBadge row={row} />
      </span>
      <div className="tw:flex tw:flex-col tw:gap-0.5" role="cell">
        <span className="tw:text-sm tw:text-secondary">
          {formatAgo(row.lastEditedAt ?? row.updatedAt, t)}
        </span>
        {editedBy && (
          <span className="tw:text-[13px] tw:text-tertiary">
            {t('label.by-name', { name: editedBy })}
          </span>
        )}
      </div>
      {/* The menu and its portalled popover must not open the row they sit in. */}
      {/* eslint-disable-next-line jsx-a11y/no-noninteractive-element-interactions */}
      <div
        className="tw:flex tw:justify-end"
        role="cell"
        onClick={(event) => event.stopPropagation()}
        onKeyDown={(event) => event.stopPropagation()}>
        <BusinessProcessRowMenu
          canCreate={canCreate}
          canDelete={canDelete}
          name={row.name}
          onAction={(action) => onAction(row, action)}
        />
      </div>
    </div>
  );
};

export default BusinessProcessListRow;
