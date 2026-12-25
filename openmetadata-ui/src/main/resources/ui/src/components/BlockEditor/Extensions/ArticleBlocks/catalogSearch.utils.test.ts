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

import { SearchSourceAlias } from '../../../../interface/search.interface';
import { toCatalogOption, toCatalogQuery } from './catalogSearch.utils';

const toOption = (source: object) =>
  toCatalogOption(source as SearchSourceAlias);

describe('toCatalogQuery', () => {
  it.each([
    ['words', ' late payments ', 'late payments'],
    [
      'a page',
      'https://om.io/table/sf.raw.bureau.loans',
      'sf.raw.bureau.loans',
    ],
    [
      'a tab of a page',
      'https://om.io/table/sf.raw.bureau.loans/lineage?x=1',
      'sf.raw.bureau.loans',
    ],
    ['a page with a name of one part', 'https://om.io/metric/late', 'late'],
    [
      'a name that was escaped',
      'https://om.io/table/sf.raw.%22a.b%22.x',
      'sf.raw."a.b".x',
    ],
    ['an escape that is cut short', 'https://om.io/table/a.b%2', 'a.b%2'],
    ['an address without a page', 'https://om.io', ''],
    [
      'words after an address',
      'https://om.io/x is down',
      'https://om.io/x is down',
    ],
  ])('reads %s', (_, typed, query) => {
    expect(toCatalogQuery(typed)).toBe(query);
  });
});

describe('toCatalogOption', () => {
  it('says what a data asset is, where it is and who owns it', () => {
    expect(
      toOption({
        id: 't1',
        entityType: 'table',
        name: 'loans',
        fullyQualifiedName: 'Snowflake.raw.bureau.loans',
        owners: [{ id: 'o1', type: 'team', name: 'Credit Risk' }],
        tier: { tagFQN: 'Tier.Tier1' },
        certification: {
          tagLabel: { tagFQN: 'Certification.Gold', displayName: 'Gold' },
        },
      })
    ).toEqual({
      id: 't1',
      entityType: 'table',
      name: 'loans',
      detail: 'label.table · Snowflake › raw › bureau · Credit Risk',
      chips: ['Tier1', 'Gold'],
    });
  });

  it.each([
    [
      'a metric by what it means',
      { entityType: 'metric', name: 'late', description: '<p>Share late</p>' },
      'Share late',
    ],
    [
      'a metric nobody described by its owner',
      { entityType: 'metric', name: 'late', owners: [{ name: 'Risk' }] },
      'Risk',
    ],
    [
      'a term by its glossary and meaning',
      {
        entityType: 'glossaryTerm',
        name: 'Late',
        fullyQualifiedName: 'Credit.Late',
        description: 'Past due',
      },
      'Credit · Past due',
    ],
  ])('tells %s', (_, source, detail) => {
    expect(toOption(source).detail).toBe(detail);
  });
});
