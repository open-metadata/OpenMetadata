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
import { Box, Button, Input } from '@openmetadata/ui-core-components';
import { FormEvent, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { FilterDropdownProps } from '../Table.interface';

/** A column filter that keeps the rows whose value contains the typed text. */
export const TextFilterDropdown = ({
  selectedKeys,
  setSelectedKeys,
  confirm,
  clearFilters,
  close,
}: FilterDropdownProps) => {
  const { t } = useTranslation();
  const [text, setText] = useState(String(selectedKeys[0] ?? ''));

  const handleSubmit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    const value = text.trim();
    setSelectedKeys(value ? [value] : []);
    confirm();
  };

  const handleReset = () => {
    setText('');
    clearFilters?.();
    close();
  };

  return (
    <form
      className="tw:p-3"
      data-testid="text-filter-dropdown"
      role="search"
      onSubmit={handleSubmit}>
      <Box direction="col" gap={2}>
        <Input
          aria-label={t('label.contains')}
          autoComplete="off"
          inputDataTestId="text-filter-input"
          placeholder={t('label.contains')}
          size="sm"
          value={text}
          onChange={setText}
        />
        <Box direction="row" gap={2} justify="end">
          <Button
            color="secondary"
            data-testid="text-filter-reset"
            size="sm"
            type="button"
            onPress={handleReset}>
            {t('label.reset')}
          </Button>
          <Button
            color="primary"
            data-testid="text-filter-apply"
            size="sm"
            type="submit">
            {t('label.apply')}
          </Button>
        </Box>
      </Box>
    </form>
  );
};
