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
import { EntityFields } from '../../enums/AdvancedSearch.enum';
import { EntityType } from '../../enums/entity.enum';
import { SearchIndex } from '../../enums/search.enum';
import type { QueryFilterInterface } from '../../interface/queryFilter.interface';
import {
  buildTree,
  childrenOf,
  Conjunction,
  getExploreConfigs,
  getFlatBuilderConfig,
  RuleSpec,
  toJs,
  TreeNode,
} from '../../test/unit/queryBuilderHarness';
import { QUERY_BUILDER_GROUP_MODE } from './types';
import {
  getRuleConstraints,
  getRuleValueScopeFilter,
  isRuleScopedToDeleted,
  QueryBuilderScopeNode,
} from './valueScope';

jest.mock('../AdvancedSearchClassBase', () =>
  jest.requireActual('../AdvancedSearchClassBase')
);

const SERVICE_A: RuleSpec = {
  field: EntityFields.SERVICE,
  operator: 'select_equals',
  value: ['service_a'],
};
const DATABASE: RuleSpec = {
  field: EntityFields.DATABASE,
  operator: 'select_equals',
  value: ['sales'],
};
const SCHEMA: RuleSpec = {
  field: EntityFields.DATABASE_SCHEMA,
  operator: 'select_equals',
  value: ['public'],
};

const flatConfig = getFlatBuilderConfig(EntityType.TABLE);

const buildFlat = (conjunction: Conjunction, rules: RuleSpec[]) =>
  toJs(
    buildTree(
      flatConfig,
      conjunction,
      [{ conjunction, rules }],
      QUERY_BUILDER_GROUP_MODE.FLAT
    )
  );

const rulesOf = (node: TreeNode): TreeNode[] =>
  childrenOf(node).flatMap((child) =>
    child.type === 'rule' ? [child] : rulesOf(child)
  );

const asScopeNode = (node: TreeNode) =>
  node as unknown as QueryBuilderScopeNode;

const parse = (filter?: string) =>
  filter ? (JSON.parse(filter) as QueryFilterInterface) : undefined;

describe('getRuleConstraints', () => {
  it('returns the AND-ed siblings of a rule, not the rule itself', () => {
    const root = buildFlat('AND', [SERVICE_A, DATABASE, SCHEMA]);
    const [service, database, schema] = rulesOf(root);

    expect(
      getRuleConstraints(asScopeNode(root), database.id as string).map(
        (node) => node.id
      )
    ).toEqual([service.id, schema.id]);
  });

  it('returns nothing for a rule whose siblings are OR-ed alternatives', () => {
    const root = buildFlat('OR', [SERVICE_A, DATABASE]);
    const [, database] = rulesOf(root);

    expect(
      getRuleConstraints(asScopeNode(root), database.id as string)
    ).toEqual([]);
  });

  it('returns nothing for a rule the tree does not hold', () => {
    const root = buildFlat('AND', [SERVICE_A, DATABASE]);

    expect(getRuleConstraints(asScopeNode(root), 'missing')).toEqual([]);
    expect(getRuleConstraints(undefined, 'missing')).toEqual([]);
  });

  it('skips a negated group but keeps the AND levels around it', () => {
    const { modal } = getExploreConfigs(SearchIndex.TABLE);
    const root = toJs(
      buildTree(modal, 'AND', [
        { conjunction: 'AND', rules: [SERVICE_A] },
        { conjunction: 'AND', rules: [DATABASE, SCHEMA] },
      ])
    );
    const [serviceGroup, databaseGroup] = childrenOf(root);
    const [database] = rulesOf(databaseGroup);
    const negated = {
      ...root,
      children1: [
        serviceGroup,
        {
          ...databaseGroup,
          properties: { ...databaseGroup.properties, not: true },
        },
      ],
    };

    expect(
      getRuleConstraints(asScopeNode(negated), database.id as string).map(
        (node) => node.id
      )
    ).toEqual([serviceGroup.id]);
  });
});

const rule = (
  id: string,
  field: string,
  operator = 'select_equals',
  value: unknown[] = ['x']
): QueryBuilderScopeNode => ({
  id,
  type: 'rule',
  properties: { field, operator, value },
});

describe('getRuleConstraints – nested queries', () => {
  it('stops at a rule_group, whose children only mean something inside it', () => {
    const root: QueryBuilderScopeNode = {
      id: 'root',
      type: 'group',
      properties: { conjunction: 'AND' },
      children1: [
        rule('service', EntityFields.SERVICE),
        {
          id: 'columns',
          type: 'rule_group',
          properties: { conjunction: 'AND' },
          children1: [
            rule('name', 'columns.name'),
            rule('tag', 'columns.tags'),
          ],
        },
      ],
    };

    expect(getRuleConstraints(root, 'name').map((node) => node.id)).toEqual([
      'service',
    ]);
  });
});

describe('isRuleScopedToDeleted', () => {
  const treeWith = (
    conjunction: string,
    ...siblings: QueryBuilderScopeNode[]
  ): QueryBuilderScopeNode => ({
    id: 'root',
    type: 'group',
    properties: { conjunction },
    children1: [rule('database', EntityFields.DATABASE), ...siblings],
  });

  it.each([
    [
      '"Deleted is true"',
      treeWith('AND', rule('d', 'deleted', 'equal', [true])),
      true,
    ],
    [
      '"Deleted is not false"',
      treeWith('AND', rule('d', 'deleted', 'not_equal', [false])),
      true,
    ],
    [
      '"Deleted is not true"',
      treeWith('AND', rule('d', 'deleted', 'not_equal', [true])),
      false,
    ],
    [
      'no Deleted rule',
      treeWith('AND', rule('s', EntityFields.SERVICE)),
      false,
    ],
    [
      'an OR-ed "Deleted is true"',
      treeWith('OR', rule('d', 'deleted', 'equal', [true])),
      false,
    ],
    [
      '"Deleted is true" inside an AND-ed peer group',
      treeWith('AND', {
        id: 'peer',
        type: 'group',
        properties: { conjunction: 'AND' },
        children1: [
          rule('d', 'deleted', 'equal', [true]),
          rule('s', EntityFields.SERVICE),
        ],
      }),
      true,
    ],
    [
      '"Deleted is true" inside an OR-ed peer group',
      treeWith('AND', {
        id: 'peer',
        type: 'group',
        properties: { conjunction: 'OR' },
        children1: [
          rule('d', 'deleted', 'equal', [true]),
          rule('s', EntityFields.SERVICE),
        ],
      }),
      false,
    ],
    [
      '"Deleted is true" inside a negated peer group',
      treeWith('AND', {
        id: 'peer',
        type: 'group',
        properties: { conjunction: 'AND', not: true },
        children1: [rule('d', 'deleted', 'equal', [true])],
      }),
      false,
    ],
  ])('is %s → %s', (_, root, expected) => {
    expect(isRuleScopedToDeleted(root, 'database')).toBe(expected);
  });
});

describe('getRuleValueScopeFilter', () => {
  it('narrows a rule to the filter its AND-ed siblings build', () => {
    const root = buildFlat('AND', [SERVICE_A, DATABASE]);
    const [, database] = rulesOf(root);

    expect(
      parse(
        getRuleValueScopeFilter({
          root: asScopeNode(root),
          ruleId: database.id as string,
          config: flatConfig,
        })
      )
    ).toEqual({
      query: {
        bool: {
          must: [{ term: { [EntityFields.SERVICE]: 'service_a' } }],
        },
      },
    });
  });

  it('ANDs the caller base filter with the sibling constraints', () => {
    const root = buildFlat('AND', [SERVICE_A, DATABASE]);
    const [, database] = rulesOf(root);
    const baseQueryFilter: QueryFilterInterface = {
      query: { bool: { should: [{ term: { entityType: 'table' } }] } },
    };

    const filter = parse(
      getRuleValueScopeFilter({
        root: asScopeNode(root),
        ruleId: database.id as string,
        config: flatConfig,
        baseQueryFilter,
      })
    );

    expect(filter?.query.bool?.must).toEqual([
      baseQueryFilter.query,
      expect.objectContaining({ bool: expect.any(Object) }),
    ]);
  });

  it('returns the base filter alone when no sibling constrains the rule', () => {
    const root = buildFlat('AND', [DATABASE]);
    const [database] = rulesOf(root);
    const baseQueryFilter: QueryFilterInterface = {
      query: { term: { entityType: 'table' } },
    };

    expect(
      parse(
        getRuleValueScopeFilter({
          root: asScopeNode(root),
          ruleId: database.id as string,
          config: flatConfig,
          baseQueryFilter,
        })
      )
    ).toEqual(baseQueryFilter);
  });

  it('returns undefined when nothing constrains the rule', () => {
    const root = buildFlat('OR', [SERVICE_A, DATABASE]);
    const [, database] = rulesOf(root);

    expect(
      getRuleValueScopeFilter({
        root: asScopeNode(root),
        ruleId: database.id as string,
        config: flatConfig,
      })
    ).toBeUndefined();
  });

  it('ignores a sibling that has no value yet', () => {
    const root = buildFlat('AND', [{ ...SERVICE_A, value: [] }, DATABASE]);
    const [, database] = rulesOf(root);

    expect(
      getRuleValueScopeFilter({
        root: asScopeNode(root),
        ruleId: database.id as string,
        config: flatConfig,
      })
    ).toBeUndefined();
  });
});
