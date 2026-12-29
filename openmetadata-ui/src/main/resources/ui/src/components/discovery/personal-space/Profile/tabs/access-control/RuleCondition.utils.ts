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

import { isAxiosError } from 'axios';
import type { Rule } from '../../../../../../generated/entity/policies/policy';
import { validateRuleCondition } from '../../../../../../rest/rolesAPIV1';

export type Condition = string | { any: boolean; items: Condition[] };

function conditionOperators(value: string) {
  const positions: number[] = [];
  let depth = 0;
  // Consume quoted strings as tokens, including doubled SpEL quote escapes.
  for (const token of value
    .slice(1, -1)
    .matchAll(/'(?:''|[^'])*'|"(?:""|[^"])*"|[()'"]|&&|\|\|/g)) {
    const [text] = token;
    if (["'", '"'].includes(text)) {
      return undefined;
    }
    if (text === '(') {
      depth++;
    }
    if (text === ')') {
      depth--;
    }
    if (depth < 0) {
      return undefined;
    }
    if (!depth && ['&&', '||'].includes(text)) {
      positions.push((token.index ?? 0) + 1);
    }
  }

  return depth ? undefined : positions;
}

// Expressions outside this builder's parenthesized grammar remain opaque leaves.
export function parseCondition(value: string): Condition {
  if (!value.startsWith('(') || !value.endsWith(')')) {
    return value;
  }
  const items: Condition[] = [];
  let start = 1,
    join = '';
  const bounds = conditionOperators(value);
  if (!bounds) {
    return value;
  }
  for (const i of bounds) {
    const op = value.slice(i, i + 2);
    if (join && join !== op) {
      return value;
    }
    join = op;
    items.push(parseCondition(value.slice(start, i).trim()));
    start = i + 2;
  }
  items.push(parseCondition(value.slice(start, -1).trim()));

  return { items, any: join === '||' };
}

export function printCondition(node: Condition): string {
  if (typeof node === 'string') {
    return node;
  }

  return (
    '(' + node.items.map(printCondition).join(node.any ? ' || ' : ' && ') + ')'
  );
}

export async function validateConditions(rules: Rule[], original: Rule[] = []) {
  const changed = rules.flatMap((rule) =>
    rule.condition &&
    !original.some((saved) => saved.condition === rule.condition)
      ? [rule.condition]
      : []
  );
  for (const condition of new Set(changed)) {
    // eslint-disable-next-line openmetadata-imports/no-api-calls-in-iteration -- one expression per request
    const { status } = await validateRuleCondition(
      encodeURIComponent(condition)
    ).catch((error: unknown) => {
      if (isAxiosError(error) && error.response?.status === 400) {
        return { status: 400 };
      }

      throw error;
    });
    if (![200, 204].includes(status)) {
      return false;
    }
  }

  return true;
}
