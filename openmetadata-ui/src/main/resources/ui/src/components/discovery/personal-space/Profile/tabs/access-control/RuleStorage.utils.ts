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
  Effect,
  Operation,
  Rule,
} from '../../../../../../generated/entity/policies/policy';

export interface RuleSet {
  key?: string;
  rule: Rule;
  position?: number;
  agent?: Rule;
  agentPosition?: number;
}

export const anyAsset = (rule: Rule) =>
  rule.resources.some((name) => name.toLowerCase() === 'all');

export const isSpecial = (op: Operation) =>
  [Operation.Impersonate, Operation.ExecuteSparqlQuery].includes(op);

export const supportsAgents = ({ operations, resources }: Rule) =>
  resources.some((type) => type.endsWith('Service')) &&
  !resources.includes('ingestionPipeline') &&
  operations.some((op) => op === Operation.EditAll || op === Operation.All);

export function agentOperations({ effect, operations }: Rule) {
  const all = operations.includes(Operation.All);
  const allow = effect === Effect.Allow;
  if (all && allow) {
    return [Operation.All];
  }

  return [
    ...(allow || all ? [Operation.ViewAll] : []),
    ...(allow ? [Operation.Create] : []),
    Operation.EditAll,
    Operation.Delete,
    Operation.Deploy,
    Operation.Trigger,
  ];
}

const sameActions = (a: Operation[], b: Operation[]) =>
  [...a].sort().join() === [...b].sort().join();

function agentCondition(rule: Rule) {
  const services = rule.resources
    .filter((name) => name.endsWith('Service'))
    .map((name) => "'" + name.replaceAll("'", "''") + "'");
  const scope = 'matchAnyServiceEntityType(' + services.join(', ') + ')';
  // A pipeline may have its own owner. Preserve quoted arguments verbatim.
  const condition = rule.condition
    ?.trim()
    .replace(/'(?:''|[^'])*'|"(?:""|[^"])*"|\bisOwner\b/g, (token) =>
      token === 'isOwner' ? 'isServiceOwner' : token
    );

  return condition ? scope + ' && (' + condition + ')' : scope;
}

function matchesAgent(
  { rule, agent }: RuleSet,
  candidate: Rule,
  agentTypes: string[]
) {
  if (agent || !supportsAgents(rule)) {
    return false;
  }
  const agentResources =
    candidate.resources.includes('ingestionPipeline') &&
    candidate.resources.every(
      (resource) =>
        resource === 'ingestionPipeline' || agentTypes.includes(resource)
    );

  return (
    agentResources &&
    rule.effect === candidate.effect &&
    agentCondition(rule) === candidate.condition &&
    sameActions(agentOperations(rule), candidate.operations)
  );
}

function compatibleRules(other: Rule, rule: Rule) {
  return (
    !anyAsset(other) &&
    other.effect === rule.effect &&
    sameActions(other.operations, rule.operations)
  );
}

export function groupRules(
  rules: Rule[],
  agentTypes: string[] = []
): RuleSet[][] {
  const groups: RuleSet[][] = [];
  rules.forEach((rule, position) => {
    if (rule.resources.includes('ingestionPipeline')) {
      const parent = groups
        .flat()
        .find((set) => matchesAgent(set, rule, agentTypes));
      if (parent) {
        parent.agent = rule;
        parent.agentPosition = position;

        return;
      }
    }
    const group =
      !anyAsset(rule) &&
      !rule.operations.some(isSpecial) &&
      groups.find((sets) =>
        sets.every(
          ({ rule: other }) =>
            compatibleRules(other, rule) &&
            other.condition !== rule.condition &&
            !other.resources.some((resource) =>
              rule.resources.includes(resource)
            )
        )
      );
    const set = { rule, position };
    if (group) {
      group.push(set);
    } else {
      groups.push([set]);
    }
  });

  return groups;
}

// Original positions survive interleaved groups. New rules append in editor order.
export function storeRules(groups: RuleSet[][]): Rule[] {
  return groups
    .flat()
    .flatMap(({ rule, position, agent, agentPosition }) => [
      { rule, position },
      ...(agent ? [{ rule: agent, position: agentPosition }] : []),
    ])
    .sort((a, b) => (a.position ?? Infinity) - (b.position ?? Infinity))
    .map(({ rule }) => rule);
}

function makeAgent(updated: RuleSet, agentTypes?: string[]) {
  const { rule } = updated;
  const agent: Rule = {
    ...updated.agent,
    name: updated.agent?.name ?? rule.name + '-Agents',
    effect: rule.effect,
    operations: agentOperations(rule),
    resources: agentTypes
      ? [...new Set(['ingestionPipeline', ...agentTypes])]
      : updated.agent?.resources ?? ['ingestionPipeline'],
    condition: agentCondition(rule),
  };

  return agent;
}

function shouldInclude(set: RuleSet, rule: Rule, include?: boolean) {
  return (
    include ??
    (Boolean(set.agent) ||
      (!supportsAgents(set.rule) && rule.effect === Effect.Allow))
  );
}

export function updateSet(
  set: RuleSet,
  patch: Partial<Rule>,
  include?: boolean,
  agentTypes?: string[]
): RuleSet {
  const rule = { ...set.rule, ...patch };
  const enabled = shouldInclude(set, rule, include);
  const updated = { ...set, rule };
  if (
    set.agent &&
    set.agentPosition === undefined &&
    patch.name !== undefined
  ) {
    updated.agent = { ...set.agent, name: rule.name + '-Agents' };
  }
  if (!supportsAgents(rule) || !enabled) {
    return { ...updated, agent: undefined };
  }
  if (
    set.agent &&
    !agentTypes &&
    matchesAgent({ rule }, set.agent, set.agent.resources)
  ) {
    return updated;
  }
  const agent = makeAgent(updated, agentTypes);

  return { ...updated, agent };
}

export function changeOperation(
  operations: Operation[],
  op: Operation,
  checked: boolean
) {
  if (!checked) {
    return operations.filter((item) => item !== op);
  }
  if (op === Operation.All) {
    return [op];
  }
  const filtered = operations.filter(
    (item) =>
      item !== Operation.All &&
      item !== op &&
      !['Edit', 'View'].some(
        (prefix) =>
          item.startsWith(prefix) &&
          op.startsWith(prefix) &&
          (item === prefix + 'All' || op === prefix + 'All')
      )
  );

  return [...filtered, op];
}

export function validRules(rules: Rule[]) {
  return (
    Boolean(rules.length) &&
    new Set(rules.map((rule) => rule.name.trim())).size === rules.length &&
    rules.every(
      (rule) =>
        rule.name.trim() &&
        rule.resources.length &&
        rule.operations.length &&
        !rule.condition?.includes("matchAnyTag('')")
    )
  );
}
