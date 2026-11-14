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
import { Dropdown } from '@openmetadata/ui-core-components';
import {
  Copy01,
  Download01,
  Edit01,
  Trash01,
} from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { Key } from 'react';
import { useTranslation } from 'react-i18next';

export type RowAction = 'open' | 'duplicate' | 'export' | 'delete';

interface BusinessProcessRowMenuProps {
  name: string;
  canCreate: boolean;
  canDelete: boolean;
  onAction: (action: RowAction) => void;
}

const BusinessProcessRowMenu = ({
  name,
  canCreate,
  canDelete,
  onAction,
}: BusinessProcessRowMenuProps) => {
  const { t } = useTranslation();

  return (
    <Dropdown.Root>
      <Dropdown.DotsButton
        aria-label={t('label.action-plural')}
        data-testid={`business-process-actions-${name}`}
        tooltip={t('label.more-actions')}
      />
      <Dropdown.Popover>
        <Dropdown.Menu
          aria-label={t('label.action-plural')}
          selectionMode="none"
          onAction={(key: Key) => onAction(key as RowAction)}>
          <Dropdown.Item
            data-testid="business-process-action-open"
            icon={Edit01}
            id="open"
            label={t('label.open-in-designer')}
            textValue={t('label.open-in-designer')}
          />
          {canCreate && (
            <Dropdown.Item
              data-testid="business-process-action-duplicate"
              icon={Copy01}
              id="duplicate"
              label={t('label.duplicate')}
              textValue={t('label.duplicate')}
            />
          )}
          <Dropdown.Item
            data-testid="business-process-action-export"
            icon={Download01}
            id="export"
            label={t('label.export-bpmn')}
            textValue={t('label.export-bpmn')}
          />
          {canDelete && (
            <Dropdown.Item
              unstyled
              className="tw:px-1.5 tw:py-px tw:outline-hidden"
              data-testid="business-process-action-delete"
              id="delete"
              textValue={t('label.delete')}>
              {({ isFocused, isFocusVisible }) => (
                <div
                  className={classNames(
                    'tw:flex tw:cursor-pointer tw:items-center tw:gap-2 tw:rounded-md tw:px-2.5 tw:py-2 tw:text-sm tw:text-utility-error-600 tw:outline-focus-ring tw:hover:bg-primary_hover',
                    isFocused && 'tw:bg-primary_hover',
                    isFocusVisible && 'tw:outline-2 tw:-outline-offset-2'
                  )}>
                  <Trash01
                    aria-hidden="true"
                    className="tw:size-5 tw:shrink-0"
                  />
                  <span className="tw:grow tw:truncate">
                    {t('label.delete')}
                  </span>
                </div>
              )}
            </Dropdown.Item>
          )}
        </Dropdown.Menu>
      </Dropdown.Popover>
    </Dropdown.Root>
  );
};

export default BusinessProcessRowMenu;
