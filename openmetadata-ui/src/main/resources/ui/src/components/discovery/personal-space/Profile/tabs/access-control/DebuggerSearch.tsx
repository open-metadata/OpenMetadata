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

import {
  Box,
  Button,
  Select,
  Typography,
} from '@openmetadata/ui-core-components';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useSearchPicker } from '../../../../../../hooks/useSearchPicker';

interface Option<T> {
  id: string;
  label: string;
  supportingText?: string;
  value: T;
}
interface DebuggerSearchProps<T> {
  id: string;
  label: string;
  compact?: boolean;
  search: (input: string) => Promise<Option<T>[]>;
  scope: number;
  valueLabel: string;
  valueId?: string;
  onSelect: (value: T, label: string) => void;
}

export function DebuggerSearch<T>({
  id,
  label,
  search,
  compact = false,
  scope,
  valueLabel,
  valueId,
  onSelect,
}: DebuggerSearchProps<T>) {
  const { t, i18n } = useTranslation();
  const [text, setText] = useState<string | null>(null);
  const subject = id.endsWith('-subject');
  const emptyLabel = subject ? 'label.debug-no-person' : 'label.debug-no-asset';
  const picker = useSearchPicker(
    id,
    (input) => (input.trim() ? search(input) : Promise.resolve([])),
    {
      scope: i18n.language + ':' + scope,
    }
  );

  return (
    <Box
      className={
        compact ? 'tw:w-full tw:min-w-0' : 'tw:min-w-0 tw:flex-1 tw:basis-48'
      }
      direction="col"
      gap={1}>
      <Select.ComboBox
        allowsEmptyCollection
        aria-label={label}
        data-testid={id}
        emptyState={t(text?.trim() ? emptyLabel : 'label.debug-hint')}
        fontSize="sm"
        inputValue={text ?? valueLabel}
        isLoading={picker.isFetching}
        items={text?.trim() && !picker.isFetching ? picker.options : []}
        label={label}
        placeholder={
          subject
            ? t('label.debug-search')
            : t('label.search-entity', {
                entity: t('label.asset-plural-lowercase'),
              })
        }
        selectedKey={valueId ?? null}
        shortcut={false}
        showSearchIcon={!compact}
        onBlur={() => {
          setText(null);
          picker.onSearchChange('');
        }}
        onFocus={() => {
          if (valueLabel) {
            setText('');
            picker.onSearchChange('');
          }
        }}
        onInputChange={(value) => {
          setText(value);
          picker.onSearchChange(value);
        }}
        onSelectionChange={(key) => {
          const item = picker.options.find((option) => option.id === key);
          if (!item) {
            return;
          }
          setText(null);
          onSelect(item.value, item.label);
          picker.onSearchChange('');
        }}>
        {(item) => (
          <Select.Item
            id={item.id}
            key={item.id}
            supportingText={item.supportingText}
            textValue={item.label}>
            {item.label}
          </Select.Item>
        )}
      </Select.ComboBox>
      {picker.error && (
        <Box align="center" gap={2}>
          <Typography role="alert">{t('label.error')}</Typography>
          <Button color="link-color" onPress={() => void picker.refetch()}>
            {t('label.retry')}
          </Button>
        </Box>
      )}
    </Box>
  );
}
