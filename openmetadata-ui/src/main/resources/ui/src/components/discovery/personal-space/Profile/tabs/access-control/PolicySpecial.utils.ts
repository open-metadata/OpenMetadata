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
import { anyAsset } from './RuleStorage.utils';

export type SpecialMode = 'none' | 'allow' | 'safe' | 'block' | 'custom';

export function specialMode(rules: Rule[], operation: Operation): SpecialMode {
  const selected = rules.filter((rule) => rule.operations.includes(operation));
  if (!selected.length) {
    return 'none';
  }
  if (
    selected.some(
      (rule) =>
        rule.operations.length !== 1 ||
        rule.resources.length !== 1 ||
        !(operation === Operation.Impersonate
          ? rule.resources.includes('user')
          : anyAsset(rule))
    )
  ) {
    return 'custom';
  }
  if (selected.length === 1 && !selected[0].condition) {
    return selected[0].effect === Effect.Deny ? 'block' : 'allow';
  }
  if (
    operation === Operation.Impersonate &&
    selected.length === 3 &&
    selected.some((rule) => rule.effect === Effect.Allow && !rule.condition) &&
    ['isAdminUser()', 'isBotUser()'].every((condition) =>
      selected.some(
        (rule) => rule.effect === Effect.Deny && rule.condition === condition
      )
    )
  ) {
    return 'safe';
  }

  return 'custom';
}

export function setSpecial(
  rules: Rule[],
  operation: Operation,
  mode: SpecialMode
) {
  if (
    mode === 'custom' ||
    mode === specialMode(rules, operation) ||
    specialMode(rules, operation) === 'custom'
  ) {
    return rules;
  }
  const rest = rules.filter((rule) => !rule.operations.includes(operation));
  const create = (effect: Effect, condition?: string): Rule => ({
    name: [operation, effect, condition?.split('(')[0]]
      .filter(Boolean)
      .join('-'),
    effect,
    resources: [operation === Operation.Impersonate ? 'user' : 'all'],
    operations: [operation],
    ...(condition ? { condition } : {}),
  });
  if (mode === 'safe') {
    return [
      ...rest,
      create(Effect.Allow),
      create(Effect.Deny, 'isAdminUser()'),
      create(Effect.Deny, 'isBotUser()'),
    ];
  }

  return mode === 'none'
    ? rest
    : [...rest, create(mode === 'block' ? Effect.Deny : Effect.Allow)];
}
