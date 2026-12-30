/*
 *  Copyright 2024 Collate.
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
import { PAGE_SIZE_BASE } from '../../../../../constants/constants';
import { SearchIndex } from '../../../../../enums/search.enum';
import { Domain } from '../../../../../generated/entity/domains/domain';
import { SearchResponse } from '../../../../../interface/search.interface';
import domainClassBase from '../../../../../utils/Domain/DomainClassBase';
import { useListingData } from '../../compositions/useListingData';
import { CellRenderer, ColumnConfig, ListingData } from '../../shared/types';
import { useDomainColumns } from '../ui/useDomainColumns';
import { useDomainRenderers } from '../ui/useDomainRenderers';

const transformSearchResults = (response: SearchResponse<SearchIndex.DOMAIN>) =>
  response.hits.hits.map((hit) => hit._source);

interface UseDomainListingConfig {
  baseFilter?: string;
  /** Run the search as a natural-language query while the NLQ toggle is on. */
  enableNlq?: boolean;
  /** Apply the URL's Custom Properties filter. */
  enableCustomPropertyFilter?: boolean;
  nameLabelKey?: string;
  pageSize?: number;
  pageSizeOptions?: number[];
  basePath?: string;
  includeOwners?: boolean;
  includeGlossaryTerms?: boolean;
  includeDomainType?: boolean;
  includeClassificationTags?: boolean;
  customColumns?: ColumnConfig<Domain>[];
  customRenderers?: CellRenderer<Domain>;
  isSubDomain?: boolean;
  searchKey?: string;
}

export const useDomainListing = (
  config: UseDomainListingConfig = {}
): ListingData<Domain> => {
  const {
    searchKey = 'q',
    baseFilter = '',
    enableNlq = false,
    enableCustomPropertyFilter,
    nameLabelKey = 'label.domain',
    pageSize = PAGE_SIZE_BASE,
    pageSizeOptions,
    basePath = '/domain',
    includeOwners = true,
    includeGlossaryTerms = true,
    includeDomainType = true,
    includeClassificationTags = true,
    customColumns = [],
    customRenderers = {},
    isSubDomain = false,
  } = config;

  // Memoize domain atom configurations to ensure stability (like DataProduct pattern)
  const domainColumnsConfig = useMemo(
    () => ({
      nameLabelKey,
      includeOwners,
      includeGlossaryTerms,
      includeDomainType,
      includeClassificationTags,
      customColumns,
    }),
    [
      nameLabelKey,
      includeOwners,
      includeGlossaryTerms,
      includeDomainType,
      includeClassificationTags,
      customColumns,
    ]
  );

  const domainRenderersConfig = useMemo(
    () => ({
      includeDomainTypeChip: includeDomainType,
      customRenderers,
    }),
    [includeDomainType, customRenderers]
  );

  // Use domain-specific atoms with stable configurations
  const { columns } = useDomainColumns(domainColumnsConfig);
  const { renderers } = useDomainRenderers(domainRenderersConfig);
  // Define filterKeys for domain filters
  const filterKeys = useMemo(
    () => domainClassBase.getListingQuickFilterKeys(isSubDomain),
    [isSubDomain]
  );
  const filterConfigs = useMemo(
    () => domainClassBase.getListingFilters(isSubDomain),
    [isSubDomain]
  );

  // Use generic listing composition with domain-specific configuration
  const listingData = useListingData<Domain, SearchIndex.DOMAIN>({
    searchIndex: SearchIndex.DOMAIN,
    transform: transformSearchResults,
    baseFilter,
    pageSize,
    pageSizeOptions,
    filterKeys,
    filterConfigs,
    columns,
    renderers,
    basePath,
    searchKey,
    enableNlq,
    enableCustomPropertyFilter,
  });

  return listingData;
};
