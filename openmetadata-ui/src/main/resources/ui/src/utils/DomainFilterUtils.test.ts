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

import { EntityType } from '../enums/entity.enum';
import {
  getDomainFqnsWithAncestors,
  getQueryFilterToIncludeDomain,
} from './DomainFilterUtils';

describe('getQueryFilterToIncludeDomain', () => {
  const domainFqn = 'Domain.A';
  const dataProductFqn = 'Domain.A.DataProduct1';

  const getMustClauses = (
    ...args: Parameters<typeof getQueryFilterToIncludeDomain>
  ) => {
    const must = getQueryFilterToIncludeDomain(...args).query.bool?.must;

    if (Array.isArray(must)) {
      return must;
    }

    return must ? [must] : [];
  };

  const subtreeOf = (...fqns: string[]) => ({
    bool: {
      should: fqns.flatMap((fqn) => [
        { term: { 'domains.fullyQualifiedName': fqn } },
        { prefix: { 'domains.fullyQualifiedName': `${fqn}.` } },
      ]),
    },
  });

  it('should scope results to the domain and its subdomains by default', () => {
    const must = getMustClauses(domainFqn, dataProductFqn);

    expect(must).toContainEqual(subtreeOf(domainFqn));
  });

  it('should scope results to the domain subtree when domain is required', () => {
    const must = getMustClauses(domainFqn, dataProductFqn, true);

    expect(must).toContainEqual(subtreeOf(domainFqn));
  });

  it('should not scope results to the domain when domain is not required', () => {
    const must = getMustClauses(domainFqn, dataProductFqn, false);

    expect(must).not.toContainEqual(subtreeOf(domainFqn));
  });

  it('should scope to every domain subtree when the Data Product spans multiple domains', () => {
    const domains = ['Domain.A', 'Domain.B'];
    const must = getMustClauses(domains, dataProductFqn, true);

    expect(must).toContainEqual(subtreeOf(...domains));
    expect(must).not.toContainEqual({
      term: { 'domains.fullyQualifiedName': 'Domain.A, Domain.B' },
    });
  });

  it('should fail closed with an empty terms query when domain is required but no domain is present', () => {
    const must = getMustClauses([], dataProductFqn, true);

    // An empty `terms` query matches no documents, so a domainless Data
    // Product scopes to zero assets instead of every domain.
    expect(must).toContainEqual({
      terms: { 'domains.fullyQualifiedName': [] },
    });
  });

  it('should not add any domain clause when domain is not required', () => {
    const must = getMustClauses([], dataProductFqn, false);

    expect(
      must.some(
        (clause) =>
          'term' in clause ||
          'terms' in clause ||
          (clause.bool && 'should' in clause.bool)
      )
    ).toBe(false);
  });

  it('should always exclude the already assigned data product and non-assignable entity types', () => {
    [true, false].forEach((requireDomain) => {
      const must = getMustClauses(domainFqn, dataProductFqn, requireDomain);

      expect(must).toContainEqual({
        bool: {
          must_not: [
            {
              term: { 'dataProducts.fullyQualifiedName': dataProductFqn },
            },
          ],
        },
      });
      expect(must).toContainEqual({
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
      });
    });
  });
});

describe('getDomainFqnsWithAncestors', () => {
  it('adds every ancestor of each domain, once', () => {
    expect(getDomainFqnsWithAncestors(['A.SubB.SubC', 'A.Other'])).toEqual([
      'A',
      'A.SubB',
      'A.SubB.SubC',
      'A.Other',
    ]);
  });

  it('keeps quoted names that contain a dot whole', () => {
    expect(getDomainFqnsWithAncestors(['"A.B".C'])).toEqual([
      '"A.B"',
      '"A.B".C',
    ]);
  });

  it('ignores empty FQNs', () => {
    expect(getDomainFqnsWithAncestors(['', 'A'])).toEqual(['A']);
  });
});

