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

import { uniq } from 'lodash';
import { EntityType } from '../enums/entity.enum';
import type { Domain } from '../generated/entity/domains/domain';
import type { EntityReference } from '../generated/entity/type';
import type {
  QueryFieldInterface,
  QueryFilterInterface,
} from '../pages/ExplorePage/ExplorePage.interface';
import { getEntityReferenceFromEntity } from './EntityReferenceUtils';
import Fqn from './Fqn';

const getDomainSubtreeClauses = (domainFqn: string): QueryFieldInterface[] => [
  { term: { 'domains.fullyQualifiedName': domainFqn } },
  { prefix: { 'domains.fullyQualifiedName': `${domainFqn}.` } },
];

/**
 * The given domain FQNs plus every ancestor domain FQN: an asset in a
 * subdomain may join a Data Product of any domain above it.
 */
export const getDomainFqnsWithAncestors = (domainFQNs: string[]): string[] =>
  uniq(
    domainFQNs.filter(Boolean).flatMap((fqn) => {
      const parts = Fqn.split(fqn);

      return parts.map((_, index) => parts.slice(0, index + 1).join('.'));
    })
  );

export const getQueryFilterToIncludeDomain = (
  domainFqn: string | string[],
  dataProductFqn: string,
  requireDomain = true
): QueryFilterInterface => {
  const must: QueryFieldInterface[] = [];

  // When the "Data Product Domain Validation" rule is disabled the backend
  // permits assigning assets from any domain, so the picker must not scope
  // results to the Data Product's own domain.
  if (requireDomain) {
    // A Data Product can belong to multiple domains and owns the assets of each
    // domain's whole subtree, as the domain's Assets tab lists them.
    const domainFQNs = (Array.isArray(domainFqn) ? domainFqn : [domainFqn])
      .map((fqn) => fqn?.trim())
      .filter((fqn): fqn is string => Boolean(fqn));

    // An empty `terms` query matches no documents. That keeps the rule
    // fail-closed: a domainless Data Product scopes to zero assets rather than
    // silently listing assets from every domain.
    must.push(
      domainFQNs.length
        ? { bool: { should: domainFQNs.flatMap(getDomainSubtreeClauses) } }
        : { terms: { 'domains.fullyQualifiedName': [] } }
    );
  }

  must.push(
    {
      bool: {
        must_not: [
          {
            term: {
              'dataProducts.fullyQualifiedName': dataProductFqn,
            },
          },
        ],
      },
    },
    {
      bool: {
        must_not: [
          {
            terms: {
              entityType: [
                EntityType.DATA_PRODUCT,
                EntityType.TEST_SUITE,
                EntityType.QUERY,
                EntityType.TEST_CASE,
                EntityType.TABLE_COLUMN,
              ],
            },
          },
        ],
      },
    }
  );

  return {
    query: {
      bool: {
        must,
      },
    },
  };
};

export const getQueryFilterToExcludeDomainTerms = (
  fqn: string,
  parentFqn?: string
): QueryFilterInterface => {
  const mustTerm: QueryFieldInterface[] = parentFqn
    ? [
        {
          term: {
            'domains.fullyQualifiedName': parentFqn,
          },
        },
      ]
    : [];

  return {
    query: {
      bool: {
        must: mustTerm.concat([
          {
            bool: {
              must_not: [
                {
                  term: {
                    'domains.fullyQualifiedName': fqn,
                  },
                },
              ],
            },
          },
          {
            bool: {
              must_not: [
                {
                  terms: {
                    entityType: [EntityType.TABLE_COLUMN],
                  },
                },
              ],
            },
          },
        ]),
      },
    },
  };
};

/**
 * Returns an Elasticsearch query filter for fetching assets belonging to a domain,
 * excluding DataProduct entities. Use this for general domain asset listings.
 * @param domainFqn - The fully qualified name of the domain
 */
export const getQueryFilterForDomain = (domainFqn: string) => {
  if (!domainFqn) {
    return { query: { match_none: {} } };
  }

  return {
    query: {
      bool: {
        must: [
          {
            bool: {
              should: [
                {
                  term: {
                    'domains.fullyQualifiedName': domainFqn,
                  },
                },
                {
                  prefix: {
                    'domains.fullyQualifiedName': `${domainFqn}.`,
                  },
                },
              ],
            },
          },
        ],
        must_not: [
          {
            terms: {
              entityType: [EntityType.DATA_PRODUCT, EntityType.TABLE_COLUMN],
            },
          },
        ],
      },
    },
  };
};

/**
 * Returns an Elasticsearch query filter for fetching DataProduct entities within a domain.
 * Unlike getQueryFilterForDomain, this does not exclude any entity types.
 * @param domainFqn - The fully qualified name of the domain
 */
export const getQueryFilterForDataProducts = (domainFqn: string) => {
  if (!domainFqn) {
    return { query: { match_none: {} } };
  }

  return {
    query: {
      bool: {
        must: [
          {
            bool: {
              should: [
                {
                  term: {
                    'domains.fullyQualifiedName': domainFqn,
                  },
                },
                {
                  prefix: {
                    'domains.fullyQualifiedName': `${domainFqn}.`,
                  },
                },
              ],
            },
          },
        ],
      },
    },
  };
};

/**
 * Recursively checks if a domain exists in the hierarchy
 * @param domain The domain to search in
 * @param searchDomain The domain to search for
 * @returns boolean indicating if the domain exists
 */
export const isDomainExist = (
  domain: Domain,
  searchDomainFqn: string
): boolean => {
  if (domain.fullyQualifiedName === searchDomainFqn) {
    return true;
  }

  if (domain.children?.length) {
    return domain.children.some((child) =>
      isDomainExist(child as unknown as Domain, searchDomainFqn)
    );
  }

  return false;
};

export const initializeDomainEntityRef = (
  domains: EntityReference[],
  activeDomainKey: string
) => {
  const domain = domains.find((item) => {
    return item.fullyQualifiedName === activeDomainKey;
  });
  if (domain) {
    return getEntityReferenceFromEntity(domain, EntityType.DOMAIN);
  }

  return undefined;
};

export const domainBuildESQuery = (
  filters: Record<string, string[]>,
  baseFilter?: string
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
    if (!values || values.length === 0) {
      continue;
    }

    if (values.length === 1) {
      query.query.bool.must.push({
        term: {
          [filterKey]: values[0],
        },
      });
    } else {
      query.query.bool.must.push({
        terms: {
          [filterKey]: values,
        },
      });
    }
  }

  return query;
};

/**
 * True when an entity with `domains` sits outside the navbar selection `activeDomainFqn`. A
 * sub-domain of the selection counts as inside; entities without a domain are never outside.
 */
export const isOutsideSelectedDomain = (
  domains: EntityReference[] | undefined,
  activeDomainFqn: string,
  allDomainsValue: string
): boolean => {
  if (activeDomainFqn === allDomainsValue || !domains?.length) {
    return false;
  }

  return !domains.some(
    ({ fullyQualifiedName }) =>
      fullyQualifiedName === activeDomainFqn ||
      fullyQualifiedName?.startsWith(`${activeDomainFqn}.`)
  );
};
