/*
 *  Copyright 2022 Collate.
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

import { AxiosResponse } from 'axios';
import { ReactNode } from 'react';
import { EntityFields } from '../../enums/AdvancedSearch.enum';
import { SearchIndex } from '../../enums/search.enum';
import { AggregationRequest } from '../../generated/search/aggregationRequest';
import { ExploreSearchIndex } from '../../interface/discovery/explore.interface';
import { Aggregations, SearchResponse } from '../../interface/search.interface';
import { SearchDropdownOption } from '../SearchDropdown/SearchDropdown.interface';
import { ExploreQuickFilterField } from './ExplorePage.interface';

/** Posts an independent filter's option aggregation and returns its buckets. */
export type PostAggregation = (
  request: AggregationRequest
) => Promise<AxiosResponse<SearchResponse<ExploreSearchIndex>>>;

export interface ExploreQuickFiltersProps {
  index: SearchIndex | SearchIndex[];
  fields: Array<ExploreQuickFilterField>;
  aggregations?: Aggregations;
  onFieldValueSelect: (field: ExploreQuickFilterField) => void;
  onAdvanceSearch?: () => void;
  showDeleted?: boolean;
  onChangeShowDeleted?: (showDeleted: boolean) => void;
  independent?: boolean; // flag to indicate if the filters are independent of aggregations
  fieldsWithNullValues?: EntityFields[];
  defaultQueryFilter?: Record<string, unknown>;
  showSelectedCounts?: boolean; // flag to show counts instead of labels for selected filters
  optionPageSize?: number;
  additionalActions?: ReactNode;
  // Apply each selection to the query immediately (no Update button). Opt-in for the Explore page.
  immediateApply?: boolean;
  // Helper text shown at the bottom of each filter dropdown when immediateApply is enabled.
  helperText?: string;
  untitledDropdown?: boolean;
  // Draw a visible border around each filter trigger instead of the borderless look.
  bordered?: boolean;
  // Draws each filter's button in place of the built-in one, given its label and
  // what is picked in it. The filters then lie in the caller's own row.
  renderTrigger?: (
    label: string,
    selected: SearchDropdownOption[]
  ) => ReactNode;
  // Query the facet counts narrow to, for hosts outside Explore whose URL
  // carries no `search` param (e.g. the AI-mode global search).
  searchText?: string;
  // Hosts outside Explore (e.g. the AI-mode global search) set this so facet
  // counts ignore the page behind them: its `showDeleted` URL param and NLP mode.
  ignoreHostSearchState?: boolean;
  // Keep every filter on one line instead of wrapping; the host scrolls it.
  singleLine?: boolean;
  // Where independent filters fetch their options; `/search/aggregate` when
  // unset. The lineage graph sets it to aggregate over its whole lineage.
  postAggregation?: PostAggregation;
  // Show at most this many filters on the bar; the rest wait under a
  // "More filters" menu until opened or given a value.
  maxVisibleFields?: number;
  // Extra entries for the "More filters" menu, e.g. Custom Properties.
  moreFilterItems?: MoreFilterItem[];
}

// Menu-added filters control their open state; bar filters keep their own.
export interface FilterOpenState {
  controlProps: { isOpen?: boolean };
  onOpenChange: (open: boolean) => void;
}

export interface MoreFilterItem {
  key: string;
  label: string;
  onSelect: () => void;
}
