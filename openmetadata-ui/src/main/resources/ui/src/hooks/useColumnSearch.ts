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
import { Dispatch, SetStateAction, useEffect, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { SearchableField, searchInColumns } from '../utils/EntitySearchUtils';
import { getAllRowKeysByKeyName } from '../utils/TablePureUtils';
import { useTableFilters } from './useTableFilters';

const COLUMN_SEARCH_FILTER = { columnSearch: undefined as string | undefined };

/**
 * Client-side search for an entity's fields. The text lives in the URL, as on the
 * Table and Topic schema tabs, so another entity's page starts with an empty search
 * and a reload keeps it. Pass `setExpandedRowKeys` for nested rows: matched parents
 * are expanded on top of the rows already open.
 */
export const useColumnSearch = <
  T extends SearchableField & { fullyQualifiedName?: string }
>(
  data: T[],
  setExpandedRowKeys?: Dispatch<SetStateAction<string[]>>
) => {
  const { t } = useTranslation();
  const { filters, setFilters } = useTableFilters(COLUMN_SEARCH_FILTER);
  const searchText = filters.columnSearch ?? '';

  const searchedData = useMemo(
    () => (searchText ? searchInColumns(data, searchText) : data),
    [data, searchText]
  );

  useEffect(() => {
    if (searchText && setExpandedRowKeys) {
      setExpandedRowKeys((prev) =>
        Array.from(
          new Set([
            ...prev,
            ...getAllRowKeysByKeyName(searchedData, 'fullyQualifiedName'),
          ])
        )
      );
    }
  }, [searchText, searchedData, setExpandedRowKeys]);

  const searchProps = useMemo(
    () => ({
      placeholder: t('message.find-in-table'),
      searchValue: searchText,
      onSearch: (value: string) =>
        setFilters({ columnSearch: value || undefined }),
    }),
    [searchText, setFilters, t]
  );

  return { searchText, searchedData, searchProps };
};
