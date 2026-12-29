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

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { act, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { SearchIndex } from '../../../../../../enums/search.enum';
import {
  AccessResult,
  Decision,
  Operation,
  Reason,
  Type,
} from '../../../../../../generated/api/permissions/accessEvaluation';
import type { EvaluateAccess } from '../../../../../../generated/api/permissions/evaluateAccess';
import { useIsAiMode } from '../../../../../../hooks/useAppMode';
import { evaluateAccess } from '../../../../../../rest/permissionAPI';
import { searchQuery } from '../../../../../../rest/searchAPI';
import AccessControlDebuggerPanel from './AccessControlDebuggerPanel';
import { DebuggerDetails } from './DebuggerDetails';
import { DebuggerMatrix } from './DebuggerMatrix';
import { DebuggerWhoElse } from './DebuggerWhoElse';

jest.mock('../../../../../../hooks/useAppMode', () => ({
  useIsAiMode: jest.fn(),
}));
jest.mock('../../../../../../rest/permissionAPI', () => ({
  evaluateAccess: jest.fn(),
  getTeamPermissionDebug: jest
    .fn()
    .mockResolvedValue({ data: { teamPermissions: [], directRoles: [] } }),
}));
jest.mock('../../../../../../rest/searchAPI', () => ({
  searchQuery: jest
    .fn()
    .mockResolvedValue({ hits: { hits: [], total: { value: 0 } } }),
}));
jest.mock('../../../../../../rest/teamsAPI', () => ({
  getTeams: jest.fn().mockResolvedValue({ data: [] }),
}));
jest.mock('../../../../../../rest/rolesAPIV1', () => ({
  getPolicyResources: jest.fn().mockResolvedValue({ data: [] }),
}));

const principal = { type: Type.Team, name: 'Growth' };
const check = {
  resource: 'table',
  assetFqn: 'prod.sales',
  operation: Operation.Delete,
};
const result: AccessResult = {
  principal,
  check,
  membersChecked: 100,
  membersTotal: 201,
  members: [
    {
      principal: { name: 'Ada', type: Type.User },
      saved: { reason: Reason.Admin, decision: Decision.Allow },
    },
  ],
  saved: { decision: Decision.Deny, reason: Reason.NoRule },
};
const response = (value: AccessResult) => ({ data: { results: [value] } });
const mount = () =>
  render(
    <QueryClientProvider client={new QueryClient()}>
      <DebuggerDetails check={check} principal={principal} resources={[]} />
    </QueryClientProvider>
  );

it('keeps the three new pickers and their requests out of classic settings', async () => {
  jest.mocked(useIsAiMode).mockReturnValue(false);
  const client = new QueryClient();
  const panel = (
    <QueryClientProvider client={client}>
      <AccessControlDebuggerPanel />
    </QueryClientProvider>
  );
  const view = render(panel);

  expect(screen.queryByTestId('debugger-question')).toBeNull();
  expect(searchQuery).not.toHaveBeenCalledWith(
    expect.objectContaining({ searchIndex: 'team' })
  );

  jest.mocked(useIsAiMode).mockReturnValue(true);
  view.rerender(
    <QueryClientProvider client={client}>
      <AccessControlDebuggerPanel />
    </QueryClientProvider>
  );

  expect(await screen.findByTestId('debugger-question')).toBeVisible();
});

it('discards a late verdict after a what-if change and shows member exceptions', async () => {
  let finish!: () => void;
  (evaluateAccess as jest.Mock)
    .mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = () =>
            resolve(
              response({
                ...result,
                saved: { reason: Reason.Admin, decision: Decision.Allow },
              })
            );
        })
    )
    .mockResolvedValueOnce(response(result));
  mount();
  await userEvent
    .setup({ advanceTimers: jest.advanceTimersByTime })
    .click(await screen.findByRole('switch', { name: 'label.debug-no-tags' }));
  const verdict = await screen.findByTestId('debugger-verdict');

  expect(verdict).toHaveTextContent('label.denied');
  expect(screen.getByTestId('debugger-members')).toHaveTextContent('Ada');
  expect(screen.getByTestId('debugger-members')).toHaveTextContent(
    'message.admins-skip-every-policy'
  );

  await act(async () => finish());

  expect(screen.getByTestId('debugger-verdict')).toHaveTextContent(
    'label.debug-no-rule'
  );
  expect(evaluateAccess).toHaveBeenLastCalledWith(
    {
      principals: [principal],
      checks: [{ ...check, whatIf: { tags: [] } }],
      includeSteps: true,
    },
    expect.anything()
  );
});

it('removes an old decision on error and retries the current simulation', async () => {
  (evaluateAccess as jest.Mock)
    .mockResolvedValueOnce(response(result))
    .mockRejectedValueOnce(new Error())
    .mockResolvedValueOnce(
      response({
        ...result,
        saved: { reason: Reason.Reviewer, decision: Decision.Allow },
      })
    );
  mount();
  await screen.findByTestId('debugger-verdict');
  await userEvent
    .setup({ advanceTimers: jest.advanceTimersByTime })
    .click(screen.getByRole('switch', { name: 'label.debug-owned' }));

  expect(await screen.findByRole('alert')).toBeVisible();
  expect(screen.queryByTestId('debugger-verdict')).toBeNull();

  await userEvent
    .setup({ advanceTimers: jest.advanceTimersByTime })
    .click(screen.getByRole('button', { name: 'label.retry' }));

  expect(await screen.findByTestId('debugger-verdict')).toHaveTextContent(
    'message.reviewer-of-this-asset'
  );
  expect(evaluateAccess).toHaveBeenLastCalledWith(
    expect.objectContaining({
      checks: [{ ...check, whatIf: { owners: [principal] } }],
    }),
    expect.anything()
  );
});

it('paginates people and teams without mixing decisions or rechecking the subject', async () => {
  const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
  const calls: EvaluateAccess[] = [];
  (searchQuery as jest.Mock).mockImplementation(
    ({ pageNumber, searchIndex }) => {
      const names =
        pageNumber === 1
          ? Array.from({ length: 12 }, (_, i) =>
              i === 0 ? 'Growth' : searchIndex + i
            )
          : [searchIndex + 'Last'];

      return Promise.resolve({
        hits: {
          hits: names.map((name) => ({ _source: { name } })),
          total: { value: 13 },
        },
      });
    }
  );
  (evaluateAccess as jest.Mock).mockImplementation((body: EvaluateAccess) => {
    calls.push(body);

    return Promise.resolve({
      data: {
        results: body.principals.map((item) => ({
          ...result,
          principal: item,
          saved:
            item.name === 'user1'
              ? { decision: Decision.Allow, reason: Reason.Admin }
              : result.saved,
        })),
      },
    });
  });
  render(
    <QueryClientProvider client={new QueryClient()}>
      <DebuggerWhoElse result={result} />
    </QueryClientProvider>
  );

  expect(await screen.findByText(/team11/)).toBeVisible();
  expect(screen.getByText('user1')).toBeVisible();
  expect(screen.getByText('label.yes')).toBeVisible();
  expect(calls[0].principals).toHaveLength(23);
  expect(calls[0].principals).toContainEqual({ type: 'user', name: 'Growth' });
  expect(calls[0].principals).not.toContainEqual(principal);

  await user.click(screen.getByRole('button', { name: 'label.next' }));

  expect(await screen.findByText(/teamLast/)).toBeVisible();
  expect(screen.queryByText(/team11/)).toBeNull();
  expect(screen.getByRole('button', { name: 'label.next' })).toBeDisabled();
  expect(calls[1].principals).toEqual([
    { name: SearchIndex.USER + 'Last', type: 'user' },
    { name: SearchIndex.TEAM + 'Last', type: 'team' },
  ]);
});

it('evaluates type-level operations in batches of 50 without carrying an asset into the matrix', async () => {
  const calls: EvaluateAccess[] = [];
  const operations = Object.values(Operation)
    .filter((op) => op !== Operation.All)
    .slice(0, 51);
  (evaluateAccess as jest.Mock).mockImplementation((body: EvaluateAccess) => {
    calls.push(body);

    return Promise.resolve({
      data: {
        results: body.checks.map((item) => ({
          ...result,
          check: item,
          saved: { decision: Decision.Conditional, reason: Reason.Rule },
        })),
      },
    });
  });
  render(
    <QueryClientProvider client={new QueryClient()}>
      <DebuggerMatrix
        principal={principal}
        resources={[{ name: 'table', operations }]}
      />
    </QueryClientProvider>
  );

  expect(
    (await screen.findAllByRole('button', { name: /debug-conditional/ })).length
  ).toBeGreaterThan(0);
  expect(calls.map((item) => item.checks.length)).toEqual([50, 1]);
  expect(calls.flatMap((item) => item.checks)).toEqual(
    operations.map((operation) => ({ resource: 'table', operation }))
  );
});
