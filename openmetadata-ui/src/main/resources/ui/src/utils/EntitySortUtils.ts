/*
 *  Copyright 2025 Collate.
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

import { isEmpty } from 'lodash';
import { MAX_RESULT_HITS } from '../constants/explore.constants';
import { getEntityName } from './EntityNameUtils';

/**
 * Search keyword holding the label a list shows: the display name, or the name when it is empty.
 * The indexer applies that fallback, and `/search/query` breaks ties on name then id.
 */
export const DISPLAY_NAME_SORT_FIELD = 'displayName.keyword';

/**
 * Total a search-backed list's pager may offer. `from + size` cannot pass the index's
 * `max_result_window`, so pages beyond it fail; the exact total would advertise them.
 */
export const toPageableTotal = (total: number) =>
  Math.min(total, MAX_RESULT_HITS);

/**
 * `sortBy` value the REST list endpoints and the child-field endpoints (columns, schema fields)
 * accept for the same order: lower-cased display name, falling back to name.
 */
export const DISPLAY_NAME_SORT_BY = 'displayName';

/** URL query key a list keeps its Name sort under, unless it shares the page with another list. */
export const NAME_SORT_URL_KEY = 'nameSort';
export const DATA_MODEL_SORT_URL_KEY = 'dataModelSort';
export const FILE_SORT_URL_KEY = 'fileSort';
export const SPREADSHEET_SORT_URL_KEY = 'spreadsheetSort';

export type NameSortOrder = 'asc' | 'desc';

export interface NameSortParams {
  sortBy?: typeof DISPLAY_NAME_SORT_BY;
  sortOrder?: NameSortOrder;
}

/** Query params a REST entity list pages in Name order with; none keeps its default order. */
export const getNameSortParams = (nameSort?: NameSortOrder): NameSortParams =>
  nameSort ? { sortBy: DISPLAY_NAME_SORT_BY, sortOrder: nameSort } : {};

/**
 * The child-field endpoints' `sortBy` for a list's alphabetical order: the label shown (display
 * name, falling back to name) rather than the raw name. Other orders pass through unchanged.
 */
export const toChildFieldSortBy = <T extends string>(sortBy: T) =>
  sortBy === 'name' ? DISPLAY_NAME_SORT_BY : sortBy;

/** The table's own sort-order shape (`Table.interface` SortOrder). */
type TableSortOrder = 'ascend' | 'descend' | null;

export const parseNameSortOrder = (value: unknown): NameSortOrder | undefined =>
  value === 'asc' || value === 'desc' ? value : undefined;

export const toTableSortOrder = (order?: NameSortOrder): TableSortOrder => {
  if (order === 'asc') {
    return 'ascend';
  }

  return order === 'desc' ? 'descend' : null;
};

export const fromTableSortOrder = (
  order?: TableSortOrder
): NameSortOrder | undefined => {
  if (order === 'ascend') {
    return 'asc';
  }

  return order === 'descend' ? 'desc' : undefined;
};

export const columnSorter = (
  col1: { name?: string; displayName?: string },
  col2: { name?: string; displayName?: string }
) => {
  const name1 = getEntityName(col1);
  const name2 = getEntityName(col2);

  return name1.localeCompare(name2);
};

const toSortText = (value: unknown) => (typeof value === 'string' ? value : '');

export const getColumnSorter =
  <T, K extends keyof T>(field: K) =>
  (a: T, b: T) =>
    toSortText(a[field]).localeCompare(toSortText(b[field]));

interface TypedField {
  dataType?: string;
  dataTypeDisplay?: string;
}

const shownDataType = ({ dataType, dataTypeDisplay }: TypedField) =>
  (isEmpty(dataTypeDisplay)
    ? dataType ?? ''
    : dataTypeDisplay ?? ''
  ).toLowerCase();

export const dataTypeSorter = (a: TypedField, b: TypedField) =>
  shownDataType(a).localeCompare(shownDataType(b));
