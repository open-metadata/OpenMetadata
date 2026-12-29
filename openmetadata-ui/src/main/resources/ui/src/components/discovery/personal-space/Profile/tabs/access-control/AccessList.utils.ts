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

import { uniqBy, words } from 'lodash';
import {
  Effect,
  Operation,
  Policy,
  Rule,
} from '../../../../../../generated/entity/policies/policy';
import { Role } from '../../../../../../generated/entity/teams/role';
import { Paging } from '../../../../../../generated/type/paging';
import { getPolicies, getRoles } from '../../../../../../rest/rolesAPIV1';
import { categories, matchesCategory } from './PermissionMatrix.utils';
import { anyAsset } from './RuleStorage.utils';

export async function collectPages<T>(
  load: (after?: string) => Promise<{ data: T[]; paging: Paging }>,
  signal?: AbortSignal
) {
  const items: T[] = [];
  let cursor: string | undefined;
  do {
    const { data, paging } = await load(cursor);
    items.push(...data);
    if (!data.length || cursor === paging?.after) {
      break;
    }
    cursor = paging?.after;
  } while (cursor && !signal?.aborted);

  return items;
}

export const loadPolicies = (signal?: AbortSignal) =>
  collectPages(
    (after) => getPolicies('roles,teams,domains', after, undefined, 100),
    signal
  );
export const loadRoles = (signal?: AbortSignal) =>
  collectPages(
    (after) =>
      getRoles('policies,teams,users,domains', after, undefined, false, 100),
    signal
  );

function collectDomains(
  entity: Role | Policy,
  included: Policy[],
  rules: Rule[]
) {
  const domains = [
    ...new Set(
      [
        ...(entity.domains ?? []),
        ...included.flatMap((policy) => policy.domains ?? []),
      ].flatMap((domain) => (domain.name ? [domain.name] : []))
    ),
  ];
  for (const rule of rules) {
    for (const match of (rule.condition ?? '').matchAll(
      /\b\w*domain\w*\s*\(([^)]*)\)/gi
    )) {
      for (const arg of match[1].matchAll(/['"]([^'"]+)['"]/g)) {
        if (!domains.includes(arg[1])) {
          domains.push(arg[1]);
        }
      }
    }
  }

  return domains;
}

type Links = NonNullable<Role['policies']>;

export const isBotReference = ({ name }: { name?: string }) =>
  words(name).some((word) => word.toLowerCase() === 'bot');

function accessScope(
  entity: Role | Policy,
  links: Links,
  teams: Links,
  people: Links,
  roles: boolean
) {
  if (teams.some((team) => team.name === 'Organization')) {
    return 'everyone';
  }
  if ([entity, ...links, ...people].some(isBotReference)) {
    return 'bot-plural';
  }
  if (teams.length || (!roles && links.length)) {
    return 'team-plural';
  }

  return people.length ? 'people' : 'not-used';
}

export function accessRows(
  entities: (Role | Policy)[],
  policies: Policy[],
  roles: boolean,
  assignedRoles: Role[] = []
) {
  const byPolicy = new Map<string, Role[]>();
  for (const role of assignedRoles) {
    for (const ref of role.policies ?? []) {
      const linked = byPolicy.get(ref.id) ?? [];
      linked.push(role);
      byPolicy.set(ref.id, linked);
    }
  }
  const index = new Map(policies.map((policy) => [policy.id, policy]));

  return entities.map((entity) => {
    const links =
      (roles ? (entity as Role).policies : (entity as Policy).roles) ?? [];
    const included = roles
      ? links.flatMap((link) => index.get(link.id) ?? [])
      : [entity as Policy];
    const rules = included
      .filter((policy) => policy.enabled !== false && !policy.disabled)
      .flatMap((policy) => policy.rules ?? []);
    const inherited = byPolicy.get(entity.id) ?? [];
    const teams = uniqBy(
      [
        ...(entity.teams ?? []),
        ...inherited.flatMap((role) => role.teams ?? []),
      ],
      'id'
    );
    const people = roles
      ? (entity as Role).users ?? []
      : uniqBy(
          inherited.flatMap((role) => role.users ?? []),
          'id'
        );
    const domains = collectDomains(entity, included, rules);
    const scope = accessScope(entity, links, teams, people, roles);
    const haystack = [entity, ...links, ...teams, ...people]
      .flatMap((ref) => [ref.name, ref.displayName, ref.description])
      .concat(
        domains,
        rules.flatMap((rule) => [
          rule.name,
          rule.effect,
          rule.condition,
          ...rule.operations,
          ...categories.filter((id) =>
            rule.operations.some((op) => matchesCategory(op, id))
          ),
          ...rule.resources,
        ])
      )
      .join(' ')
      .toLowerCase();

    return {
      id: entity.id,
      entity,
      links,
      domains,
      rules,
      scope,
      haystack,
      teams,
      people,
    };
  });
}

export function matchesFilters(
  row: ReturnType<typeof accessRows>[number],
  params: Record<string, string | undefined>
) {
  const { search, permission, effect, domain } = params;

  const nameMatches = (search ?? '')
    .toLowerCase()
    .trim()
    .split(/\s+/)
    .every((term) => row.haystack.includes(term));
  if (!nameMatches || (domain && !row.domains.includes(domain))) {
    return false;
  }
  if (!permission && !effect) {
    return true;
  }

  return row.rules.some(
    (rule) =>
      (!effect || rule.effect === effect) &&
      (!permission ||
        rule.operations.some((op) => matchesCategory(op, permission)))
  );
}

export function findings(policies: Policy[], roles: Role[]) {
  const defaults = new Set(
    roles
      .filter((role) =>
        role.teams?.some((team) => team.name === 'Organization')
      )
      .flatMap((role) => role.policies?.map((ref) => ref.id) ?? [])
  );

  return policies.flatMap((policy) => {
    if (policy.disabled || policy.enabled === false) {
      return [];
    }
    const rules = policy.rules ?? [];
    const unrestricted = (predicate: (rule: Rule) => boolean) =>
      rules.some(
        (rule) =>
          rule.effect === Effect.Allow &&
          !rule.condition?.trim() &&
          predicate(rule)
      ) &&
      !rules.some((rule) => rule.effect === Effect.Deny && predicate(rule));
    const global =
      defaults.has(policy.id) ||
      policy.teams?.some((team) => team.name === 'Organization');
    const keys: string[] = [];
    if (
      global &&
      unrestricted(
        (rule) =>
          anyAsset(rule) &&
          rule.operations.some(
            (op) => op === Operation.All || op === Operation.ViewAll
          )
      )
    ) {
      keys.push('label.access-view-everything');
    }
    if (
      unrestricted(
        (rule) =>
          (anyAsset(rule) || rule.resources.includes('user')) &&
          rule.operations.includes(Operation.Impersonate)
      )
    ) {
      keys.push('label.access-bot-anyone');
    }
    if (
      defaults.has(policy.id) &&
      unrestricted(
        (rule) =>
          anyAsset(rule) &&
          rule.operations.some((op) =>
            [
              Operation.EditCertification,
              Operation.EditAll,
              Operation.All,
            ].includes(op)
          )
      )
    ) {
      keys.push('label.access-certify');
    }

    return keys.map((key) => ({ policy, key }));
  });
}
