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

import { TFunction } from 'i18next';
import { kebabCase } from 'lodash';
import { ResourceDescriptor } from '../../../../../../generated/entity/policies/accessControl/resourceDescriptor';
import {
  Effect,
  Operation,
  Policy,
  Rule,
} from '../../../../../../generated/entity/policies/policy';
import { getEntityName } from '../../../../../../utils/EntityNameUtils';
import { anyAsset, isSpecial } from './RuleStorage.utils';

export const categories = [
  'view',
  'create',
  'edit',
  'delete',
  'run',
  'task',
] as const;
export type Category = (typeof categories)[number];

export function category(op: string): Category {
  if (op.endsWith('Task')) {
    return 'task';
  }
  if (op.startsWith('Bulk')) {
    return 'create';
  }

  return categories.find((id) => op.toLowerCase().startsWith(id)) ?? 'run';
}

const targets: Record<string, string> = {
  Basic: 'basics',
  Certification: 'certification',
  CustomFields: 'custom-property-plural',
  DataProfile: 'profile',
  DisplayName: 'display-name',
  Domains: 'domain-plural',
  EntityRelationship: 'relationship',
  GlossaryTerms: 'glossary-term-plural',
  IngestionPipelineAutomator: 'ingestion-pipeline',
  IngestionPipelineStatus: 'pipeline-status',
  KnowledgePanel: 'knowledge-panels',
  LifeCycle: 'life-cycle',
  Owners: 'owner-plural',
  PropertyValues: 'value-plural',
  Queries: 'query-plural',
  Reviewers: 'reviewer-plural',
  SampleData: 'sample-data',
  Tags: 'tag-plural',
  Teams: 'team-plural',
  TestCaseFailedRowsSample: 'failed-rows',
  TestDefinitionLibrary: 'test-definition-plural',
  Tests: 'test-plural',
  UserNotificationTemplate: 'notification-template',
  Users: 'user-plural',
  ProfilerGlobalConfiguration: 'profiler-configuration',
};
const actionLabels: Record<string, string> = {
  All: 'access-anything',
  ViewAll: 'view-all',
  AuditLogs: 'audit-log-plural',
  Impersonate: 'allow-impersonation',
  CollaborateAll: 'data-collaboration',
  GenerateToken: 'generate-token',
  ExecuteSparqlQuery: 'graph',
};

export function operationLabel(op: string, t: TFunction) {
  if (op === Operation.EditAll) {
    return t('label.edit-entity', {
      entity: t('label.all-entity', { entity: t('label.field-plural') }),
    });
  }
  if (op.startsWith('Bulk')) {
    return (
      t('label.' + kebabCase(op.slice(4))) + ' · ' + t('label.entity-plural')
    );
  }
  const match = /^(View|Edit|Create|Delete)(.+)$/.exec(op);
  if (match) {
    const [, action, target] = match;
    const label =
      target === 'Scim'
        ? 'SCIM'
        : t('label.' + (targets[target] ?? kebabCase(target)), {
            defaultValue: target,
          });

    return t('label.' + action.toLowerCase() + '-entity', { entity: label });
  }
  if (op.endsWith('Task')) {
    const action =
      op === 'ReassignTask' ? 'assign-to' : kebabCase(op.slice(0, -4));

    return t('label.task') + ' · ' + t('label.' + action);
  }

  return t('label.' + (actionLabels[op] ?? kebabCase(op)), {
    defaultValue: op,
  });
}

export function appliesTo(rule: Rule, resource: string) {
  return (
    rule.resources.includes(resource) || (anyAsset(rule) && resource !== 'scim')
  );
}

export function isSeparate(op: Operation) {
  return (
    op !== Operation.All &&
    !isSpecial(op) &&
    category(op) === 'run' &&
    ![Operation.Trigger, Operation.Deploy, Operation.Kill].includes(op)
  );
}

export const matchesCategory = (op: Operation, id: string) =>
  op === Operation.All ||
  (!isSpecial(op) && !isSeparate(op) && category(op) === id);

export type Level = 'full' | 'limited' | 'blocks' | 'none';

const completeAction: Partial<Record<Category, Operation>> = {
  view: Operation.ViewAll,
  edit: Operation.EditAll,
  delete: Operation.Delete,
};

// The policy list shows the scope of the grant alongside its conditions and exceptions.
// A role or matrix cell has no separate qualifier, so it must include them in its level.
export function policySummary(
  rules: Rule[],
  id: Category,
  resource?: string
): { level: Level; restrictions: Rule[] } {
  const relevant = rules.filter(
    (rule) =>
      (!resource || appliesTo(rule, resource)) &&
      rule.operations.some((op) => matchesCategory(op, id))
  );
  const blocks = relevant.filter((rule) => rule.effect === Effect.Deny);
  const grants = relevant.filter((rule) => rule.effect === Effect.Allow);
  const broad = (rule: Rule) =>
    (resource || anyAsset(rule)) &&
    rule.operations.some(
      (op) => op === Operation.All || op === completeAction[id]
    );

  if (blocks.some((rule) => !rule.condition && broad(rule)) || !grants.length) {
    return { level: blocks.length ? 'blocks' : 'none', restrictions: [] };
  }
  const full = grants.filter(broad);
  if (!full.length) {
    return { level: 'limited', restrictions: [] };
  }

  return {
    level: 'full',
    restrictions: full.some((rule) => !rule.condition)
      ? blocks
      : [...full, ...blocks],
  };
}

export function summary(rules: Rule[], id: Category, resource?: string): Level {
  const { level, restrictions } = policySummary(rules, id, resource);

  return restrictions.length ? 'limited' : level;
}

function coverage(
  block: boolean,
  grant: boolean,
  denies: number,
  allows: number
) {
  if (block) {
    return 'Deny';
  }
  if (denies) {
    return 'Conditional';
  }
  if (grant) {
    return 'Allow';
  }

  return allows ? 'Conditional' : 'NotAllow';
}

function covers(op: Operation, operation: Operation) {
  if (op === Operation.All || op === operation) {
    return true;
  }

  return (
    (op === Operation.EditAll && operation.startsWith('Edit')) ||
    (op === Operation.ViewAll && operation.startsWith('View'))
  );
}

// This is coverage of the role's rules. Conditions need a principal and asset to resolve.
export function roleMatrix(
  policies: Policy[],
  resources: ResourceDescriptor[]
) {
  const rules = policies
    .filter((policy) => policy.enabled !== false && !policy.disabled)
    .flatMap((policy) =>
      policy.rules.map((rule) => ({ rule, policy: getEntityName(policy) }))
    );

  return resources.flatMap(({ name, internal, operations = [] }) => {
    if (!name || internal || name === 'all') {
      return [];
    }
    const relevant = rules.filter(({ rule }) => appliesTo(rule, name));

    return operations
      .filter(
        (op) =>
          op !== Operation.All &&
          !isSpecial(op) &&
          (![Operation.EditAll, Operation.ViewAll].includes(op) ||
            !operations.some(
              (other) => other !== op && category(other) === category(op)
            ))
      )
      .map((operation) => {
        const hits = relevant.filter(({ rule }) =>
          rule.operations.some((op) => covers(op, operation))
        );
        const denies = hits.filter(({ rule }) => rule.effect === Effect.Deny);
        const allows = hits.filter(({ rule }) => rule.effect === Effect.Allow);
        const block = denies.some(({ rule }) => !rule.condition);
        const grant = allows.some(({ rule }) => !rule.condition);
        const access = coverage(block, grant, denies.length, allows.length);
        const sources = block
          ? denies.filter(({ rule }) => !rule.condition)
          : hits;

        return {
          resource: name,
          operation,
          access,
          policy: [...new Set(sources.map((item) => item.policy))].join(', '),
        };
      });
  });
}
