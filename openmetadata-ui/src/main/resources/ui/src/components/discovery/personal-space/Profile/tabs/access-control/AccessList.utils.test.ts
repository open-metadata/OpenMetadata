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
  Policy,
  Rule,
} from '../../../../../../generated/entity/policies/policy';
import { Role } from '../../../../../../generated/entity/teams/role';
import {
  accessRows,
  collectPages,
  findings,
  matchesFilters,
} from './AccessList.utils';
import { policySummary, summary } from './PermissionMatrix.utils';
import { setSpecial, specialMode } from './PolicySpecial.utils';
import { parseCondition, printCondition } from './RuleCondition.utils';

const view: Rule = {
  effect: Effect.Allow,
  resources: ['all'],
  operations: [Operation.ViewAll],
  name: 'Read',
};
const policy: Policy = {
  id: 'p',
  name: 'Shared',
  rules: [
    view,
    {
      ...view,
      name: 'Edit',
      condition: "hasDomain('Finance')",
      resources: ['table'],
      operations: [Operation.EditTags],
      effect: Effect.Deny,
    },
  ],
};
const role: Role = {
  id: 'r',
  name: 'Analysts',
  policies: [{ type: 'policy', id: 'p', name: 'Shared' }],
  teams: [{ type: 'team', id: 't', name: 'Paris' }],
};

describe('saved access summaries', () => {
  it('finds a policy by the team receiving it through a role', () => {
    const [row] = accessRows([policy], [], false, [role]);

    expect(row.teams).toEqual(role.teams);
    expect(row.haystack).toContain('paris');
  });

  it('searches joined rules, teams and domain terms, matching effect and action on the same rule', () => {
    const [row] = accessRows([role], [policy], true);

    expect(
      matchesFilters(row, {
        search: 'paris tags',
        domain: 'Finance',
        permission: 'edit',
        effect: 'deny',
      })
    ).toBe(true);
    expect(matchesFilters(row, { permission: 'view', effect: 'deny' })).toBe(
      false
    );
    expect(summary(row.rules, 'view')).toBe('full');
    expect(summary(row.rules, 'edit')).toBe('blocks');
    expect(summary(row.rules, 'delete')).toBe('none');
    expect(summary([{ ...view, condition: 'isOwner()' }], 'view')).toBe(
      'limited'
    );
    expect(summary([{ ...view, resources: ['table'] }], 'view')).toBe(
      'limited'
    );
  });

  it('does not imply SCIM grants or special permissions from a wildcard', () => {
    expect(summary([view], 'view', 'scim')).toBe('none');
    expect(
      summary([{ ...view, operations: [Operation.Impersonate] }], 'run')
    ).toBe('none');
  });

  it('keeps role coverage conservative and explains only the restrictions on broad policy grants', () => {
    const owner = {
      ...view,
      condition: 'isOwner()',
      operations: [Operation.All],
    };
    const deny = {
      ...view,
      effect: Effect.Deny,
      operations: [Operation.EditDisplayName],
    };
    const scoped = { ...view, resources: ['table'] };
    const blocked = { ...view, effect: Effect.Deny };

    expect(policySummary([view, owner], 'view')).toEqual({
      level: 'full',
      restrictions: [],
    });
    expect(policySummary([owner, deny], 'edit')).toEqual({
      level: 'full',
      restrictions: [owner, deny],
    });
    expect(summary([owner, deny], 'edit')).toBe('limited');
    expect(policySummary([owner, blocked], 'view')).toEqual({
      level: 'blocks',
      restrictions: [],
    });
    expect(policySummary([scoped], 'view').level).toBe('limited');
    expect(policySummary([deny], 'edit').level).toBe('blocks');
    expect(policySummary([deny], 'run').level).toBe('none');
  });

  it('keeps separate permissions out of the Run summary and filter', () => {
    const rules = [
      {
        ...view,
        operations: [
          Operation.Impersonate,
          Operation.ExecuteSparqlQuery,
          Operation.CollaborateAll,
        ],
      },
    ];
    const [row] = accessRows([{ ...policy, rules }], [], false);

    expect(summary(row.rules, 'run')).toBe('none');
    expect(matchesFilters(row, { permission: 'run' })).toBe(false);
    expect(matchesFilters(row, { search: 'run' })).toBe(false);
  });

  it('reads hundreds of entries across cursors and stops at an empty page', async () => {
    const data = Array.from({ length: 237 }, (_, i) => i);
    const rows = await collectPages(async (cursor = '0') => {
      const start = Number(cursor);

      return {
        data: data.slice(start, start + 100),
        paging: { total: 250, after: String(start + 100) },
      };
    });

    expect(rows).toEqual(data);
  });

  it('reports actual default-role and bot exposure, excluding disabled, conditional and restricted policies', () => {
    const everyone = {
      ...role,
      teams: [{ type: 'team', name: 'Organization', id: 'org' }],
    };
    const rules = [
      view,
      { ...view, name: 'Certify', operations: [Operation.EditCertification] },
    ];
    const saved = {
      ...policy,
      rules: setSpecial(rules, Operation.Impersonate, 'allow'),
    };

    expect(
      findings([saved], [everyone])
        .map((item) => item.key)
        .sort()
    ).toEqual([
      'label.access-bot-anyone',
      'label.access-certify',
      'label.access-view-everything',
    ]);
    expect(findings([{ ...saved, enabled: false }], [everyone])).toHaveLength(
      0
    );

    const safe = setSpecial(rules, Operation.Impersonate, 'safe');

    expect(specialMode(safe, Operation.Impersonate)).toBe('safe');
    expect(findings([{ ...policy, rules: safe }], [role])).toHaveLength(0);
    expect(
      findings(
        [{ ...policy, rules: [{ ...view, condition: 'isOwner()' }] }],
        [everyone]
      )
    ).toHaveLength(0);
  });

  it('preserves custom and mixed-operation exceptions when a preset cannot represent them', () => {
    const mixed = [
      { ...view, operations: [Operation.Impersonate, Operation.ViewAll] },
    ];

    expect(setSpecial(mixed, Operation.Impersonate, 'block')).toStrictEqual(
      mixed
    );
  });

  it('retains parentheses and quoted operators when editing nested groups', () => {
    const expression = "(isOwner() && (hasDomain('A || B') || isReviewer()))";
    const parsed = parseCondition(expression);

    expect(parsed).toEqual({
      any: false,
      items: [
        'isOwner()',
        { any: true, items: ["hasDomain('A || B')", 'isReviewer()'] },
      ],
    });
    expect(printCondition(parsed)).toBe(expression);
  });
});
