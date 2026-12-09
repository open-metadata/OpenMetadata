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
import type { Config } from '@react-awesome-query-builder/ui';
import { getCustomPropertySubfields } from '../../../../test/unit/queryBuilderHarness';
import { countFilterConditions } from './CustomPropertyQuickFilter.utils';

jest.mock('../../../../utils/AdvancedSearchClassBase', () =>
  jest.requireActual('../../../../utils/AdvancedSearchClassBase')
);

const fields = {
  extension: {
    label: 'Custom Properties',
    type: '!group',
    subfields: getCustomPropertySubfields(false),
  },
} as unknown as Config['fields'];

const stringRule = (value: string) => ({
  bool: {
    must: [
      {
        bool: {
          must: [
            {
              nested: {
                path: 'customPropertiesTyped',
                ignore_unmapped: true,
                query: {
                  bool: {
                    must: [
                      { term: { 'customPropertiesTyped.name': 'strCP' } },
                      { term: { 'customPropertiesTyped.stringValue': value } },
                    ],
                  },
                },
              },
            },
            { term: { entityType: 'table' } },
          ],
        },
      },
    ],
  },
});

describe('countFilterConditions', () => {
  it('is 0 for no filter or an unreadable one', () => {
    expect(countFilterConditions('', fields)).toBe(0);
    expect(countFilterConditions('{not json', fields)).toBe(0);
  });

  it('counts each condition of an AND and an OR filter', () => {
    const and = {
      query: { bool: { must: [stringRule('a'), stringRule('b')] } },
    };
    const or = {
      query: {
        bool: {
          must: [{ bool: { should: [stringRule('a'), stringRule('b')] } }],
        },
      },
    };

    expect(countFilterConditions(JSON.stringify(and), fields)).toBe(2);
    expect(countFilterConditions(JSON.stringify(or), fields)).toBe(2);
  });
});
