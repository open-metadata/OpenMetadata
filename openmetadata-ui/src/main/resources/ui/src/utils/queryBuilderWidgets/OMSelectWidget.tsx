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
import { Collection, ListBoxLoadMoreItem } from 'react-aria-components';
import { useTranslation } from 'react-i18next';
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

// The list on screen and the search it answers; a later page may only extend the list it continues.
type AsyncResults = {
  search: string;
  items: SelectItemType[];
  hasMore: boolean;
};

const renderSelectItem = (item: SelectItemType) => (
  <Select.Item id={item.id} key={item.id}>
    {item.label}
  </Select.Item>
);

// A reopen goes back to the first page, which need not hold a value picked from a later page or a search. Without
// the picked option in the list React Aria has no label for it, and its echo of the label is taken for a search.
// A search shows only its matches, so the picked option joins the unfiltered list alone.
const withPickedItem = (
  { search, items }: AsyncResults,
  picked: SelectItemType | null,
  selectedKey: string | null
): SelectItemType[] =>
  search === '' &&
  picked?.id === selectedKey &&
  !items.some((item) => item.id === selectedKey)
    ? [picked, ...items]
    : items;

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
  const { t } = useTranslation();
  const staticItems = toSelectItems(listValues);
  const isAsync = Boolean(useAsyncSearch && asyncFetch);
  const [searchText, setSearchText] = useState('');
  const filteredItems = staticItems.filter((item) =>
    String(item.label ?? '')
      .toLocaleLowerCase()
      .includes(searchText.toLocaleLowerCase())
  );
  // Seed with the current value as a placeholder so the widget shows something while the async fetch is in-flight.
  const [results, setResults] = useState<AsyncResults>(() => {
    if (staticItems.length > 0) {
      return { search: '', items: staticItems, hasMore: false };
    }
    if (value !== null && value !== undefined) {
      return {
        search: '',
        items: [{ id: String(value), label: String(value) }],
        hasMore: false,
      };
    }

    return { search: '', items: [], hasMore: false };
  });
  const { items } = results;
  const [pickedItem, setPickedItem] = useState<SelectItemType | null>(() =>
    value === null || value === undefined
      ? null
      : { id: String(value), label: String(value) }
  );
  const [isSearching, setIsSearching] = useState(false);
  const requestIdRef = useRef(0);
  const isFetchingMoreRef = useRef(false);
  const defaultOptionsRef = useRef<AsyncResults>({
    search: '',
    items: staticItems,
    hasMore: false,
  });
  const fieldKey = typeof field === 'string' ? field : JSON.stringify(field);

  const loadAsync = useCallback(
    async (search: string) => {
      if (!asyncFetch) {
        return;
      }
      // Guard against out-of-order responses: only the latest request may set items, otherwise a slow earlier fetch
      // overwrites newer results.
      const requestId = ++requestIdRef.current;
      setIsSearching(true);
      try {
        const result = await asyncFetch(search);
        if (requestId === requestIdRef.current) {
          const page = {
            search,
            items: toSelectItems(result.values),
            hasMore: Boolean(result.hasMore),
          };
          if (search === '') {
            defaultOptionsRef.current = page;
          }
          setResults(page);
        }
      } finally {
        if (requestId === requestIdRef.current) {
          setIsSearching(false);
        }
      }
    },
    [asyncFetch]
  );

  const loadMore = useCallback(async () => {
    // React Aria calls this again whenever the list changes while the sentinel is in view, even mid-fetch.
    if (!asyncFetch || !results.hasMore || isFetchingMoreRef.current) {
      return;
    }
    isFetchingMoreRef.current = true;
    const shown = results;
    try {
      const result = await asyncFetch(shown.search, shown.items.length);
      // A search or a reopen may have replaced the list meanwhile; this page only continues the one it was asked for.
      setResults((prev) =>
        prev.items === shown.items
          ? {
              search: shown.search,
              items: [...shown.items, ...toSelectItems(result.values)],
              hasMore: Boolean(result.hasMore),
            }
          : prev
      );
    } catch {
      setResults((prev) =>
        prev.items === shown.items ? { ...prev, hasMore: false } : prev
      );
    } finally {
      isFetchingMoreRef.current = false;
    }
  }, [asyncFetch, results]);

  useEffect(() => {
    if (isAsync) {
      loadAsync('');
    }
  }, [fieldKey, isAsync, loadAsync]);

  // The label React Aria puts in the input while a value is selected.
  const selectedKey =
    value === null || value === undefined ? null : String(value);
  const asyncItems = withPickedItem(results, pickedItem, selectedKey);
  const labelItems = isAsync ? asyncItems : staticItems;
  const selectedLabel =
    selectedKey === null
      ? undefined
      : labelItems.find((item) => item.id === selectedKey)?.label;

  if (isAsync || showSearch) {
    const comboItems = isAsync ? asyncItems : filteredItems;

    return (
      <div
        className={VALUE_TEST_ID_WRAPPER}
        data-testid="advanced-search-value-select">
        <Select.ComboBox
          // While the async fetch is in flight the typed text transiently filters the previous results to zero matches;
          // without this flag React Aria closes the popup at that moment and it stays closed when the real results
          // arrive.
          allowsEmptyCollection
          aria-label={t('label.value')}
          isDisabled={readonly}
          isLoading={isSearching}
          items={comboItems}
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
              defaultOptionsRef.current.items.length > 0
            ) {
              // Restore cached defaults immediately so the popup is not empty while the user types.
              setResults(defaultOptionsRef.current);
            }
          }}
          onSelectionChange={(key) => {
            if (!isAsync && key !== null) {
              setSearchText('');
            }
            setPickedItem(
              comboItems.find((item) => item.id === String(key)) ?? null
            );
            setValue(key !== null ? String(key) : null);
          }}>
          <Collection items={comboItems}>{renderSelectItem}</Collection>
          <ListBoxLoadMoreItem onLoadMore={loadMore} />
        </Select.ComboBox>
      </div>
    );
  }

  return (
    <div
      className={VALUE_TEST_ID_WRAPPER}
      data-testid="advanced-search-value-select">
      <Select
        aria-label={t('label.value')}
        isDisabled={readonly}
        items={items}
        placeholder={placeholder}
        popoverClassName={QUERY_BUILDER_POPOVER_CLASS}
        selectedKey={selectedKey}
        size="sm"
        onSelectionChange={(key) =>
          setValue(key !== null ? String(key) : null)
        }>
        {renderSelectItem}
      </Select>
    </div>
  );
};

export default OMSelectWidget;
