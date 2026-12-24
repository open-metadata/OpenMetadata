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
import { PAGE_SIZE_MEDIUM } from '../../../constants/constants';
import { EntityType } from '../../../enums/entity.enum';
import { SearchIndex } from '../../../enums/search.enum';
import { useSearchPicker } from '../../../hooks/useSearchPicker';
import { searchQuery } from '../../../rest/searchAPI';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { MetricFormSelectItem } from './AddMetricForm.types';

// Metric references are keyed by FQN: the create API resolves parent and related metrics by name.
const fetchMetricOptions = async (
  searchText: string
): Promise<MetricFormSelectItem[]> => {
  const response = await searchQuery({
    pageNumber: 1,
    pageSize: PAGE_SIZE_MEDIUM,
    query: searchText,
    searchIndex: SearchIndex.METRIC,
  });

  return response.hits.hits.flatMap(({ _source: source }) => {
    const fullyQualifiedName = source.fullyQualifiedName ?? source.name;

    return fullyQualifiedName
      ? [
          {
            id: fullyQualifiedName,
            label: getEntityName(source),
            supportingText: fullyQualifiedName,
            value: {
              id: fullyQualifiedName,
              type: EntityType.METRIC,
              name: source.name,
              displayName: source.displayName,
              fullyQualifiedName,
            },
          },
        ]
      : [];
  });
};

export const useMetricOptions = () =>
  useSearchPicker('metric-options', fetchMetricOptions);
