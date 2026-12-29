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
import { Autocomplete, SelectItemType } from '@openmetadata/ui-core-components';
import type {
  ListItem,
  MultiSelectWidgetProps,
} from '@react-awesome-query-builder/ui';
import type { UIEvent } from 'react';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { Key } from 'react-aria-components';
import { useTranslation } from 'react-i18next';
import { QUERY_BUILDER_POPOVER_CLASS } from '../queryBuilder/types';
import { isNearScrollBottom } from '../ScrollUtils';

// The list on screen and the search it answers; a later page may only extend the list it continues.
type AsyncResults = {
  search: string;
  items: SelectItemType[];
  hasMore: boolean;
};

const toSelectItems = (
  listValues: MultiSelectWidgetProps['listValues']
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

const OMMultiSelectWidget = ({
  value,
  setValue,
  placeholder,
  readonly,
  listValues,
  asyncFetch,
  useAsyncSearch,
}: MultiSelectWidgetProps) => {
  const { t } = useTranslation();
  const valueArray = Array.isArray(value) ? value.map(String) : [];
  const isAsync = Boolean(useAsyncSearch && asyncFetch);

  const staticItems = useMemo(
    () => toSelectItems(listValues),

    [JSON.stringify(listValues ?? null)]
  );

  // Label cache for picked values, not the option list: an id the current search
  // no longer returns still has to render as its name.
  const ASYNC_ITEM_CAP = 500;
  const [asyncItemMap, setAsyncItemMap] = useState<Map<string, SelectItemType>>(
    () => new Map()
  );

  // Offer only the latest search and its pages: keeping every option ever fetched
  // left the whole catalogue on screen while the search narrowed server-side.
  const [results, setResults] = useState<AsyncResults>({
    search: '',
    items: [],
    hasMore: false,
  });
  const allItems = isAsync ? results.items : staticItems;

  const selectedItems = useMemo(
    () =>
      valueArray.map(
        (id) =>
          (isAsync
            ? asyncItemMap.get(id)
            : staticItems.find((item) => item.id === id)) ?? { id, label: id }
      ),

    [valueArray.join(','), isAsync, asyncItemMap, staticItems]
  );

  // A slower earlier fetch must not overwrite the newest results.
  const latestRequestRef = useRef(0);
  const [isSearching, setIsSearching] = useState(false);
  const isFetchingMoreRef = useRef(false);

  const rememberLabels = useCallback(
    (fetched: SelectItemType[]) => {
      if (fetched.length === 0) {
        return;
      }
      setAsyncItemMap((prev) => {
        const next = new Map(prev);
        fetched.forEach((item) => {
          // Re-insert so the entry counts as most-recently-seen for eviction.
          next.delete(item.id);
          next.set(item.id, item);
        });
        // A picked value is never evicted: its chip would fall back to the raw id after a long scroll.
        [...next.keys()]
          .filter((id) => !valueArray.includes(id))
          .slice(0, Math.max(0, next.size - ASYNC_ITEM_CAP))
          .forEach((id) => next.delete(id));

        return next;
      });
    },

    [valueArray.join(',')]
  );

  const loadAsync = useCallback(
    async (search: string) => {
      if (!asyncFetch) {
        return;
      }
      const requestId = ++latestRequestRef.current;
      setIsSearching(true);
      try {
        const result = await asyncFetch(search);
        if (requestId === latestRequestRef.current) {
          const fetched = toSelectItems(result.values);
          rememberLabels(fetched);
          setResults({
            search,
            items: fetched,
            hasMore: Boolean(result.hasMore),
          });
        }
      } finally {
        if (requestId === latestRequestRef.current) {
          setIsSearching(false);
        }
      }
    },
    [asyncFetch, rememberLabels]
  );

  const loadMore = useCallback(async () => {
    if (!asyncFetch || isFetchingMoreRef.current) {
      return;
    }
    isFetchingMoreRef.current = true;
    const shown = results;
    try {
      const result = await asyncFetch(shown.search, shown.items.length);
      const fetched = toSelectItems(result.values);
      rememberLabels(fetched);
      // A newer search may have replaced the list meanwhile; this page only continues the one it was asked for.
      setResults((prev) =>
        prev.items === shown.items
          ? {
              search: shown.search,
              items: [...shown.items, ...fetched],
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
  }, [asyncFetch, results, rememberLabels]);

  const handlePopoverScroll = useCallback(
    (event: UIEvent<HTMLElement>) => {
      if (results.hasMore && isNearScrollBottom(event.currentTarget)) {
        loadMore();
      }
    },
    [results.hasMore, loadMore]
  );

  // Seed the default catalogue once when async search activates so the list has options before the user types.
  const didSeedRef = useRef(false);

  useEffect(() => {
    if (isAsync && !didSeedRef.current) {
      didSeedRef.current = true;
      loadAsync('');
    }
  }, [isAsync, loadAsync]);

  const handleItemInserted = useCallback(
    (key: Key) => {
      // react-aria commits the focused option again when focus leaves an input
      // whose list is still open, which would chip the same value twice.
      if (valueArray.includes(String(key))) {
        return;
      }
      setValue([...valueArray, String(key)]);
      // Picking clears the input without reporting a search, so restore the
      // unfiltered catalogue — otherwise a second value means typing again.
      if (isAsync) {
        // The cache may have evicted this label while it was unpicked, and the reload brings back only the first page.
        rememberLabels(results.items.filter((item) => item.id === String(key)));
        loadAsync('');
      }
    },

    [
      valueArray.join(','),
      setValue,
      isAsync,
      loadAsync,
      rememberLabels,
      results.items,
    ]
  );

  const handleItemCleared = useCallback(
    (key: Key) => {
      const next = valueArray.filter((v) => v !== String(key));
      setValue(next.length > 0 ? next : null);
    },

    [valueArray.join(','), setValue]
  );

  return (
    // `tw:contents` keeps the wrapper out of layout: it is a test handle and nothing else.
    <div
      className="tw:contents"
      data-testid="advanced-search-value-multiselect">
      <Autocomplete
        aria-label={t('label.value')}
        isDisabled={readonly}
        items={allItems}
        placeholder={placeholder ?? 'Select'}
        popoverClassName={QUERY_BUILDER_POPOVER_CLASS}
        selectedItems={selectedItems}
        onItemCleared={handleItemCleared}
        onItemInserted={handleItemInserted}
        // Filtered server-side, so keep the client filter off: a label need not contain the raw query (an owner's
        // display name vs the typed value), and client-filtering would hide valid server matches.
        {...(isAsync
          ? {
              filterOption: () => true,
              isLoading: isSearching,
              onPopoverScroll: handlePopoverScroll,
              onSearchChange: loadAsync,
            }
          : {})}>
        {(item) => (
          <Autocomplete.Item id={item.id} key={item.id}>
            {item.label}
          </Autocomplete.Item>
        )}
      </Autocomplete>
    </div>
  );
};

export default OMMultiSelectWidget;
