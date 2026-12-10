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
  hasColumnTransformations,
  parseColumnTransformations,
} from './columnTransformation.utils';

describe('parseColumnTransformations', () => {
  it('reads a type on its own', () => {
    expect(parseColumnTransformations('DIRECT')).toEqual([
      { type: 'DIRECT', masking: false },
    ]);
  });

  it('reads type, subtype, description and masking', () => {
    expect(
      parseColumnTransformations('DIRECT/TRANSFORMATION (sha2(email)) [masked]')
    ).toEqual([
      {
        type: 'DIRECT',
        subtype: 'TRANSFORMATION',
        description: 'sha2(email)',
        masking: true,
      },
    ]);
  });

  it('reads several labels in producer order', () => {
    expect(
      parseColumnTransformations('DIRECT/AGGREGATION, INDIRECT/FILTER')
    ).toEqual([
      { type: 'DIRECT', subtype: 'AGGREGATION', masking: false },
      { type: 'INDIRECT', subtype: 'FILTER', masking: false },
    ]);
  });

  it('keeps a comma inside a description in one label', () => {
    expect(
      parseColumnTransformations(
        'DIRECT/TRANSFORMATION (COALESCE(a, b)), INDIRECT/JOIN'
      )
    ).toEqual([
      {
        type: 'DIRECT',
        subtype: 'TRANSFORMATION',
        description: 'COALESCE(a, b)',
        masking: false,
      },
      { type: 'INDIRECT', subtype: 'JOIN', masking: false },
    ]);
  });

  it('accepts a lower-case type from a producer', () => {
    expect(parseColumnTransformations('indirect/sort')).toEqual([
      { type: 'INDIRECT', subtype: 'SORT', masking: false },
    ]);
  });

  it.each([
    ['an empty value', ''],
    ['no value', undefined],
    ['a SQL function', 'SUM(amount)'],
    ['a function name', 'CONCAT'],
    ['a legacy transformation type', 'IDENTITY'],
    ['a label beside free text', 'DIRECT, sum of amount'],
    ['unbalanced parentheses', 'DIRECT (SUM(amount)'],
    ['a stray closing parenthesis', 'DIRECT) ('],
  ])('returns undefined for %s', (_, value) => {
    expect(parseColumnTransformations(value)).toBeUndefined();
  });
});

describe('hasColumnTransformations', () => {
  it('is true for a mapping labelled by OpenLineage', () => {
    expect(
      hasColumnTransformations({
        fromColumns: ['a'],
        toColumn: 'x',
        function: 'INDIRECT/FILTER',
      })
    ).toBe(true);
  });

  it('is false for a mapping without a function or with a SQL function', () => {
    expect(
      hasColumnTransformations({ fromColumns: ['a'], toColumn: 'x' })
    ).toBe(false);
    expect(
      hasColumnTransformations({
        fromColumns: ['a'],
        toColumn: 'x',
        function: 'SUM(a)',
      })
    ).toBe(false);
  });
});
