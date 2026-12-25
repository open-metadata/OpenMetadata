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
import {
  ImpactGroup,
  LineageChange,
  LineageDirection,
} from '../../../generated/api/lineage/lineageQuery';
import { EImpactLevel } from '../../LineageTable/LineageTable.interface';
import { makeRow, SCHEMA_FQN } from './ImpactAnalysis.fixtures';
import {
  countMoreOptions,
  DEFAULT_IMPACT_OPTIONS,
  getColumnOptions,
  getImpactFilter,
  getImpactOptions,
  getImpactQuery,
  getTableRows,
  readImpactOptions,
  writeImpactOptions,
} from './ImpactAnalysis.utils';

const ROOT = { type: 'table', id: 'orders-id' };
const COLUMN = `${SCHEMA_FQN}.orders.amount`;

describe('the link of an impact analysis', () => {
  it('gives the defaults for a link without options', () => {
    expect(readImpactOptions('?mode=impact_analysis')).toEqual(
      DEFAULT_IMPACT_OPTIONS
    );
  });

  it('gives back the options that were written to it', () => {
    const options = {
      ...DEFAULT_IMPACT_OPTIONS,
      direction: LineageDirection.Upstream,
      change: LineageChange.DropColumn,
      columns: [COLUMN],
      toDepth: 3,
    };

    expect(
      readImpactOptions(writeImpactOptions('?mode=impact_analysis', options))
    ).toEqual(options);
  });

  it('holds only what is not the default', () => {
    expect(writeImpactOptions('', DEFAULT_IMPACT_OPTIONS)).toBe(
      '?dir=Downstream'
    );
  });

  it('keeps the rest of the link, and goes back to the first page', () => {
    expect(
      writeImpactOptions(
        '?mode=impact_analysis&currentPage=4',
        DEFAULT_IMPACT_OPTIONS
      )
    ).toBe('?mode=impact_analysis&dir=Downstream');
  });

  it('reads the direction and depth of a link made before 2.2', () => {
    const { direction, toDepth } = readImpactOptions(
      '?mode=impact_analysis&dir=Upstream&depth=2'
    );

    expect({ direction, toDepth }).toEqual({
      direction: LineageDirection.Upstream,
      toDepth: 2,
    });
  });

  it.each(['?impact={"cha', '?impact=null', '?impact=[1]', '?depth=many'])(
    'opens with the defaults for the broken link %s',
    (link) => {
      expect(readImpactOptions(link)).toEqual(DEFAULT_IMPACT_OPTIONS);
    }
  );
});

describe('getImpactQuery', () => {
  const scope = { root: ROOT, allColumns: [COLUMN] };

  it('starts at the whole asset when no column is chosen', () => {
    expect(getImpactQuery(DEFAULT_IMPACT_OPTIONS, scope).roots).toEqual([ROOT]);
  });

  it('starts at every column at column level', () => {
    const options = {
      ...DEFAULT_IMPACT_OPTIONS,
      level: EImpactLevel.ColumnLevel,
    };

    expect(getImpactQuery(options, scope).roots).toEqual([
      { ...ROOT, columns: [COLUMN] },
    ]);
  });

  it('searches for a column at column level', () => {
    const options = {
      ...DEFAULT_IMPACT_OPTIONS,
      level: EImpactLevel.ColumnLevel,
    };

    expect(
      getImpactQuery(options, { ...scope, search: 'amount' }).match?.column
    ).toBe('amount');
  });

  it('can be turned back into its options', () => {
    const options = {
      ...DEFAULT_IMPACT_OPTIONS,
      endpointsOnly: true,
      groupBy: ImpactGroup.Owner,
      stopAt: ['dashboard'],
    };

    expect(getImpactOptions(getImpactQuery(options, scope))).toEqual(options);
  });
});

describe('getImpactFilter', () => {
  it('is not set when nothing is filtered', () => {
    expect(
      getImpactFilter(DEFAULT_IMPACT_OPTIONS, { quickFilters: [], search: '' })
    ).toBeUndefined();
  });

  it('joins the chosen group with the filter of a saved analysis', () => {
    const saved = { term: { 'tier.tagFQN': 'Tier.Tier1' } };
    const filter = getImpactFilter(
      {
        ...DEFAULT_IMPACT_OPTIONS,
        group: { field: 'owners.name', value: 'ana', label: 'Ana' },
        savedFilter: JSON.stringify({ query: saved }),
      },
      { quickFilters: [], search: '' }
    );

    expect(JSON.parse(filter ?? '')).toEqual({
      query: { bool: { must: [{ term: { 'owners.name': 'ana' } }, saved] } },
    });
  });
});

describe('getTableRows', () => {
  const rows = [
    makeRow('daily', 1, [
      { name: `${SCHEMA_FQN}.daily.total` },
      { name: `${SCHEMA_FQN}.daily.day` },
    ]),
    makeRow('report', 2),
  ];

  it('has one row for each asset at asset level', () => {
    expect(
      getTableRows(rows, EImpactLevel.TableLevel).map(({ key }) => key)
    ).toEqual(['daily-id', 'report-id']);
  });

  it('has one row for each column, and keeps assets without any', () => {
    expect(
      getTableRows(rows, EImpactLevel.ColumnLevel).map(({ key }) => key)
    ).toEqual([
      `${SCHEMA_FQN}.daily.total`,
      `${SCHEMA_FQN}.daily.day`,
      'report-id',
    ]);
  });

  it('looks for the search text in the column, not in the asset', () => {
    expect(
      getTableRows([rows[0]], EImpactLevel.ColumnLevel, 'DAY').map(
        ({ key }) => key
      )
    ).toEqual([`${SCHEMA_FQN}.daily.day`]);
  });
});

it('lists nested columns with the names they are in', () => {
  expect(
    getColumnOptions([
      {
        name: 'address',
        fullyQualifiedName: 'orders.address',
        children: [{ name: 'city', fullyQualifiedName: 'orders.address.city' }],
      },
    ])
  ).toEqual([
    { value: 'orders.address', label: 'address' },
    { value: 'orders.address.city', label: 'address.city' },
  ]);
});

it('counts the advanced options that are set', () => {
  expect(
    countMoreOptions({
      ...DEFAULT_IMPACT_OPTIONS,
      endpointsOnly: true,
      sources: ['Manual'],
    })
  ).toBe(2);
});
