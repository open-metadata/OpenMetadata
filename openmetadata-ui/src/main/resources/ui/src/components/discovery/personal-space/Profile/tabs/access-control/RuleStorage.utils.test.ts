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

import { readdirSync, readFileSync } from 'fs';
import { resolve } from 'path';
import {
  Effect,
  Operation,
  Rule,
} from '../../../../../../generated/entity/policies/policy';
import {
  agentOperations,
  changeOperation,
  groupRules,
  storeRules,
  updateSet,
} from './RuleStorage.utils';

const seeds = resolve(
  process.cwd(),
  '../../../../../openmetadata-service/src/main/resources/json/data/policy'
);
const service: Rule = {
  name: 'service',
  resources: ['databaseService'],
  operations: [Operation.EditAll],
  effect: Effect.Allow,
  condition: 'isOwner()',
};

describe('policy storage', () => {
  it.each(readdirSync(seeds).filter((file) => file.endsWith('.json')))(
    'round trips %s without changing order or missing fields',
    (file) => {
      const { rules } = JSON.parse(readFileSync(resolve(seeds, file), 'utf8'));

      expect(JSON.stringify(storeRules(groupRules(rules)))).toEqual(
        JSON.stringify(rules)
      );
    }
  );

  it('groups only disjoint sets and preserves non-contiguous rule order', () => {
    const rules = [
      service,
      {
        ...service,
        name: 'both',
        resources: ['databaseService', 'table'],
        condition: 'a()',
      },
      { ...service, name: 'table', resources: ['table'], condition: 'b()' },
    ];
    const groups = groupRules(rules);

    expect(groups.map((group) => group.map((set) => set.rule.name))).toEqual([
      ['service', 'table'],
      ['both'],
    ]);
    expect(storeRules(groups)).toStrictEqual(rules);
  });

  it.each([Effect.Allow, Effect.Deny])(
    'only folds exact %s agent companions',
    (effect) => {
      const parent = { ...service, effect };
      const companion = {
        ...parent,
        name: 'agents',
        condition:
          "matchAnyServiceEntityType('databaseService') && (isServiceOwner())",
        operations: agentOperations(parent).reverse(),
        resources: ['ingestionPipeline'],
      };
      const groups = groupRules([parent, companion]);

      expect(groups).toHaveLength(1);
      expect(storeRules(groups)).toStrictEqual([parent, companion]);
      expect(companion.operations.includes(Operation.Create)).toBe(
        effect === Effect.Allow
      );

      for (const change of [
        { condition: '' },
        { condition: service.condition },
        { resources: ['ingestionPipeline', 'table'] },
        { operations: companion.operations.slice(1) },
      ]) {
        expect(groupRules([parent, { ...companion, ...change }])).toHaveLength(
          2
        );
      }
    }
  );

  it('does not extend a saved service grant or an explicit list on reload', () => {
    const [saved] = groupRules([service])[0];

    expect(
      storeRules([[updateSet(saved, { description: 'edited' })]])
    ).toStrictEqual([{ ...service, description: 'edited' }]);

    const added = updateSet(
      { rule: { ...service, resources: [] } },
      { resources: ['databaseService'] }
    );

    expect(storeRules([[added]])[1]).toMatchObject({
      resources: ['ingestionPipeline'],
      condition:
        "matchAnyServiceEntityType('databaseService') && (isServiceOwner())",
      operations: expect.arrayContaining([
        'Create',
        'EditAll',
        'Delete',
        'Deploy',
        'Trigger',
      ]),
    });
  });

  it('restricts companions to the selected service types and preserves quoted names', () => {
    const updated = updateSet(
      { rule: service },
      {
        resources: ['table', 'databaseService', 'dashboardService'],
        condition: "isOwner() || matchAnyDomain('isOwner()')",
      },
      true
    );

    expect(updated.agent?.condition).toEqual(
      "matchAnyServiceEntityType('databaseService', 'dashboardService') && (isServiceOwner() || matchAnyDomain('isOwner()'))"
    );
  });

  it('never adds a newly registered agent type to an existing companion without an explicit selection', () => {
    const pair = updateSet({ rule: service }, {}, true);
    const original = storeRules([[pair]]);
    const [group] = groupRules(original, ['aiAutomation']);

    expect(storeRules([group])).toEqual(original);
    expect(
      updateSet(group[0], { condition: 'hasOwner()' }).agent?.resources
    ).toEqual(['ingestionPipeline']);

    const selected = updateSet(group[0], {}, true, ['aiAutomation']);
    const extended = storeRules([[selected]]);

    expect(groupRules(extended)).toHaveLength(2);
    expect(groupRules(extended, ['aiAutomation'])).toHaveLength(1);
    expect(extended[1].resources).toEqual([
      'ingestionPipeline',
      'aiAutomation',
    ]);
  });

  it('replaces broad operations when limiting fields and vice versa', () => {
    expect(
      changeOperation([Operation.EditAll], Operation.EditTags, true)
    ).toEqual([Operation.EditTags]);
    expect(
      changeOperation(
        [Operation.EditTags, Operation.ViewAll],
        Operation.EditAll,
        true
      )
    ).toEqual([Operation.ViewAll, Operation.EditAll]);
  });
});
