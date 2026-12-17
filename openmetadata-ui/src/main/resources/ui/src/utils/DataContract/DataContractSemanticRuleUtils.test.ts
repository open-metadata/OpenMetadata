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
import { EntityReferenceFields } from '../../enums/AdvancedSearch.enum';
import { searchQuery } from '../../rest/searchAPI';
import { getSematicRuleFields } from './DataContractSemanticRuleUtils';

jest.mock('../../rest/searchAPI', () => ({
  searchQuery: jest.fn(),
}));

const mockSearchQuery = searchQuery as jest.Mock;

const optionsFor = (fieldKey: EntityReferenceFields) => {
  // RAQB's `FieldOrGroup` union does not narrow to a group by key.
  const field = getSematicRuleFields()[fieldKey] as unknown as {
    subfields: {
      tagFQN: { fieldSettings: { asyncFetch: (search: string) => unknown } };
    };
  };

  return field.subfields.tagFQN.fieldSettings.asyncFetch(
    'Sensitive'
  ) as Promise<{ values: Array<{ title: string; value: string }> }>;
};

describe('getSematicRuleFields', () => {
  beforeEach(() => {
    mockSearchQuery.mockReset();
    mockSearchQuery.mockResolvedValue({
      hits: {
        total: { value: 2 },
        hits: [
          {
            _source: { name: 'Sensitive', fullyQualifiedName: 'PII.Sensitive' },
          },
          {
            _source: {
              name: 'Sensitive',
              fullyQualifiedName: 'Confidential.Sensitive',
            },
          },
        ],
      },
    });
  });

  it('labels same-named tag options by their FQN so they can be told apart', async () => {
    const { values } = await optionsFor(EntityReferenceFields.TAG);

    expect(values).toEqual([
      { value: 'PII.Sensitive', title: 'PII.Sensitive' },
      { value: 'Confidential.Sensitive', title: 'Confidential.Sensitive' },
    ]);
  });

  it('offers "Has parent" and a Source row on contract tags', () => {
    const tags = getSematicRuleFields()[EntityReferenceFields.TAG] as {
      subfields: Record<string, { operators?: string[]; label?: string }>;
    };

    expect(tags.subfields.tagFQN.operators).toContain('hasParent');
    expect(tags.subfields.source.operators).toEqual([
      'select_equals',
      'select_not_equals',
    ]);
  });
});
