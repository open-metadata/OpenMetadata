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

// Kept out of DomainFilterUtils: the custom property filter needs ExplorePureUtils,
// and DomainFilterUtils sits on the entity detail page's static graph (via dataProductAPI).
import { getCustomPropertyQueryFilter } from './ExplorePureUtils';

export const domainBuildESQuery = (
  filters: Record<string, string[]>,
  baseFilter?: string,
  customPropertyFilter?: string
): Record<string, unknown> => {
  let query = baseFilter ? JSON.parse(baseFilter) : null;

  if (!query) {
    query = {
      query: {
        bool: {
          must: [],
        },
      },
    };
  }

  if (!query.query) {
    query.query = { bool: { must: [] } };
  }
  if (!query.query.bool) {
    query.query.bool = { must: [] };
  }
  if (!query.query.bool.must) {
    query.query.bool.must = [];
  }

  for (const [filterKey, values] of Object.entries(filters)) {
    if (!values?.length) {
      continue;
    }

    query.query.bool.must.push(
      values.length === 1
        ? { term: { [filterKey]: values[0] } }
        : { terms: { [filterKey]: values } }
    );
  }

  const customPropertyQuery =
    getCustomPropertyQueryFilter(customPropertyFilter);
  if (customPropertyQuery) {
    query.query.bool.must.push(customPropertyQuery.query);
  }

  return query;
};
