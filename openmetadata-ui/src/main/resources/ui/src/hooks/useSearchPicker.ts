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
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useCallback, useMemo, useState } from 'react';
import { useDebouncedValue } from './common/useDebouncedValue';

const SEARCH_DEBOUNCE_MS = 250;
const OPTIONS_STALE_TIME_MS = 30_000;
const NO_OPTIONS: never[] = [];

export interface SearchPicker<T> {
  options: T[];
  onFocus: () => void;
  onSearchChange: (searchText: string) => void;
  /** Covers the search debounce too, so the field shows loading from the keystroke. */
  isFetching: boolean;
  isPlaceholderData: boolean;
  error: Error | null;
  /** Shared by every picker reading the same query; tells one failure from the next. */
  errorUpdatedAt: number;
  refetch: () => Promise<unknown>;
}

/**
 * Server-side search for an async picker: one query per search text, so a slow
 * older search can never overwrite newer results. Nothing is fetched until
 * `onFocus`, unless `fetchOnMount` is set.
 */
export const useSearchPicker = <T>(
  queryKey: string,
  fetchOptions: (searchText: string) => Promise<T[]>,
  {
    scope,
    fetchOnMount = false,
  }: { scope?: string; fetchOnMount?: boolean } = {}
): SearchPicker<T> => {
  const [isActive, setIsActive] = useState(fetchOnMount);
  const [searchText, setSearchText] = useState('');
  const debouncedSearchText = useDebouncedValue(searchText, SEARCH_DEBOUNCE_MS);

  const query = useQuery({
    queryKey: ['search-picker', queryKey, debouncedSearchText, scope],
    queryFn: () => fetchOptions(debouncedSearchText),
    enabled: isActive,
    staleTime: OPTIONS_STALE_TIME_MS,
    // Keeps the last list on screen while the next search is in flight.
    placeholderData: keepPreviousData,
  });

  const options: T[] = query.data ?? NO_OPTIONS;
  const isFetching = query.isFetching || searchText !== debouncedSearchText;
  const { isPlaceholderData, error, errorUpdatedAt, refetch } = query;

  const onFocus = useCallback(() => setIsActive(true), []);
  // Typing searches even if focus never reached the picker (a field that
  // remounts, or one focused before it was wired), as the hand-written pickers did.
  const onSearchChange = useCallback((text: string) => {
    setIsActive(true);
    setSearchText(text);
  }, []);

  // Stable identity, so field configs memoized on the picker stay memoized.
  return useMemo(
    () => ({
      options,
      onFocus,
      onSearchChange,
      isFetching,
      isPlaceholderData,
      error,
      errorUpdatedAt,
      refetch,
    }),
    [
      options,
      onFocus,
      onSearchChange,
      isFetching,
      isPlaceholderData,
      error,
      errorUpdatedAt,
      refetch,
    ]
  );
};
