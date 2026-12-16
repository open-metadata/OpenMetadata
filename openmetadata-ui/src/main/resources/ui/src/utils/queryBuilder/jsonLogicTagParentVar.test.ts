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
import { OldJsonTree, Utils as QbUtils } from '@react-awesome-query-builder/ui';
import { SearchOutputType } from '../../components/Explore/AdvanceSearchProvider/AdvanceSearchProvider.interface';
import { EntityReferenceFields } from '../../enums/AdvancedSearch.enum';
import { SearchIndex } from '../../enums/search.enum';
import { getGlossariesList } from '../../rest/glossaryAPI';
import { getEntityLifecycleStages } from '../../rest/metadataTypeAPI';
import { getAllClassifications } from '../../rest/tagAPI';
import { JSONLogicSearchClassBase } from '../JSONLogicSearchClassBase';
import { generateUUID } from '../StringUtils';
import { formatQuery } from './formatters';
import {
  rewriteTagParentVarsToTags,
  routeTagsToTagParents,
} from './jsonLogicTagParentVar';
import { loadQueryBuilderTree } from './tree';

jest.mock('../../rest/metadataTypeAPI', () => ({
  getEntityLifecycleStages: jest.fn(),
}));

jest.mock('../../rest/tagAPI', () => ({
  getAllClassifications: jest.fn(),
  getTags: jest.fn(),
}));

jest.mock('../../rest/glossaryAPI', () => ({
  getGlossariesList: jest.fn(),
}));

const tags = { var: 'tags' };
const tagFqn = { var: 'tagFQN' };
const tagClassification = { var: EntityReferenceFields.TAG_CLASSIFICATION };
const termGlossary = { var: EntityReferenceFields.TERM_GLOSSARY };

const prefix = (parent: string) => ({
  '==': [{ substr: [tagFqn, 0, parent.length + 1] }, `${parent}.`],
});

const fromParents = (source: string, parents: string[]) => ({
  some: [
    tags,
    {
      and: [{ '==': [{ var: 'source' }, source] }, { or: parents.map(prefix) }],
    },
  ],
});

describe('rewriteTagParentVarsToTags', () => {
  it('saves Classification as a prefix match on classification tags', () => {
    expect(
      rewriteTagParentVarsToTags({
        and: [{ in: [tagClassification, ['PII', '"pii.v2"']] }],
      })
    ).toEqual({
      and: [fromParents('Classification', ['PII', '"pii.v2"'])],
    });
  });

  it('saves Glossary as a prefix match on glossary terms', () => {
    expect(
      rewriteTagParentVarsToTags({ in: [termGlossary, ['Business']] })
    ).toEqual(fromParents('Glossary', ['Business']));
  });

  it('keeps a "Not in" negation around the whole tags condition', () => {
    expect(
      rewriteTagParentVarsToTags({
        '!': { in: [tagClassification, ['PII']] },
      })
    ).toEqual({ '!': fromParents('Classification', ['PII']) });
  });

  it('leaves Tags, Tier and other `in` rules untouched', () => {
    const logic = {
      or: [
        { some: [tags, { '==': [tagFqn, 'PII.Sensitive'] }] },
        { some: [tags, { contains: [tagFqn, ['Tier.Tier1']] }] },
        { in: [{ var: 'service.name' }, ['mysql']] },
      ],
    };

    expect(rewriteTagParentVarsToTags(logic)).toEqual(logic);
  });
});

describe('routeTagsToTagParents', () => {
  it.each([
    ['Classification', tagClassification],
    ['Glossary', termGlossary],
  ])('routes a saved %s prefix match back to its field', (source, field) => {
    expect(
      routeTagsToTagParents({
        and: [{ '!': fromParents(source, ['PII', 'Biz']) }],
      })
    ).toEqual({ and: [{ '!': { in: [field, ['PII', 'Biz']] } }] });
  });

  it.each([
    ['a Tags group', { some: [tags, { '==': [tagFqn, 'PII.Sensitive'] }] }],
    [
      'an unknown source',
      {
        some: [
          tags,
          {
            and: [
              { '==': [{ var: 'source' }, 'Other'] },
              { or: [prefix('PII')] },
            ],
          },
        ],
      },
    ],
    [
      'a prefix whose length does not match',
      {
        some: [
          tags,
          {
            and: [
              { '==': [{ var: 'source' }, 'Classification'] },
              { or: [{ '==': [{ substr: [tagFqn, 0, 2] }, 'PII.'] }] },
            ],
          },
        ],
      },
    ],
    [
      'a prefix without the separator',
      {
        some: [
          tags,
          {
            and: [
              { '==': [{ var: 'source' }, 'Classification'] },
              { or: [{ '==': [{ substr: [tagFqn, 0, 3] }, 'PII'] }] },
            ],
          },
        ],
      },
    ],
  ])('leaves %s alone', (_, logic) => {
    expect(routeTagsToTagParents(logic)).toEqual(logic);
  });
});

const buildRuleTree = (
  field: EntityReferenceFields,
  operator: string,
  parents: string[]
): OldJsonTree => {
  const rule = generateUUID();

  return {
    id: generateUUID(),
    type: 'group',
    properties: { conjunction: 'AND', not: false },
    children1: {
      [rule]: {
        type: 'rule',
        id: rule,
        properties: {
          field,
          operator,
          value: [parents],
          valueSrc: ['value'],
          valueType: ['multiselect'],
          fieldSrc: 'field',
        },
      },
    },
  };
};

const firstRuleOf = (loaded: Parameters<typeof QbUtils.getTree>[0]) => {
  const tree = QbUtils.getTree(loaded) as {
    children1?: Array<{
      type?: string;
      properties: {
        field?: string;
        operator?: string;
        value?: unknown[];
        not?: boolean;
      };
    }>;
  };

  return tree.children1?.[0];
};

describe('Classification and Glossary through the workflow builder pipeline', () => {
  let config: ReturnType<JSONLogicSearchClassBase['getQbConfigs']>;

  beforeEach(() => {
    (getEntityLifecycleStages as jest.Mock).mockResolvedValue({
      stages: [],
      entityTypes: [],
    });
    config = new JSONLogicSearchClassBase().getQbConfigs([SearchIndex.TABLE]);
  });

  const save = (
    field: EntityReferenceFields,
    operator: string,
    parents = ['PII']
  ) => {
    const tree = QbUtils.checkTree(
      QbUtils.loadTree(buildRuleTree(field, operator, parents)),
      config
    );

    return formatQuery(tree as never, config, SearchOutputType.JSONLogic).value;
  };

  const load = (saved: string) =>
    loadQueryBuilderTree({
      config,
      value: saved,
      outputType: SearchOutputType.JSONLogic,
    });

  it.each([
    EntityReferenceFields.TAG_CLASSIFICATION,
    EntityReferenceFields.TERM_GLOSSARY,
  ])('offers %s with the stock "Any in" / "Not in" operators', (key) => {
    const field = config.fields[key] as { operators?: string[] };

    expect(field.operators).toEqual(['select_any_in', 'select_not_any_in']);
  });

  it.each([
    [EntityReferenceFields.TAG_CLASSIFICATION, 'Classification'],
    [EntityReferenceFields.TERM_GLOSSARY, 'Glossary'],
  ])('saves %s "Any in" as plain JSON Logic over tags', (field, source) => {
    expect(save(field, 'select_any_in', ['PII', 'Tier'])).toBe(
      JSON.stringify({ and: [fromParents(source, ['PII', 'Tier'])] })
    );
  });

  it.each([
    [EntityReferenceFields.TAG_CLASSIFICATION, 'Classification'],
    [EntityReferenceFields.TERM_GLOSSARY, 'Glossary'],
  ])('saves %s "Not in" as a negated tags condition', (field, source) => {
    expect(save(field, 'select_not_any_in')).toBe(
      JSON.stringify({ and: [{ '!': fromParents(source, ['PII']) }] })
    );
  });

  it.each([
    [EntityReferenceFields.TAG_CLASSIFICATION, 'select_any_in'],
    [EntityReferenceFields.TAG_CLASSIFICATION, 'select_not_any_in'],
    [EntityReferenceFields.TERM_GLOSSARY, 'select_any_in'],
    [EntityReferenceFields.TERM_GLOSSARY, 'select_not_any_in'],
  ])(
    'reloads a saved %s %s rule as the same row and re-saves it unchanged',
    (field, operator) => {
      const saved = save(field, operator, ['PII', '"pii.v2"']);
      const loaded = load(saved);
      const rule = firstRuleOf(loaded);

      // The row itself carries the operator: no hidden NOT-flagged group around it.
      expect(rule?.type).toBe('rule');
      expect(rule?.properties).toMatchObject({
        field,
        operator,
        value: [['PII', '"pii.v2"']],
      });
      expect(rule?.properties.not).toBeFalsy();
      expect(
        formatQuery(loaded as never, config, SearchOutputType.JSONLogic).value
      ).toBe(saved);
    }
  );

  it('still loads a saved Tags rule into the Tags field', () => {
    const saved = JSON.stringify({
      and: [{ some: [tags, { '==': [tagFqn, 'PII.Sensitive'] }] }],
    });

    expect(firstRuleOf(load(saved))?.properties.field).toBe(
      EntityReferenceFields.TAG
    );
  });

  // The workflow builder derives its fields from the first selected entity type, so a rule saved while that was a
  // table must still load once a glossary term or tag comes first; a field missing there is dropped on load.
  it.each([
    [EntityReferenceFields.TERM_GLOSSARY, SearchIndex.GLOSSARY_TERM],
    [EntityReferenceFields.TERM_GLOSSARY, SearchIndex.GLOSSARY],
    [EntityReferenceFields.TAG_CLASSIFICATION, SearchIndex.TAG],
  ])(
    'keeps a %s rule saved on a table rule when it reloads on %s',
    (field, index) => {
      const saved = save(field, 'select_any_in');
      const otherConfig = new JSONLogicSearchClassBase().getQbConfigs([index]);
      const loaded = loadQueryBuilderTree({
        config: otherConfig,
        value: saved,
        outputType: SearchOutputType.JSONLogic,
      });

      expect(
        formatQuery(loaded as never, otherConfig, SearchOutputType.JSONLogic)
          .value
      ).toBe(saved);
    }
  );
});

// RAQB types `asyncFetch` with its config as `this`; these fetchers never read it.
type Fetch = (
  search: string | null
) => Promise<{ values: Array<{ title: string; value: string }> }>;

describe('autoCompleteClassification', () => {
  const fetch = new JSONLogicSearchClassBase()
    .autoCompleteClassification as unknown as Fetch;

  beforeEach(() => {
    (getAllClassifications as jest.Mock).mockResolvedValue({
      data: [
        { name: 'PII', fullyQualifiedName: 'PII', displayName: 'PII' },
        {
          name: 'PersonalData',
          fullyQualifiedName: 'PersonalData',
          displayName: 'Personal Data',
        },
        { name: 'pii.v2', fullyQualifiedName: '"pii.v2"' },
        { name: 'Certification', fullyQualifiedName: 'Certification' },
      ],
    });
  });

  it('lists every classification but Certification by its FQN', async () => {
    const { values } = await fetch(null);

    expect(values.map((option) => option.value)).toEqual([
      'PII',
      'PersonalData',
      '"pii.v2"',
    ]);
  });

  it('matches the display name as well as the FQN', async () => {
    expect((await fetch('personal d')).values).toEqual([
      { title: 'Personal Data', value: 'PersonalData' },
    ]);
    expect((await fetch('"pii.v2"')).values).toEqual([
      { title: 'pii.v2', value: '"pii.v2"' },
    ]);
  });

  it('returns no options when classifications cannot be fetched', async () => {
    (getAllClassifications as jest.Mock).mockRejectedValue(new Error('boom'));

    expect((await fetch(null)).values).toEqual([]);
  });
});

describe('autoCompleteGlossary', () => {
  const fetch = new JSONLogicSearchClassBase()
    .autoCompleteGlossary as unknown as Fetch;

  it('lists glossaries by FQN and matches their display name', async () => {
    (getGlossariesList as jest.Mock).mockResolvedValue({
      data: [
        {
          name: 'Business',
          fullyQualifiedName: 'Business',
          displayName: 'Business Glossary',
        },
        { name: 'Finance', fullyQualifiedName: 'Finance' },
      ],
    });

    expect((await fetch(null)).values.map((option) => option.value)).toEqual([
      'Business',
      'Finance',
    ]);
    expect((await fetch('business g')).values).toEqual([
      { title: 'Business Glossary', value: 'Business' },
    ]);
  });

  it('returns no options when glossaries cannot be fetched', async () => {
    (getGlossariesList as jest.Mock).mockRejectedValue(new Error('boom'));

    expect((await fetch(null)).values).toEqual([]);
  });
});
