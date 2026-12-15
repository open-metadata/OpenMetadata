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
import classNames from 'classnames';
import { useTranslation } from 'react-i18next';
import './operation-cell.less';
import {
  BulkActionOperation,
  BULK_ACTION_OPERATIONS,
  OperationBadgeProps,
  OperationSummaryProps,
} from './OperationCell.interface';

const BADGE_CLASS = classNames(
  'bulk-edit-operation-badge tw:inline-flex tw:items-center tw:gap-1.5 tw:rounded-full tw:border tw:py-[3px]',
  'tw:pr-2.5 tw:pl-2 tw:text-[11px] tw:leading-[14px] tw:font-semibold tw:tracking-[0.04em] tw:whitespace-nowrap tw:uppercase'
);
const SUMMARY_ITEM_CLASS = classNames(
  'bulk-edit-operation-summary-item tw:inline-flex tw:min-h-14 tw:flex-col tw:items-start tw:justify-center',
  'tw:gap-0.5 tw:bg-surface tw:px-4.5 tw:py-2.5 tw:not-last:border-r tw:not-last:border-subtle'
);
const COUNT_CLASS =
  'bulk-edit-operation-summary-count tw:text-[length:var(--tw-text-lg)] tw:leading-[22px] tw:font-bold tw:tracking-[-0.01em] tw:tabular-nums';

export const getOperationLabel = (
  operation: BulkActionOperation,
  t: ReturnType<typeof useTranslation>['t']
) => {
  switch (operation) {
    case 'CREATE':
      return t('label.create');
    case 'UPDATE':
      return t('label.update');
    case 'SKIP':
      return t('label.skip');
    case 'NO_CHANGE':
    default:
      return t('label.no-change');
  }
};

export const OperationBadge = ({
  currentName = '',
  operation,
  originalName = '',
}: OperationBadgeProps) => {
  const { t } = useTranslation();
  const showRenameHint =
    operation === 'CREATE' && originalName && originalName !== currentName;

  return (
    <div className="bulk-edit-operation-cell tw:flex tw:min-w-0 tw:flex-col tw:items-start tw:gap-1.5">
      <span
        className={classNames(
          BADGE_CLASS,
          `bulk-edit-operation-badge-${operation.toLowerCase()}`
        )}>
        <span className="bulk-edit-operation-dot tw:size-[7px] tw:rounded-full" />
        {getOperationLabel(operation, t)}
      </span>
      {showRenameHint && (
        <span className="bulk-edit-operation-rename-hint tw:inline-flex tw:min-w-0 tw:items-center tw:gap-1 tw:text-[11px] tw:leading-[14px] tw:whitespace-nowrap tw:text-utility-gray-500">
          <span className="bulk-edit-operation-old-name tw:max-w-26 tw:truncate tw:line-through">
            {originalName}
          </span>
          <span className="bulk-edit-operation-new-name">
            {t('label.new-lowercase')}
          </span>
        </span>
      )}
    </div>
  );
};

export const OperationSummary = ({
  operations = BULK_ACTION_OPERATIONS,
  summary,
}: OperationSummaryProps) => {
  const { t } = useTranslation();

  return (
    <div
      className="bulk-edit-operation-summary tw:m-0 tw:inline-flex tw:shrink-0 tw:items-stretch tw:overflow-hidden tw:rounded-xl tw:border tw:border-subtle"
      data-testid="bulk-edit-operation-summary">
      {operations.map((operation) => (
        <div className={SUMMARY_ITEM_CLASS} key={operation}>
          <span
            className={classNames(
              COUNT_CLASS,
              `bulk-edit-operation-summary-count-${operation.toLowerCase()}`
            )}>
            {summary[operation]}
          </span>
          <span className="bulk-edit-operation-summary-label tw:text-[length:var(--tw-text-xs)] tw:leading-4 tw:font-medium tw:text-utility-gray-600">
            {getOperationLabel(operation, t).toLowerCase()}
          </span>
        </div>
      ))}
    </div>
  );
};
