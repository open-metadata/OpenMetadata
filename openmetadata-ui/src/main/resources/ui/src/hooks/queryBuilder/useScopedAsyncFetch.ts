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
import { useMemo } from 'react';
import type { SearchIndex } from '../../enums/search.enum';
import type {
  QueryBuilderRuleScopeSource,
  ScopableAsyncFetch,
} from '../../utils/queryBuilder/types';
import { useDebouncedValue } from '../common/useDebouncedValue';

// How long the other rules must stop changing before a rule's value options are looked up against them.
const SCOPE_DEBOUNCE_MS = 500;

/**
 * A rule's option lookup, narrowed to what the rest of the tree still allows when the caller opted in and the field
 * can draw its options from the assets; otherwise the field's own lookup.
 */
export const useScopedAsyncFetch = ({
  field,
  ruleId,
  fieldAsyncFetch,
  scopeSource,
}: {
  field: string | null;
  ruleId: string;
  fieldAsyncFetch?: ScopableAsyncFetch;
  scopeSource?: QueryBuilderRuleScopeSource;
}): ScopableAsyncFetch | undefined => {
  // Only a field that can narrow pays for formatting the rest of the tree.
  const source = fieldAsyncFetch?.withScope ? scopeSource : undefined;
  // Strings and booleans, so the fetcher is rebuilt only when the constraints themselves change. Debounced, so typing
  // in another rule rebuilds it once rather than per keystroke.
  const indexKey = useDebouncedValue(
    source ? String(source.searchIndex) : undefined,
    SCOPE_DEBOUNCE_MS
  );
  const queryFilter = useDebouncedValue(
    source?.getQueryFilter(ruleId),
    SCOPE_DEBOUNCE_MS
  );
  const deleted = useDebouncedValue(
    source?.isDeleted(ruleId) ?? false,
    SCOPE_DEBOUNCE_MS
  );

  return useMemo(() => {
    if (!field || !indexKey || !queryFilter || !fieldAsyncFetch?.withScope) {
      return fieldAsyncFetch;
    }

    return fieldAsyncFetch.withScope({
      searchIndex: indexKey.split(',') as SearchIndex[],
      field,
      queryFilter,
      deleted,
    });
  }, [field, indexKey, queryFilter, deleted, fieldAsyncFetch]);
};
