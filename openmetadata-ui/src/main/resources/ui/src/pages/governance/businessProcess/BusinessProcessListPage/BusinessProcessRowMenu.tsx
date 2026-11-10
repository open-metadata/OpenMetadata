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
      />
      <Dropdown.Popover>
        <Dropdown.Menu
          aria-label={t('label.action-plural')}
          selectionMode="none"
          onAction={(key: Key) => onAction(key as RowAction)}>
          <Dropdown.Item
            data-testid="business-process-action-open"
            id="open"
            textValue={t('label.open-in-designer')}>
            {t('label.open-in-designer')}
          </Dropdown.Item>
          {canCreate && (
            <Dropdown.Item
              data-testid="business-process-action-duplicate"
              id="duplicate"
              textValue={t('label.duplicate')}>
              {t('label.duplicate')}
            </Dropdown.Item>
          )}
          <Dropdown.Item
            data-testid="business-process-action-export"
            id="export"
            textValue={t('label.export-bpmn')}>
            {t('label.export-bpmn')}
          </Dropdown.Item>
          {canDelete && (
            <Dropdown.Item
              data-testid="business-process-action-delete"
              id="delete"
              textValue={t('label.delete')}>
              {t('label.delete')}
            </Dropdown.Item>
          )}
        </Dropdown.Menu>
      </Dropdown.Popover>
    </Dropdown.Root>
  );
};

export default BusinessProcessRowMenu;
