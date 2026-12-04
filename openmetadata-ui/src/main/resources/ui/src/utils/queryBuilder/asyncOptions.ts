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
import type {
  AsyncFetchListValuesFn,
  AsyncFetchListValuesResult,
  ListItem,
} from '@react-awesome-query-builder/ui';
import { debounce } from 'lodash';

const OPTIONS_DEBOUNCE_MS = 300;

/**
 * Wraps an option lookup as a widget's `asyncFetch`: searches typed in quick succession share one request, and a
 * search superseded before its request starts settles empty rather than hanging. A failed lookup settles empty too.
 */
export const createDebouncedOptionsFetch = (
  fetchOptions: (search: string) => Promise<ListItem[]>
): AsyncFetchListValuesFn => {
  let pendingResolve: ((result: AsyncFetchListValuesResult) => void) | null =
    null;
  const debouncedFetch = debounce((search: string) => {
    // Started requests own their resolvers; only queued searches share this slot.
    const resolve = pendingResolve;
    pendingResolve = null;

    fetchOptions(search)
      .then((values) => resolve?.({ values, hasMore: false }))
      .catch(() => resolve?.({ values: [], hasMore: false }));
  }, OPTIONS_DEBOUNCE_MS);

  return (search) =>
    new Promise((resolve) => {
      // Settle searches cancelled before their debounced request starts.
      pendingResolve?.({ values: [], hasMore: false });
      pendingResolve = resolve;
      debouncedFetch((search as string) ?? '');
    });
};
