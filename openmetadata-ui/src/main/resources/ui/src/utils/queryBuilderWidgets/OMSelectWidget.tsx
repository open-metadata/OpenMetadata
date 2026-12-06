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
import { Select, SelectItemType } from '@openmetadata/ui-core-components';
import type {
  ListItem,
  SelectWidgetProps,
} from '@react-awesome-query-builder/ui';
import type { FC } from 'react';
import { useCallback, useEffect, useRef, useState } from 'react';
import { QUERY_BUILDER_POPOVER_CLASS } from '../queryBuilder/types';

const toSelectItems = (
  listValues: SelectWidgetProps['listValues']
): SelectItemType[] => {
  if (!listValues) {
    return [];
  }
  if (Array.isArray(listValues)) {
    return (listValues as ListItem[]).map((item) => ({
      id: String(item.value),
      label: String(item.title ?? item.value),
    }));
  }

  return Object.entries(listValues).map(([k, v]) => ({
    id: k,
    label: v as string,
  }));
};

// `tw:contents` keeps this wrapper out of layout entirely, so it is a test handle and nothing else.
const VALUE_TEST_ID_WRAPPER = 'tw:contents';

const OMSelectWidget: FC<SelectWidgetProps> = ({
  value,
  setValue,
  placeholder,
  readonly,
  listValues,
  asyncFetch,
  useAsyncSearch,
  showSearch,
  field,
}) => {
  const staticItems = toSelectItems(listValues);
  const isAsync = Boolean(useAsyncSearch && asyncFetch);
  const [searchText, setSearchText] = useState('');
  const filteredItems = staticItems.filter((item) =>
    String(item.label ?? '')
      .toLocaleLowerCase()
      .includes(searchText.toLocaleLowerCase())
  );
  // Seed with the current value as a placeholder so the widget shows something while the async fetch is in-flight.
  const [items, setItems] = useState<SelectItemType[]>(() => {
    if (staticItems.length > 0) {
      return staticItems;
    }
    if (value !== null && value !== undefined) {
      return [{ id: String(value), label: String(value) }];
    }

    return [];
  });
  const requestIdRef = useRef(0);
  const valueRef = useRef(value);
  valueRef.current = value;
  const defaultOptionsRef = useRef<SelectItemType[]>(staticItems);
  const fieldKey = typeof field === 'string' ? field : JSON.stringify(field);

  const loadAsync = useCallback(
    async (search: string) => {
      if (!asyncFetch) {
        return;
      }
      // Guard against out-of-order responses: only the latest request may set items, otherwise a slow earlier fetch
      // overwrites newer results.
      const requestId = ++requestIdRef.current;
      const result = await asyncFetch(search);
      if (requestId === requestIdRef.current) {
        const mapped = (result.values as ListItem[]).map((item) => ({
          id: String(item.value),
          label: String(item.title ?? item.value),
        }));
        const current = valueRef.current;
        // Options narrowed by other rules may no longer hold the chosen value; keep it so the input still names it.
        if (
          search === '' &&
          current !== null &&
          current !== undefined &&
          !mapped.some((item) => item.id === String(current))
        ) {
          mapped.unshift({ id: String(current), label: String(current) });
        }
        if (search === '') {
          defaultOptionsRef.current = mapped;
        }
        setItems(mapped);
      }
    },
    [asyncFetch]
  );

  useEffect(() => {
    if (isAsync) {
      loadAsync('');
    }
  }, [fieldKey, isAsync, loadAsync]);

  // The label React Aria puts in the input while a value is selected.
  const selectedKey =
    value === null || value === undefined ? null : String(value);
  const labelItems = isAsync ? items : staticItems;
  const selectedLabel =
    selectedKey === null
      ? undefined
      : labelItems.find((item) => item.id === selectedKey)?.label;

  if (isAsync || showSearch) {
    return (
      <div
        className={VALUE_TEST_ID_WRAPPER}
        data-testid="advanced-search-value-select">
        <Select.ComboBox
          // While the async fetch is in flight the typed text transiently filters the previous results to zero matches;
          // without this flag React Aria closes the popup at that moment and it stays closed when the real results
          // arrive.
          allowsEmptyCollection
          isDisabled={readonly}
          items={isAsync ? items : filteredItems}
          placeholder={placeholder}
          popoverClassName={QUERY_BUILDER_POPOVER_CLASS}
          // `null`, not `undefined`: `undefined` hands the selection to React Aria, and clearing the input then loops
          // between its internal state and this prop until React throws "Maximum update depth exceeded".
          selectedKey={selectedKey}
          shortcut={false}
          showSearchIcon={false}
          size="sm"
          onInputChange={(v) => {
            // React Aria echoes the selected item's label back through `onInputChange` when the popup reopens.
            if (v === selectedLabel) {
              return;
            }
            if (isAsync) {
              loadAsync(v);
            } else {
              setSearchText(v);
            }
          }}
          onOpenChange={(isOpen, trigger) => {
            if (isOpen && !isAsync && trigger !== 'input') {
              setSearchText('');
            } else if (
              isOpen &&
              isAsync &&
              defaultOptionsRef.current.length > 0
            ) {
              // Restore cached defaults immediately so the popup is not empty while the user types.
              setItems(defaultOptionsRef.current);
            }
          }}
          onSelectionChange={(key) => {
            if (!isAsync && key !== null) {
              setSearchText('');
            }
            setValue(key !== null ? String(key) : null);
          }}>
          {(item) => (
            <Select.Item id={item.id} key={item.id}>
              {item.label}
            </Select.Item>
          )}
        </Select.ComboBox>
      </div>
    );
  }

  return (
    <div
      className={VALUE_TEST_ID_WRAPPER}
      data-testid="advanced-search-value-select">
      <Select
        isDisabled={readonly}
        items={items}
        placeholder={placeholder}
        popoverClassName={QUERY_BUILDER_POPOVER_CLASS}
        selectedKey={selectedKey}
        size="sm"
        onSelectionChange={(key) =>
          setValue(key !== null ? String(key) : null)
        }>
        {(item) => (
          <Select.Item id={item.id} key={item.id}>
            {item.label}
          </Select.Item>
        )}
      </Select>
    </div>
  );
};

export default OMSelectWidget;
