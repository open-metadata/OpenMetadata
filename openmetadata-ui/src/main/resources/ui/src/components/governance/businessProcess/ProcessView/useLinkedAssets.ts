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

import { useQuery } from '@tanstack/react-query';
import { useMemo } from 'react';
import { SearchIndex } from '../../../../enums/search.enum';
import { BusinessProcessLinks } from '../../../../generated/api/data/businessProcessLinks';
import { fetchTestCaseStatusByEntity } from '../../../../rest/dataQualityDashboardAPI';
import { searchQuery } from '../../../../rest/searchAPI';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import {
  byHealth,
  countTests,
  groupAssetLinks,
  LinkedAsset,
} from './linkedAssets.utils';

/**
 * The data assets a process links, each with the owner, tier and test results its health is read
 * from: one catalog search and one test report for all of them. Undefined until both have answered,
 * so no asset shows a health it does not have.
 */
export const useLinkedAssets = (links?: BusinessProcessLinks) => {
  const grouped = useMemo(() => groupAssetLinks(links), [links]);
  const ids = grouped.map(({ entity }) => entity.id).sort();
  const fqns = grouped
    .map(({ entity }) => entity.fullyQualifiedName ?? '')
    .filter(Boolean)
    .sort();
  const enabled = ids.length > 0;

  const catalog = useQuery({
    queryKey: ['businessProcessLinkedCatalog', ids],
    queryFn: () =>
      searchQuery({
        searchIndex: SearchIndex.DATA_ASSET,
        queryFilter: { query: { bool: { must: [{ terms: { id: ids } }] } } },
        pageNumber: 1,
        pageSize: ids.length,
        fetchSource: true,
        includeFields: ['id', 'owners', 'tier'],
      }),
    enabled,
  });
  const tests = useQuery({
    queryKey: ['businessProcessLinkedTests', fqns],
    queryFn: () => fetchTestCaseStatusByEntity(fqns),
    enabled: fqns.length > 0,
  });

  const isSettled =
    !enabled || (!catalog.isLoading && (fqns.length === 0 || !tests.isLoading));

  return useMemo((): LinkedAsset[] | undefined => {
    if (!isSettled) {
      return undefined;
    }
    const sources = new Map(
      (catalog.data?.hits.hits ?? []).map(({ _source }) => [
        _source.id,
        _source,
      ])
    );
    const counts = countTests(tests.data?.data ?? []);

    return grouped
      .map((asset) => {
        const source = sources.get(asset.entity.id);

        return {
          ...asset,
          tests: counts[asset.entity.fullyQualifiedName ?? ''],
          hasOwner: source ? Boolean(source.owners?.length) : undefined,
          tier: source?.tier ? getEntityName(source.tier) : undefined,
        };
      })
      .sort(byHealth);
  }, [catalog.data, grouped, isSettled, tests.data]);
};
