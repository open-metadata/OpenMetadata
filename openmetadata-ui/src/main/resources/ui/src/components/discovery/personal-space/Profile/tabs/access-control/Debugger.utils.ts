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

import { isEqual } from 'lodash';
import {
  AccessDecision,
  AccessPrincipal,
  AccessSource,
  AccessStep,
  Decision,
  Reason,
} from '../../../../../../generated/api/permissions/accessEvaluation';
import {
  Effect,
  Operation,
  Rule,
} from '../../../../../../generated/entity/policies/policy';
import type { PermissionDebugInfo } from '../../../../../../rest/permissionAPI';

export const decisions = {
  [Decision.Allow]: 'label.allowed',
  [Decision.Deny]: 'label.denied',
  [Decision.Conditional]: 'label.debug-conditional',
};

export const reasons = {
  [Reason.Admin]: 'message.admins-skip-every-policy',
  [Reason.Reviewer]: 'message.reviewer-of-this-asset',
  [Reason.NoRule]: 'label.debug-no-rule',
  [Reason.Rule]: 'label.debug-decided',
};

export const subjectLabel = (principal: AccessPrincipal, displayName: string) =>
  principal.type === 'team'
    ? displayName
    : displayName.trim().split(/\s+/)[0] || principal.name;

export const sourcePath = (source: AccessSource) =>
  [...source.path, source.role, source.policy, source.rule]
    .filter(Boolean)
    .join(' → ');

export function stepResult(decision: AccessDecision, step: AccessStep) {
  if (decision.decidedBy && isEqual(decision.decidedBy, step.source)) {
    return 'label.debug-decided';
  }
  if (decision.overruled?.some((source) => isEqual(source, step.source))) {
    return 'label.debug-overruled';
  }

  return step.matched ? 'label.matched' : 'label.debug-unmatched';
}

export function inheritanceLevels(
  info: PermissionDebugInfo,
  principal: AccessPrincipal,
  steps: AccessStep[]
) {
  const membership = steps.filter(
    ({ source }) => !source.ownerTeam && source.path.at(-1) === principal.name
  );
  const teams = [...(info.teamPermissions ?? [])].sort(
    (a, b) => b.hierarchyLevel - a.hierarchyLevel
  );
  const levels = teams.map(
    ({ team, teamHierarchy, rolePermissions, directPolicies, teamType }) => ({
      name: team.name,
      title: team.displayName || team.name,
      teamType: teamType ?? '',
      depth: Math.max(0, (teamHierarchy?.length ?? 1) - 1),
      path: teamHierarchy?.length
        ? [...teamHierarchy]
            .reverse()
            .map((item) => item.name)
            .join(' → ')
        : team.name,
      roles: (rolePermissions ?? []).map(({ role, policies }) => ({
        role,
        policies,
      })),
      policies: directPolicies ?? [],
      steps: membership.filter(
        ({ source }) =>
          source.path[0] === team.name &&
          (principal.type === 'team' || source.path.length > 1)
      ),
      label: 'label.team',
    })
  );
  if (principal.type === 'user') {
    levels.push({
      name: principal.name,
      title: principal.name,
      teamType: '',
      depth: 0,
      path: principal.name,
      roles: info.directRoles ?? [],
      policies: [],
      steps: membership.filter(({ source }) => source.path.length === 1),
      label: 'label.direct-role-plural',
    });
  }

  return levels;
}

export function ruleIndex(info: PermissionDebugInfo) {
  const rules = new Map<string, Rule>();
  const policies = [
    ...(info.directRoles ?? []).flatMap((role) => role.policies ?? []),
    ...(info.teamPermissions ?? []).flatMap((team) => [
      ...(team.directPolicies ?? []),
      ...(team.rolePermissions ?? []).flatMap((role) => role.policies ?? []),
    ]),
    ...(info.inheritedPermissions ?? []).flatMap((item) => item.policies ?? []),
  ];
  for (const policy of policies) {
    for (const rule of policy.rules ?? []) {
      rules.set(JSON.stringify([policy.policy.name, rule.name]), {
        name: rule.name,
        resources: rule.resources,
        condition: rule.condition,
        operations: rule.operations.filter((op): op is Operation =>
          Object.values<string>(Operation).includes(op)
        ),
        effect:
          rule.effect.toLowerCase() === Effect.Allow
            ? Effect.Allow
            : Effect.Deny,
      });
    }
  }

  return rules;
}
