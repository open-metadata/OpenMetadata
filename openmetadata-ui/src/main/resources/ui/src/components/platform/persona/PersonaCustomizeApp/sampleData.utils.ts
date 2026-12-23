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

import { QueryClient } from '@tanstack/react-query';
import { startCase } from 'lodash';
import { LandingPageWidgetKeys } from '../../../../enums/CustomizablePage.enum';
import { EntityType } from '../../../../enums/entity.enum';
import { DataProduct } from '../../../../generated/entity/domains/dataProduct';
import { Domain } from '../../../../generated/entity/domains/domain';
import { EntityReference } from '../../../../generated/entity/type';
import { PageType } from '../../../../generated/system/ui/page';
import { DATA_PRODUCTS_QUERY_KEY } from '../../../../hooks/useDataProducts';
import {
  DOMAIN_OVERVIEW_QUERY_KEY,
  emptyFqnsOf,
  OverviewFilter,
  OverviewOrder,
} from '../../../../hooks/useDomainOverview';
import { getGlossaryChildTermsForCustomization } from '../../../../utils/CustomizeGlossaryTerm/CustomizeGlossaryTermPureUtils';
import { getDummyDataByPage } from '../../../../utils/CustomizePage/CustomizePageDispatchUtils';
import dataMarketplaceClassBase from '../../../../utils/DataMarketplace/DataMarketplaceClassBase';
import { getEntityName } from '../../../../utils/EntityNameUtils';
import type { PersonaAppMode } from '../../../discovery/personal-space/Profile/tabs/personas/Personas.types';
import { PreviewListing, PreviewRow } from './PersonaCustomizeApp.types';

const SAMPLE_OWNERS: EntityReference[] = [
  {
    id: 'sample-owner-1',
    type: EntityType.USER,
    name: 'alex.rivera',
    displayName: 'Alex Rivera',
  },
];

const SAMPLE_ASSET_COUNTS = [24, 12, 8];

// Later than any stale time, so the sandbox never refetches the seeded data.
const FAR_FUTURE = Number.MAX_SAFE_INTEGER;

type OverviewEntity = Domain | DataProduct;

const seedOverview = (
  client: QueryClient,
  baseKey: string[],
  entities: OverviewEntity[],
  orders: OverviewOrder[] | [undefined]
) => {
  const counts = Object.fromEntries(
    entities.map((entity, index) => [
      entity.fullyQualifiedName,
      SAMPLE_ASSET_COUNTS[index % SAMPLE_ASSET_COUNTS.length],
    ])
  );
  // The first entity has no owner, so each of the card's filters differs.
  const sources = entities.map((entity, index) => ({
    ...entity,
    owners: index === 0 ? [] : SAMPLE_OWNERS,
  }));
  const rowsByFilter: Record<OverviewFilter, unknown[]> = {
    [OverviewFilter.ALL]: sources,
    [OverviewFilter.NO_OWNER]: sources.slice(0, 1),
    [OverviewFilter.EMPTY]: [],
  };
  const seed = (key: unknown[], data: unknown) =>
    client.setQueryData([...baseKey, ...key], data, { updatedAt: FAR_FUTURE });

  seed(['counts'], counts);
  seed(['unowned'], rowsByFilter[OverviewFilter.NO_OWNER].length);
  seed(['domains'], 1);
  Object.entries(rowsByFilter).forEach(([filter, rows]) =>
    orders.forEach((order) =>
      seed(
        [
          'list',
          filter,
          ...(order ? [order] : []),
          filter === OverviewFilter.EMPTY ? emptyFqnsOf(counts) : [],
        ],
        { sources: rows }
      )
    )
  );
};

/**
 * A query client holding sample data under the keys the Home widgets read, so
 * the real widgets render without knowing they are in a preview.
 */
export const createSampleQueryClient = () => {
  const client = new QueryClient({
    defaultOptions: {
      queries: {
        gcTime: Infinity,
        refetchOnReconnect: false,
        refetchOnWindowFocus: false,
        retry: false,
      },
    },
  });
  const [domain] = dataMarketplaceClassBase.getDummyDomains();

  seedOverview(
    client,
    DOMAIN_OVERVIEW_QUERY_KEY,
    dataMarketplaceClassBase.getDummyDomains(),
    [undefined]
  );
  seedOverview(
    client,
    DATA_PRODUCTS_QUERY_KEY,
    dataMarketplaceClassBase.getDummyDataProducts().map((product) => ({
      ...product,
      domains: [
        { id: domain.id, type: EntityType.DOMAIN, name: getEntityName(domain) },
      ],
    })),
    Object.values(OverviewOrder)
  );

  return client;
};

const SEEDED_WIDGET_KEYS: string[] = [
  LandingPageWidgetKeys.DOMAINS,
  LandingPageWidgetKeys.DATA_PRODUCTS,
];

/**
 * Whether a Home widget renders for real. The seeded ones do. Curated assets
 * does while editing, because its rule is part of the layout and is set inside
 * the widget. The rest would show the admin's own data, or act on it.
 */
export const hasLiveWidget = (widgetKey: string, mode: PersonaAppMode) =>
  [
    ...SEEDED_WIDGET_KEYS,
    ...(mode === 'edit' ? [LandingPageWidgetKeys.CURATED_ASSETS] : []),
  ].some((key) => widgetKey.startsWith(key));

interface SampleEntity {
  id?: string;
  name?: string;
  displayName?: string;
  description?: string;
  domainType?: string;
}

const getSampleEntities = (pageType: PageType): SampleEntity[] => {
  const terms = getGlossaryChildTermsForCustomization();

  switch (pageType) {
    case PageType.Domain:
      return dataMarketplaceClassBase.getDummyDomains();
    case PageType.DataProduct:
      return dataMarketplaceClassBase.getDummyDataProducts();
    case PageType.Glossary:
      return terms.slice(0, 1).flatMap(({ glossary }) => glossary ?? []);
    case PageType.GlossaryTerm:
      return terms;
    default:
      return [getDummyDataByPage(pageType) as SampleEntity];
  }
};

/** Sample rows for a listing page, each one opening its type's details page. */
export const getPreviewRows = ({
  pageTypes = [],
  rows,
}: PreviewListing): PreviewRow[] =>
  rows ??
  pageTypes.flatMap((pageType) =>
    getSampleEntities(pageType).map((entity, index) => ({
      id: `${pageType}-${entity.id ?? index}`,
      name: getEntityName(entity) || startCase(pageType),
      description: entity.description,
      pageType,
      entity: entity as PreviewRow['entity'],
      cells: {
        type: startCase(pageType),
        ...(entity.domainType ? { domainType: entity.domainType } : {}),
      },
    }))
  );

/** Shown under the first sample domain, so the tree view reads as a tree. */
export const SAMPLE_SUB_DOMAIN_ROWS: PreviewRow[] = [
  'Platform',
  'Data Science',
].map((name) => ({
  id: `sub-domain-${name}`,
  name,
  pageType: PageType.Domain,
  entity: { id: name, name } as Domain,
}));
