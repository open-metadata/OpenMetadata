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

import { Box } from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import NoSearchResultsPlaceholder from '../../../common/EmptyPlaceholder/NoSearchResultsPlaceholder';

export interface GlobalSearchNoResultsProps {
  query: string;
  /** The type searched in; empty for all of them. */
  scopeLabel: string;
  /** Opened for one type, such as chats, so there is no tab to widen the search with. */
  isScoped: boolean;
  /** The reader's own filters narrow the type. */
  isFiltered: boolean;
  /** Replaces the default hint, e.g. to point at the query action. */
  emptyHintKey?: string;
  onClearFilters: () => void;
  onSearchEverywhere: () => void;
}

/** Says what was searched for and where, and offers what would widen the search. */
const GlobalSearchNoResults = ({
  emptyHintKey = 'message.global-search-no-result-hint',
  isFiltered,
  isScoped,
  query,
  scopeLabel,
  onClearFilters,
  onSearchEverywhere,
}: GlobalSearchNoResultsProps) => {
  const { t } = useTranslation();
  const clearFilters = {
    key: 'clear-filters',
    label: t('label.clear-filter-plural'),
    onClick: onClearFilters,
  };
  const searchEverywhere = {
    key: 'search-everywhere',
    label: t('label.search-everywhere'),
    onClick: onSearchEverywhere,
  };

  return (
    <Box className="tw:relative tw:h-80" data-testid="global-search-empty">
      <NoSearchResultsPlaceholder
        actions={[
          isFiltered ? clearFilters : [],
          isFiltered || isScoped ? searchEverywhere : [],
        ].flat()}
        description={t(
          isFiltered ? 'message.filters-may-hide-what-you-need' : emptyHintKey
        )}
        title={
          scopeLabel
            ? t('message.global-search-no-type-match', {
                type: scopeLabel,
                query,
              })
            : t('message.global-search-no-result', { query })
        }
      />
    </Box>
  );
};

export default GlobalSearchNoResults;
