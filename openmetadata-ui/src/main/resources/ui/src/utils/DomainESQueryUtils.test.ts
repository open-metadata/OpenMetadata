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

import { domainBuildESQuery } from './DomainESQueryUtils';

describe('domainBuildESQuery', () => {
  const baseClause = { term: { entityType: 'domain' } };
  const baseFilter = JSON.stringify({
    query: { bool: { must: [baseClause] } },
  });

  it('keeps an "any" custom property filter as one required clause', () => {
    const anyOf = {
      bool: {
        should: [
          { term: { 'extension.region': 'emea' } },
          { term: { 'extension.region': 'apac' } },
        ],
      },
    };

    expect(
      domainBuildESQuery(
        { 'owners.name': ['alice'], 'tags.tagFQN': ['a', 'b'] },
        baseFilter,
        JSON.stringify({ query: anyOf })
      )
    ).toEqual({
      query: {
        bool: {
          must: [
            baseClause,
            { term: { 'owners.name': 'alice' } },
            { terms: { 'tags.tagFQN': ['a', 'b'] } },
            { bool: { must: [anyOf] } },
          ],
        },
      },
    });
  });

  it.each([undefined, '', 'not json'])(
    'adds no clause for the custom property filter %p',
    (customPropertyFilter) => {
      expect(domainBuildESQuery({}, baseFilter, customPropertyFilter)).toEqual({
        query: { bool: { must: [baseClause] } },
      });
    }
  );
});
