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
import { SearchOutputType } from '../../components/Explore/AdvanceSearchProvider/AdvanceSearchProvider.interface';
import { EntityReferenceFields } from '../../enums/AdvancedSearch.enum';
import { EntityType } from '../../enums/entity.enum';
import { SearchIndex } from '../../enums/search.enum';
import { searchQuery } from '../../rest/searchAPI';
import { buildQueryBuilderConfig } from '../queryBuilder/config';
import { formatQuery } from '../queryBuilder/formatters';
import { loadQueryBuilderTree } from '../queryBuilder/tree';
import { QUERY_BUILDER_GROUP_MODE } from '../queryBuilder/types';
import { getSematicRuleFields } from './DataContractSemanticRuleUtils';

jest.mock('../../rest/searchAPI', () => ({
  searchQuery: jest.fn(),
}));

jest.mock('../../rest/metadataTypeAPI', () => ({
  getEntityLifecycleStages: jest
    .fn()
    .mockResolvedValue({ stages: [], entityTypes: [] }),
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

  it('offers "Has parent" on contract tags, in one row', () => {
    const tags = getSematicRuleFields()[EntityReferenceFields.TAG] as {
      subfields: Record<string, { operators?: string[]; label?: string }>;
    };

    expect(tags.subfields.tagFQN.operators).toContain('hasParent');
    expect(tags.subfields.source).toBeUndefined();
  });

  // A rule written through the API has no stored tree, so the editor parses its JSON Logic, where
  // Tags, Glossary Term and Tier all read `{"var":"tags"}`.
  it.each([
    [
      'a classification parent',
      { hasParent: [{ var: 'tagFQN' }, ['<#E::classification::PII>']] },
    ],
    [
      'a classification and a glossary parent',
      {
        hasParent: [
          { var: 'tagFQN' },
          ['<#E::classification::PII>', '<#E::glossary::Business>'],
        ],
      },
    ],
  ])(
    'reopens a contract rule with %s from its JSON Logic alone',
    (_, condition) => {
      const rule = { and: [{ some: [{ var: 'tags' }, condition] }] };
      const config = buildQueryBuilderConfig({
        outputType: SearchOutputType.JSONLogic,
        entityType: EntityType.TABLE,
        searchIndex: SearchIndex.TABLE,
        groupMode: QUERY_BUILDER_GROUP_MODE.FLAT,
        fields: getSematicRuleFields(),
        showLabels: false,
        useFriendlyOperatorLabels: true,
      });
      const tree = loadQueryBuilderTree({
        config,
        value: JSON.stringify(rule),
        outputType: SearchOutputType.JSONLogic,
      });

      expect(
        JSON.parse(
          formatQuery(tree, config, SearchOutputType.JSONLogic).value as string
        )
      ).toEqual(rule);
    }
  );
});
