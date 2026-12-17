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
  AsyncFetchListValuesResult,
  Config,
  ListItem,
  Utils as QbUtils,
} from '@react-awesome-query-builder/ui';
import { ReactElement } from 'react';
import { SearchOutputType } from '../components/Explore/AdvanceSearchProvider/AdvanceSearchProvider.interface';
import { SearchIndex } from '../enums/search.enum';
import { getGlossariesList } from '../rest/glossaryAPI';
import { getEntityLifecycleStages } from '../rest/metadataTypeAPI';
import { getAllClassifications } from '../rest/tagAPI';
import { JSONLogicSearchClassBase } from './JSONLogicSearchClassBase';
import { formatQuery } from './queryBuilder/formatters';
import { loadQueryBuilderTree } from './queryBuilder/tree';

jest.mock('../rest/metadataTypeAPI', () => ({
  getEntityLifecycleStages: jest.fn(),
}));

jest.mock('../rest/tagAPI', () => ({
  getAllClassifications: jest.fn(),
  getTags: jest.fn(),
}));

jest.mock('../rest/glossaryAPI', () => ({
  getGlossariesList: jest.fn(),
}));

type LoadedRule = {
  type?: string;
  properties: {
    field?: string;
    operator?: string;
    value?: unknown[];
    not?: boolean;
  };
  children1?: LoadedRule[];
};

const hasParent = (parents: string[]) => ({
  hasParent: [{ var: 'tagFQN' }, parents],
});

const anyTag = (condition: unknown) => ({
  and: [{ some: [{ var: 'tags' }, condition] }],
});

const fromSource = (source: string, parents: string[]) =>
  anyTag({
    and: [{ '==': [{ var: 'source' }, source] }, hasParent(parents)],
  });

describe('Tags → Has parent', () => {
  let classBase: JSONLogicSearchClassBase;
  let config: Config;

  beforeEach(() => {
    (getEntityLifecycleStages as jest.Mock).mockResolvedValue({
      stages: [],
      entityTypes: [],
    });
    classBase = new JSONLogicSearchClassBase();
    config = classBase.getQbConfigs([SearchIndex.TABLE]) as Config;
  });

  const load = (rule: unknown, loadConfig = config) =>
    loadQueryBuilderTree({
      config: loadConfig,
      value: JSON.stringify(rule),
      outputType: SearchOutputType.JSONLogic,
    });

  const save = (tree: ReturnType<typeof load>) =>
    JSON.parse(
      formatQuery(tree as never, config, SearchOutputType.JSONLogic)
        .value as string
    );

  const tagsGroupOf = (tree: ReturnType<typeof load>) =>
    (QbUtils.getTree(tree) as { children1?: LoadedRule[] }).children1?.[0];

  it('reloads a saved rule as Tags → Has parent and saves it back unchanged', () => {
    const saved = anyTag(hasParent(['PII', 'Tier']));
    const tree = load(saved);
    const group = tagsGroupOf(tree);

    expect(group?.type).toBe('rule_group');
    expect(group?.children1?.[0].properties).toEqual(
      expect.objectContaining({
        field: 'tags.tagFQN',
        operator: 'hasParent',
        value: [['PII', 'Tier']],
      })
    );
    expect(save(tree)).toEqual(saved);
  });

  it('reloads the Source row, so a glossary rule still reads as a glossary', () => {
    const saved = fromSource('Glossary', ['Business']);
    const tree = load(saved);
    const rules = tagsGroupOf(tree)?.children1?.map(
      ({ properties }) => properties
    );

    expect(rules).toEqual([
      expect.objectContaining({
        field: 'tags.source',
        operator: 'select_equals',
        value: ['Glossary'],
      }),
      expect.objectContaining({
        field: 'tags.tagFQN',
        operator: 'hasParent',
        value: [['Business']],
      }),
    ]);
    expect(save(tree)).toEqual(saved);
  });

  it('keeps a negated rule', () => {
    const saved = { and: [{ '!': anyTag(hasParent(['PII'])).and[0] }] };

    expect(save(load(saved))).toEqual(saved);
  });

  it.each([
    SearchIndex.TABLE,
    SearchIndex.DASHBOARD,
    SearchIndex.GLOSSARY_TERM,
    SearchIndex.TAG,
  ])('offers Has parent and Source on the Tags field of %s', (index) => {
    const tags = classBase.getQbConfigs([index]).fields.tags as {
      subfields: Record<string, { operators?: string[] }>;
    };

    expect(tags.subfields.tagFQN.operators).toContain('hasParent');
    expect(tags.subfields.source.operators).toEqual([
      'select_equals',
      'select_not_equals',
    ]);
  });

  it('picks parents with their own list, not the tag list', () => {
    const widget = config.widgets.tagParent as {
      factory: (props: object, ctx: object) => ReactElement<ListItem>;
    };

    expect(config.types.select.widgets.tagParent.operators).toEqual([
      'hasParent',
    ]);
    expect(config.types.multiselect.widgets.tagParent.operators).toEqual([
      'hasParent',
    ]);
    expect(
      (
        widget.factory({ asyncFetch: jest.fn() }, {}).props as {
          asyncFetch?: unknown;
        }
      ).asyncFetch
    ).toBe(classBase.autoCompleteTagParent);
  });

  describe('autoCompleteTagParent', () => {
    const fetchParents = (search: string) =>
      (
        classBase.autoCompleteTagParent as (
          search: string
        ) => Promise<AsyncFetchListValuesResult>
      )(search);

    const mockClassifications = (names: string[]) =>
      (getAllClassifications as jest.Mock).mockResolvedValue({
        data: names.map((name) => ({ name, fullyQualifiedName: name })),
      });

    const mockGlossaries = (names: string[]) =>
      (getGlossariesList as jest.Mock).mockResolvedValue({
        data: names.map((name) => ({ name, fullyQualifiedName: name })),
      });

    it('lists classifications and glossaries labelled with their type, without Certification', async () => {
      mockClassifications(['PII', 'Certification', '"pii.v2"']);
      mockGlossaries(['Business']);

      const { values } = await fetchParents('');

      expect(values).toEqual([
        { value: 'PII', title: 'PII (label.classification)' },
        { value: '"pii.v2"', title: '"pii.v2" (label.classification)' },
        { value: 'Business', title: 'Business (label.glossary)' },
      ]);
    });

    it('shows a name used by a classification and a glossary once', async () => {
      mockClassifications(['PII']);
      mockGlossaries(['PII']);

      const { values } = await fetchParents('');

      expect(values).toEqual([
        { value: 'PII', title: 'PII (label.classification, label.glossary)' },
      ]);
    });

    it('filters by what the user types', async () => {
      mockClassifications(['PII', 'Tier']);
      mockGlossaries(['Business']);

      const { values } = await fetchParents('busi');

      expect(values).toEqual([
        { value: 'Business', title: 'Business (label.glossary)' },
      ]);
    });

    it('still lists glossaries when classifications fail to load', async () => {
      (getAllClassifications as jest.Mock).mockRejectedValue(new Error('500'));
      mockGlossaries(['Business']);

      const { values } = await fetchParents('');

      expect(values).toEqual([
        { value: 'Business', title: 'Business (label.glossary)' },
      ]);
    });
  });
});
