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
  value: T;
}
interface DebuggerSearchProps<T> {
  id: string;
  label: string;
  search: (input: string) => Promise<Option<T>[]>;
  onSelect: (value?: T) => void;
}

export function DebuggerSearch<T>({
  id,
  label,
  search,
  onSelect,
}: DebuggerSearchProps<T>) {
  const { t, i18n } = useTranslation();
  const [selected, setSelected] = useState<Option<T>>();
  const [text, setText] = useState('');
  const picker = useSearchPicker(id, search, {
    fetchOnMount: true,
    scope: i18n.language,
  });

  return (
    <Box className="tw:min-w-0 tw:flex-1 tw:basis-48" direction="col" gap={1}>
      <Select.ComboBox
        allowClear
        showSearchIcon
        aria-label={label}
        data-testid={id}
        inputValue={text}
        isLoading={picker.isFetching}
        items={picker.options}
        label={label}
        placeholder={t('label.search')}
        selectedKey={selected?.id ?? null}
        shortcut={false}
        onInputChange={(value) => {
          setText(value);
          if (selected && value !== selected.label) {
            setSelected(undefined);
            onSelect(undefined);
          }
          picker.onSearchChange(value);
        }}
        onSelectionChange={(key) => {
          const item = picker.options.find((option) => option.id === key);
          setText(item?.label ?? '');
          setSelected(item);
          onSelect(item?.value);
          picker.onSearchChange('');
        }}>
        {(item) => (
          <Select.Item id={item.id} key={item.id} textValue={item.label}>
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
