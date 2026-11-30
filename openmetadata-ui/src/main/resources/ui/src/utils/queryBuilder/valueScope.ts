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
import type { Config, JsonTree } from '@react-awesome-query-builder/ui';
import { Utils as QbUtils } from '@react-awesome-query-builder/ui';
import type {
  QueryFieldInterface,
  QueryFilterInterface,
} from '../../interface/queryFilter.interface';
import { toElasticSearchQuery } from './formatters';

// A node of the tree as `QbUtils.getTree` returns it, where `children1` is always an array.
export interface QueryBuilderScopeNode {
  id?: string;
  type?: string;
  properties?: {
    conjunction?: string;
    not?: boolean;
    field?: string | null;
    operator?: string | null;
    value?: unknown[];
  };
  children1?: QueryBuilderScopeNode[];
}

const GROUP_TYPE = 'group';
const AND = 'AND';

const childrenOf = (node: QueryBuilderScopeNode): QueryBuilderScopeNode[] =>
  Array.isArray(node.children1) ? node.children1 : [];

// Ancestors of the rule, outermost first, each paired with the child that leads towards it.
const findPath = (
  node: QueryBuilderScopeNode,
  ruleId: string
):
  | Array<{ group: QueryBuilderScopeNode; next: QueryBuilderScopeNode }>
  | undefined => {
  for (const child of childrenOf(node)) {
    if (child.id === ruleId) {
      return [{ group: node, next: child }];
    }
    const below = findPath(child, ruleId);
    if (below) {
      return [{ group: node, next: child }, ...below];
    }
  }

  return undefined;
};

/**
 * The nodes every match must also satisfy when the rule `ruleId` holds: its siblings in each enclosing AND group.
 * An OR or negated group's siblings are alternatives, not constraints, so that level contributes nothing. A
 * `rule_group` is a nested query whose children only mean something inside it, so constraints stop there.
 * ADR:2026-11-30-query-builder-value-options-narrow-to-the-and-ed-rules
 */
export const getRuleConstraints = (
  root: QueryBuilderScopeNode | undefined,
  ruleId: string
): QueryBuilderScopeNode[] => {
  const path = root ? findPath(root, ruleId) : undefined;
  const constraints: QueryBuilderScopeNode[] = [];

  for (const { group, next } of path ?? []) {
    if (group.type !== GROUP_TYPE) {
      break;
    }
    const isAnd = (group.properties?.conjunction ?? AND) === AND;
    if (isAnd && !group.properties?.not) {
      constraints.push(...childrenOf(group).filter((child) => child !== next));
    }
  }

  return constraints;
};

const combine = (
  queries: QueryFieldInterface[]
): QueryFilterInterface | undefined => {
  if (queries.length === 0) {
    return undefined;
  }

  return queries.length === 1
    ? { query: queries[0] }
    : { query: { bool: { must: queries } } };
};

/**
 * The Elasticsearch filter a rule's value options should be drawn from: the other rules it is AND-ed with, plus the
 * caller's `baseQueryFilter`. Undefined when nothing constrains the rule, so the caller keeps its unscoped options.
 */
export const getRuleValueScopeFilter = ({
  root,
  ruleId,
  config,
  baseQueryFilter,
}: {
  root: QueryBuilderScopeNode | undefined;
  ruleId: string;
  config: Config;
  baseQueryFilter?: QueryFilterInterface;
}): string | undefined => {
  const constraints = getRuleConstraints(root, ruleId);
  let constraintQuery: QueryFieldInterface | undefined;

  if (constraints.length > 0) {
    const scopeTree = {
      id: QbUtils.uuid(),
      type: GROUP_TYPE,
      properties: { conjunction: AND },
      children1: constraints,
    } as unknown as JsonTree;

    try {
      // Unfinished rules format to nothing, so a row mid-edit narrows nothing rather than everything.
      constraintQuery = toElasticSearchQuery(
        QbUtils.loadTree(scopeTree),
        config
      ).queryFilter?.query;
    } catch {
      constraintQuery = undefined;
    }
  }

  const filter = combine(
    [baseQueryFilter?.query, constraintQuery].filter(
      (query): query is QueryFieldInterface => Boolean(query)
    )
  );

  return filter ? JSON.stringify(filter) : undefined;
};

const DELETED_FIELD = 'deleted';
const NOT_EQUAL = 'not_equal';

// The Deleted rule among the constraints, looking inside AND-ed groups too: a sibling group is formatted into the
// filter whole, so a Deleted rule within it binds the scope as much as a direct sibling does.
const findDeletedRule = (
  nodes: QueryBuilderScopeNode[]
): QueryBuilderScopeNode | undefined => {
  for (const node of nodes) {
    if (node.type === 'rule' && node.properties?.field === DELETED_FIELD) {
      return node;
    }
    const isAnd = (node.properties?.conjunction ?? AND) === AND;
    const inner =
      node.type === GROUP_TYPE && isAnd && !node.properties?.not
        ? findDeletedRule(childrenOf(node))
        : undefined;
    if (inner) {
      return inner;
    }
  }

  return undefined;
};

/**
 * Whether the rule's options must come from deleted assets: the option lookup applies its own `deleted` flag on top of
 * the filter, so a sibling "Deleted is true" carried only in the filter would leave every option list empty.
 */
export const isRuleScopedToDeleted = (
  root: QueryBuilderScopeNode | undefined,
  ruleId: string
): boolean => {
  const deletedRule = findDeletedRule(getRuleConstraints(root, ruleId));
  const value = deletedRule?.properties?.value?.[0] === true;

  return deletedRule?.properties?.operator === NOT_EQUAL ? !value : value;
};
