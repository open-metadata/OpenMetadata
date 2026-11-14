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

import { Button, Dropdown, Typography } from '@openmetadata/ui-core-components';
import {
  ChevronDown,
  Download01,
} from '@openmetadata/ui-core-components/icons';
import { Key } from 'react';
import { useTranslation } from 'react-i18next';
import { ExportKind, runExport } from './bpmnExport.actions';
import { ExportSource } from './bpmnExport.utils';

const EXPORTS: { kind: ExportKind; labelKey: string; hintKey: string }[] = [
  {
    kind: 'bpmn',
    labelKey: 'label.bpmn-xml-file',
    hintKey: 'message.business-process-export-bpmn-hint',
  },
  {
    kind: 'json',
    labelKey: 'label.business-process-json',
    hintKey: 'message.business-process-export-json-hint',
  },
  {
    kind: 'svg',
    labelKey: 'label.svg-image',
    hintKey: 'message.business-process-export-svg-hint',
  },
  {
    kind: 'copy',
    labelKey: 'label.copy-xml-to-clipboard',
    hintKey: 'message.business-process-export-copy-hint',
  },
];

interface BusinessProcessExportMenuProps {
  /** The document as it stands now, so an export includes edits that are not saved yet. */
  getSource: () => ExportSource;
  isDisabled?: boolean;
}

const BusinessProcessExportMenu = ({
  getSource,
  isDisabled,
}: BusinessProcessExportMenuProps) => {
  const { t } = useTranslation();

  return (
    <Dropdown.Root>
      <Button
        color="secondary"
        data-testid="business-process-export"
        iconLeading={Download01}
        iconTrailing={ChevronDown}
        isDisabled={isDisabled}
        size="md">
        {t('label.export')}
      </Button>
      <Dropdown.Popover className="tw:w-70">
        <Dropdown.Menu
          aria-label={t('label.export')}
          selectionMode="none"
          onAction={(key: Key) => runExport(key as ExportKind, getSource(), t)}>
          {EXPORTS.map(({ kind, labelKey, hintKey }) => (
            <Dropdown.Item
              data-testid={`business-process-export-${kind}`}
              id={kind}
              key={kind}
              textValue={t(labelKey)}>
              <span className="tw:flex tw:flex-col">
                <Typography
                  className="tw:leading-[normal]"
                  size="text-sm"
                  weight="medium">
                  {t(labelKey)}
                </Typography>
                <Typography
                  className="tw:leading-[normal]"
                  color="secondary"
                  size="text-xs">
                  {t(hintKey)}
                </Typography>
              </span>
            </Dropdown.Item>
          ))}
        </Dropdown.Menu>
      </Dropdown.Popover>
    </Dropdown.Root>
  );
};

export default BusinessProcessExportMenu;
