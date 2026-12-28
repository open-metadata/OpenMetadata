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

import { http, HttpResponse } from 'msw';
import { expect, it } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  AI_APP_MODE,
  DEFAULT_APP_MODE,
} from '../../../../../../constants/appMode.constants';
import { EvaluateAccess } from '../../../../../../generated/api/permissions/evaluateAccess';
import { useAppModeStore } from '../../../../../../hooks/useAppMode';
import { openPicker } from '../../../../../../test/browser/entity-matrix/entityMatrix';
import { searchPage } from '../../../../../../test/browser/fixtures/paging';
import { worker } from '../../../../../../test/browser/msw';
import { renderWithApp } from '../../../../../../test/browser/renderWithApp';
import { surfaceLuminance } from '../../../../../../test/browser/theme';
import AccessControlDebuggerPanel from './AccessControlDebuggerPanel';

it('evaluates a team by keyboard, preserves the hash and reports the same evidence in both themes', async () => {
  const evaluations: EvaluateAccess[] = [];
  const team = { name: 'Growth', entityType: 'team', userCount: 240 };
  const user = { name: 'Ada', displayName: 'Ada Green', entityType: 'user' };
  const table = {
    entityType: 'table',
    name: 'sales',
    fullyQualifiedName: 'prod.sales',
  };
  const owner = {
    policy: 'Retention',
    rule: 'Block removal',
    path: ['Compliance', 'Legal'],
    ownerTeam: 'Legal',
  };
  const grant = {
    policy: 'Analyst',
    role: 'Manager',
    rule: 'Manage tables',
    path: ['Organization', 'Growth'],
  };
  const allowed = { decision: 'Allow', reason: 'Admin' };
  const denied = {
    decision: 'Deny',
    reason: 'Rule',
    decidedBy: owner,
    overruled: [grant],
    steps: [
      { source: grant, matched: true, effect: 'allow' },
      {
        source: {
          path: ['Growth'],
          policy: 'Regions',
          rule: 'Regional access',
        },
        matched: false,
        effect: 'allow',
        condition: 'matchTeam()',
        conditionResult: false,
      },
      {
        source: owner,
        matched: true,
        effect: 'deny',
        condition: "matchAnyTag('Tier.Tier1')",
        conditionResult: true,
      },
    ],
  };
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const url = new URL(request.url);
      const index = url.searchParams.get('index') ?? '';

      if (index.includes('team')) {
        return HttpResponse.json(searchPage([team], url));
      }

      return HttpResponse.json(
        index.includes('user')
          ? searchPage([user], url)
          : searchPage([table], url)
      );
    }),
    http.get('/api/v1/teams', () =>
      HttpResponse.json({
        data: [{ name: 'Growth', userCount: 240 }],
        paging: { total: 1 },
      })
    ),
    http.get('/api/v1/policies/resources', () =>
      HttpResponse.json({ data: [{ name: 'table', operations: ['Delete'] }] })
    ),
    http.get('/api/v1/users', ({ request }) => {
      const params = new URL(request.url).searchParams;
      if (params.get('team') !== 'Growth') {
        return new HttpResponse(null, { status: 400 });
      }

      return HttpResponse.json({
        data: [user, { name: 'bob', displayName: 'Bob Smith' }],
        paging: { total: 2 },
      });
    }),
    http.get('/api/v1/permissions/debug/user/Ada', () =>
      HttpResponse.json({ teamPermissions: [], directRoles: [] })
    ),
    http.get('/api/v1/permissions/debug/team/Growth', () =>
      HttpResponse.json({
        directRoles: [],
        teamPermissions: [
          {
            team: { name: 'Growth' },
            teamHierarchy: [{ name: 'Growth' }, { name: 'Organization' }],
            hierarchyLevel: 0,
          },
          {
            team: { name: 'Organization' },
            teamHierarchy: [{ name: 'Organization' }],
            hierarchyLevel: 1,
            rolePermissions: [
              {
                role: { name: 'Manager', id: 'manager' },
                policies: [
                  {
                    policy: { name: 'Analyst' },
                    rules: [
                      {
                        name: 'Manage tables',
                        resources: ['table'],
                        operations: ['Delete'],
                        effect: 'allow',
                      },
                    ],
                  },
                ],
              },
            ],
          },
        ],
      })
    ),
    http.post('/api/v1/permissions/debug/evaluate', async ({ request }) => {
      const body = (await request.json()) as EvaluateAccess;
      evaluations.push(body);

      return HttpResponse.json({
        results: body.principals.flatMap((principal) =>
          body.checks.map((check) => ({
            principal,
            check,
            saved: check.whatIf ? allowed : denied,
            members: check.whatIf ? [] : [{ principal: user, saved: allowed }],
            membersChecked: check.whatIf ? 2 : 200,
            membersTotal: check.whatIf ? 2 : 240,
          }))
        ),
      });
    })
  );
  useAppModeStore.setState({ currentMode: AI_APP_MODE });
  const url = '/my-data#access-control/permission-debugger';
  renderWithApp(
    <AccessControlDebuggerPanel
      resultActions={({ result }) => <output>{result.check.assetFqn}</output>}
    />,
    { url, path: '/my-data' }
  );
  const subject = page.getByRole('combobox', {
    name: 'Can this team or person',
  });

  await expect
    .element(page.getByTestId('debugger-empty'))
    .toHaveTextContent('Search for a team or person to see what they can do');

  await subject.click();

  await expect.element(page.getByText('Type a name to search.')).toBeVisible();

  await subject.fill('Gr');

  await expect
    .element(page.getByRole('option', { name: /Growth/ }))
    .toBeVisible();

  await expect.element(page.getByRole('option', { name: /Ada/ })).toBeVisible();
  await expect
    .element(page.getByRole('option', { name: /Growth/ }))
    .toHaveTextContent('Team, 240 members');

  await userEvent.keyboard('{ArrowDown}{Enter}');

  await expect.element(subject).toHaveValue('Growth');
  await expect
    .element(page.getByTestId('debugger-person-only'))
    .toHaveTextContent('Everything Growth can do');
  await expect
    .poll(() =>
      evaluations.some((body) => body.checks.some((check) => !check.assetFqn))
    )
    .toBe(true);

  const cell = page.getByRole('button', { name: 'Tables, Delete: Blocked' });
  await cell.click();

  await expect.element(cell).toHaveAttribute('aria-pressed', 'true');
  await expect
    .element(page.getByTestId('cell-detail'))
    .toHaveTextContent(/Delete.*Denied.*Retention/);

  await openPicker(
    page.getByRole('button', { name: /Do this/i }),
    page.getByRole('option', { name: 'Delete' })
  );
  await userEvent.keyboard('{ArrowDown}{Enter}');
  await page.getByRole('combobox', { name: 'On this asset' }).fill('sales');

  await expect
    .element(page.getByRole('option', { name: /prod.sales/ }))
    .toBeVisible();

  await userEvent.keyboard('{ArrowDown}{Enter}');
  const verdict = page.getByTestId('debugger-verdict');

  await expect.element(verdict).toHaveTextContent('Denied');
  await expect
    .element(verdict)
    .toHaveTextContent('Retention blocks this, and a block always wins.');
  await expect
    .element(verdict)
    .toHaveTextContent('Analyst would have allowed it.');
  await expect
    .element(page.getByTestId('inheritance'))
    .toHaveTextContent(/Organization.*Allows, but overruled.*Analyst.*Growth/);
  await expect
    .element(page.getByTestId('inheritance'))
    .toHaveTextContent(
      /Owner team blocks.*Compliance → Legal → Retention → Block removal/
    );
  await expect
    .element(page.getByTestId('debugger-members'))
    .toHaveTextContent('Checked 200 of 240 members');
  await expect
    .element(page.getByRole('status'))
    .toHaveTextContent('prod.sales');
  expect(evaluations.filter((body) => body.includeSteps)).toEqual([
    {
      principals: [{ type: 'team', name: 'Growth' }],
      checks: [
        { resource: 'table', operation: 'Delete', assetFqn: 'prod.sales' },
      ],
      includeSteps: true,
    },
  ]);

  const root = document.documentElement;
  const wasDark = root.classList.contains('dark-mode');
  try {
    for (const dark of [false, true]) {
      root.classList.toggle('dark-mode', dark);

      await expect
        .poll(() => (surfaceLuminance(verdict.element()) ?? 1) < 0.5)
        .toBe(dark);
      await expect.element(verdict).toBeVisible();
    }
  } finally {
    root.classList.toggle('dark-mode', wasDark);
  }
  await userEvent.click(page.getByRole('tab', { name: 'Where it comes from' }));
  await userEvent.keyboard('{ArrowRight}{Enter}');

  await expect
    .element(page.getByTestId('rules-checked'))
    .toHaveTextContent(/Block removal.*Manage tables.*Regional access/);
  await expect
    .element(page.getByTestId('rules-checked'))
    .toHaveTextContent(/condition.*false/i);

  await userEvent.click(page.getByRole('tab', { name: /Everything/ }));

  await expect
    .element(page.getByRole('table', { name: 'Permissions' }))
    .toBeVisible();

  await userEvent.click(page.getByRole('tab', { name: /Who else/ }));

  const others = page.getByTestId('who-else');

  await expect
    .element(others.getByRole('button', { name: 'No Growth Team. Retention' }))
    .toBeVisible();
  await expect
    .element(others.getByRole('button', { name: 'No Ada Green Retention' }))
    .toBeVisible();
  await expect.element(others).not.toHaveTextContent('→');
  await expect
    .element(page.getByRole('button', { name: 'Next' }))
    .not.toBeInTheDocument();
  expect(evaluations.at(-1)?.principals).toEqual([
    { type: 'user', name: 'Ada' },
  ]);

  await userEvent.click(page.getByText('It had no tags'));

  await expect.element(verdict).toHaveTextContent('Admins skip every policy');
  await expect
    .element(page.getByTestId('debugger-members'))
    .toHaveTextContent(
      /All 2 members get the same answer.*Ada.*Same as the team.*Bob Smith.*Same as the team/
    );
  expect(evaluations.at(-1)?.checks[0].whatIf).toEqual({ tags: [] });

  await page.getByRole('tab', { name: 'Where it comes from' }).click();

  await expect
    .element(page.getByRole('tabpanel'))
    .toHaveTextContent(
      'Admins skip every role and policy, so nothing inherited applies.'
    );

  await page.getByRole('tab', { name: 'Rules checked' }).click();

  await expect
    .element(page.getByRole('tabpanel'))
    .toHaveTextContent(
      'Admins can perform every operation, so no rules were read.'
    );

  await page.getByRole('tab', { name: 'Who else can' }).click();
  await others.getByRole('button', { name: 'Yes Ada Green Admin' }).click();

  await expect.element(subject).toHaveValue('Ada Green');
  await expect.element(verdict).toHaveTextContent('Denied');
  expect(evaluations.at(-1)?.checks[0].whatIf).toBeUndefined();
  expect(window.location.hash).toContain('#access-control/permission-debugger');

  useAppModeStore.setState({ currentMode: DEFAULT_APP_MODE });

  await expect.element(verdict).not.toBeInTheDocument();
  await expect
    .element(page.getByTestId('debugger-question'))
    .not.toBeInTheDocument();
}, 60000);

it('keeps the current verdict while searching and discards simulations on reselection', async () => {
  const requests: EvaluateAccess[] = [];
  const user = { name: 'Ada', entityType: 'user' };
  const table = {
    entityType: 'table',
    name: 'sales',
    fullyQualifiedName: 'prod.sales',
  };
  const direct = {
    role: 'Curator',
    path: ['Ada'],
    policy: 'Team policy',
    rule: 'Manage assets',
  };
  const teams = ['Analysts', 'Finance', 'Organization'].map((name) => ({
    name,
  }));
  const inherited = [
    ['Organization', 'Finance', 'Analysts', 'Ada'],
    ['Finance', 'Analysts', 'Ada'],
    ['Analysts', 'Ada'],
  ].map((path) => ({
    source: { path, policy: 'Owners', rule: 'Delete owned assets' },
    effect: 'allow',
    condition: 'isOwner()',
    conditionResult: false,
    matched: false,
  }));
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const url = new URL(request.url);
      const index = url.searchParams.get('index') ?? '';
      if (index.includes('team')) {
        return HttpResponse.json(searchPage([], url));
      }

      return HttpResponse.json(
        searchPage(index.includes('user') ? [user] : [table], url)
      );
    }),
    http.get('/api/v1/teams', () =>
      HttpResponse.json({
        data: [{ name: 'Growth', userCount: 240 }],
        paging: { total: 1 },
      })
    ),
    http.get('/api/v1/policies/resources', () =>
      HttpResponse.json({ data: [{ name: 'table', operations: ['Delete'] }] })
    ),
    http.get('/api/v1/permissions/debug/user/Ada', () =>
      HttpResponse.json({
        directRoles: [{ role: { id: 'r', name: 'Curator' }, policies: [] }],
        teamPermissions: teams.map((team, hierarchyLevel) => ({
          team,
          hierarchyLevel,
          teamHierarchy: teams.slice(hierarchyLevel),
        })),
      })
    ),
    http.post('/api/v1/permissions/debug/evaluate', async ({ request }) => {
      const body = (await request.json()) as EvaluateAccess;
      requests.push(body);
      const [check] = body.checks;
      const saved = check.whatIf
        ? { decision: 'Deny', reason: 'NoRule' }
        : {
            decision: 'Allow',
            reason: 'Rule',
            decidedBy: direct,
            steps: [
              ...inherited,
              { source: direct, matched: true, effect: 'allow' },
            ],
          };

      return HttpResponse.json({
        results: [
          {
            principal: body.principals[0],
            check,
            saved,
            membersChecked: 0,
            membersTotal: 0,
            members: [],
          },
        ],
      });
    })
  );
  useAppModeStore.setState({ currentMode: AI_APP_MODE });
  renderWithApp(<AccessControlDebuggerPanel />, {
    url: '/my-data#access-control/permission-debugger',
    path: '/my-data',
  });
  const subject = page.getByRole('combobox', {
    name: 'Can this team or person',
  });
  const person = page.getByRole('option', { name: /Ada/ });
  const verdict = page.getByTestId('debugger-verdict');
  await subject.fill('Ad');
  await userEvent.click(person);
  await openPicker(
    page.getByRole('button', { name: /Do this/i }),
    page.getByRole('option', { name: 'Delete' })
  );
  await userEvent.click(page.getByRole('option', { name: 'Delete' }));
  const asset = page.getByRole('option', { name: /prod.sales/ });
  await page.getByRole('combobox', { name: 'On this asset' }).fill('sales');

  await expect.element(asset).toBeVisible();

  await userEvent.click(asset);

  await expect
    .element(verdict)
    .toHaveTextContent('Team policy allows this action');
  await expect
    .element(page.getByTestId('inheritance'))
    .toHaveTextContent(/Curator.*Team policy/);
  await expect
    .element(page.getByTestId('debugger-members'))
    .not.toBeInTheDocument();

  await userEvent.click(page.getByRole('tab', { name: 'Rules checked' }));

  await expect
    .element(page.getByTestId('rules-checked'))
    .toHaveTextContent(
      /Ada → Curator → Team policy.*Organization → Finance → Analysts → Ada.*Finance → Analysts → Ada.*Analysts → Ada/
    );

  await userEvent.click(page.getByText('It had no domains'));

  await expect.element(verdict).toHaveTextContent('No rule grants this access');
  expect(requests.at(-1)?.checks[0].whatIf).toEqual({ domains: [] });

  await userEvent.fill(subject, 'Ad');

  await expect.element(verdict).toHaveTextContent('No rule grants this access');
  await expect.element(person).toBeVisible();

  await userEvent.click(person);

  await expect.element(verdict).toHaveTextContent('Allowed');
  expect(requests.at(-1)?.checks[0].whatIf).toBeUndefined();
}, 60000);
