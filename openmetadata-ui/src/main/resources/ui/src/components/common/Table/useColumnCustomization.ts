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
import { isEmpty, sortBy } from 'lodash';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { useCurrentUserPreferences } from '../../../hooks/currentUserStore/useCurrentUserStore';
import {
  getCustomizeColumnDetails,
  getReorderedColumns,
} from '../../../utils/CustomizeColumnUtils';
import { ColumnCustomizeDropdownProps } from './ColumnCustomizeDropdown/ColumnCustomizeDropdown.interface';
import type { ColumnsType } from './Table.interface';
import { TableColumnDropdownList } from './Table.interface';

interface UseColumnCustomizationProps<T> {
  columns?: ColumnsType<T>;
  /** Always shown, and left out of the menu. */
  staticVisibleColumns?: string[];
  /** Shown until the user makes a choice. */
  defaultVisibleColumns?: string[];
  /** Where the choice is kept in the user's `selectedEntityTableColumns` preference. */
  entityKey: string;
}

interface UseColumnCustomizationReturn<T> {
  isCustomizeColumnEnable: boolean;
  visibleColumns: ColumnsType<T>;
  customizeDropdownProps: ColumnCustomizeDropdownProps;
}

/** The state behind `ColumnCustomizeDropdown`: which columns show, their order, and the remembered choice. */
export const useColumnCustomization = <T extends object>({
  columns,
  staticVisibleColumns,
  defaultVisibleColumns,
  entityKey,
}: UseColumnCustomizationProps<T>): UseColumnCustomizationReturn<T> => {
  const {
    preferences: { selectedEntityTableColumns },
    setPreference,
  } = useCurrentUserPreferences();
  const [reorderedKeys, setReorderedKeys] = useState<string[]>([]);
  const [columnDropdownSelections, setColumnDropdownSelections] = useState<
    string[]
  >([]);

  const isCustomizeColumnEnable = useMemo(
    () => !isEmpty(staticVisibleColumns) && !isEmpty(defaultVisibleColumns),
    [staticVisibleColumns, defaultVisibleColumns]
  );

  // A column that arrives after the user reordered the menu, such as a custom property still loading, goes last.
  const dropdownColumnList = useMemo(
    () =>
      isCustomizeColumnEnable
        ? sortBy(
            getCustomizeColumnDetails<T>(columns, staticVisibleColumns),
            ({ value }) => {
              const index = reorderedKeys.indexOf(value);

              return index === -1 ? reorderedKeys.length : index;
            }
          )
        : [],
    [isCustomizeColumnEnable, columns, staticVisibleColumns, reorderedKeys]
  );

  /**
   * Derived, not state: seeding this from an effect left the first render with
   * zero columns, and React Aria registers the column collection on that render
   * — the body then renders cells against an empty header and throws "Cell
   * count must match column count".
   */
  const visibleColumns = useMemo((): ColumnsType<T> => {
    const allColumns = columns ?? [];
    if (!isCustomizeColumnEnable) {
      return allColumns;
    }
    const visible = allColumns.filter(
      (item) =>
        columnDropdownSelections.includes(item.key as string) ||
        (staticVisibleColumns ?? []).includes(item.key as string)
    );

    return getReorderedColumns(dropdownColumnList, visible);
  }, [
    columns,
    isCustomizeColumnEnable,
    columnDropdownSelections,
    staticVisibleColumns,
    dropdownColumnList,
  ]);

  // The saved choice can name a column that is gone, such as a deleted custom property; the menu must not count it.
  const listedSelections = useMemo(
    () =>
      dropdownColumnList
        .map(({ value }) => value)
        .filter((value) => columnDropdownSelections.includes(value)),
    [dropdownColumnList, columnDropdownSelections]
  );

  const handleMoveItem = useCallback(
    (updatedList: TableColumnDropdownList[]) =>
      setReorderedKeys(updatedList.map(({ value }) => value)),
    []
  );

  const updateSelections = useCallback(
    (selections: string[]) => {
      setPreference({
        selectedEntityTableColumns: {
          ...selectedEntityTableColumns,
          [entityKey]: selections,
        },
      });
      setColumnDropdownSelections(selections);
    },
    [selectedEntityTableColumns, entityKey, setPreference]
  );

  const handleColumnItemSelect = useCallback(
    (key: string, selected: boolean) =>
      updateSelections(
        selected
          ? [...columnDropdownSelections, key]
          : columnDropdownSelections.filter((item) => item !== key)
      ),
    [columnDropdownSelections, updateSelections]
  );

  const handleBulkColumnAction = useCallback(
    () =>
      updateSelections(
        dropdownColumnList.length === listedSelections.length
          ? []
          : // Keeps a saved column that is not listed yet, such as a custom property still loading.
            [
              ...new Set([
                ...columnDropdownSelections,
                ...dropdownColumnList.map((option) => option.value),
              ]),
            ]
      ),
    [
      dropdownColumnList,
      listedSelections,
      columnDropdownSelections,
      updateSelections,
    ]
  );

  useEffect(() => {
    if (isCustomizeColumnEnable) {
      setColumnDropdownSelections(
        selectedEntityTableColumns?.[entityKey] ?? defaultVisibleColumns ?? []
      );
    }
  }, [
    isCustomizeColumnEnable,
    selectedEntityTableColumns,
    entityKey,
    defaultVisibleColumns,
  ]);

  return {
    isCustomizeColumnEnable,
    visibleColumns,
    customizeDropdownProps: {
      columnDropdownSelections: listedSelections,
      dropdownColumnList,
      onBulkAction: handleBulkColumnAction,
      onMoveItem: handleMoveItem,
      onSelect: handleColumnItemSelect,
    },
  };
};
