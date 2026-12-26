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

import { PERSONA_PREVIEW_PAGES } from '../../../../constants/platform/personaPreviewPages.constants';
import { PageType } from '../../../../generated/system/ui/page';
import { DATA_PRODUCTS_QUERY_KEY } from '../../../../hooks/useDataProducts';
import { DOMAIN_OVERVIEW_QUERY_KEY } from '../../../../hooks/useDomainOverview';
import { PreviewListing } from './PersonaCustomizeApp.types';
import { createSampleQueryClient, getPreviewRows } from './sampleData.utils';

const listings = PERSONA_PREVIEW_PAGES.filter(
  (page): page is PreviewListing => page.kind === 'listing'
);

describe('getPreviewRows', () => {
  it.each(listings.map((listing) => [listing.path, listing] as const))(
    'gives %s named rows with unique ids for every details page it opens',
    (_, listing) => {
      const rows = getPreviewRows(listing);

      expect(new Set(rows.map(({ pageType }) => pageType))).toEqual(
        new Set(listing.pageTypes)
      );
      expect(new Set(rows.map(({ id }) => id)).size).toBe(rows.length);
      expect(rows.filter(({ name }) => !name.trim())).toEqual([]);
    }
  );

  it('shows the domain type of a domain', () => {
    const [row] = getPreviewRows({
      kind: 'listing',
      path: '/domain',
      titleKey: 'label.domain-plural',
      pageTypes: [PageType.Domain],
    });

    expect(row.cells?.domainType).toBeTruthy();
  });

  it('uses the rows a page brings itself', () => {
    const rows = [{ id: 'r1', name: 'Request' }];

    expect(
      getPreviewRows({ kind: 'listing', path: '/x', titleKey: 'x', rows })
    ).toBe(rows);
  });
});

describe('createSampleQueryClient', () => {
  it.each([
    ['domains', DOMAIN_OVERVIEW_QUERY_KEY],
    ['data products', DATA_PRODUCTS_QUERY_KEY],
  ])('holds %s that never go stale', (_, key) => {
    const queries = createSampleQueryClient()
      .getQueryCache()
      .findAll({ queryKey: key });

    expect(queries.length).toBeGreaterThan(0);
    expect(queries.every((query) => !query.isStaleByTime(5 * 60 * 1000))).toBe(
      true
    );
  });
});
