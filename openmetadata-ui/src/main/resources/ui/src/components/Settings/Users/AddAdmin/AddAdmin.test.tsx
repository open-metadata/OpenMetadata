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

import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { applyPatch } from 'fast-json-patch';
import { User } from '../../../../generated/entity/teams/user';
import { searchQuery } from '../../../../rest/searchAPI';
import { getUserById, updateUserDetail } from '../../../../rest/userAPI';
import { renderWithQueryClient } from '../../../../test/unit/test-utils';
import AddAdmin from './AddAdmin';

jest.mock('../../../../rest/searchAPI', () => ({ searchQuery: jest.fn() }));
jest.mock('../../../../rest/userAPI', () => ({
  getUserById: jest.fn(),
  updateUserDetail: jest.fn(),
}));
jest.mock('../../../../hooks/useApplicationStore', () => ({
  useApplicationStore: () => 'self',
}));
jest.mock('../../../../utils/ToastUtils', () => ({
  showInfoToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

const member: User = {
  id: 'u1',
  name: 'alex',
  email: 'alex@example.com',
  roles: [{ id: 'r1', type: 'role' }],
  teams: [{ id: 't1', type: 'team' }],
};

const results = (...users: User[]) => ({
  hits: {
    hits: users.map((_source) => ({ _source })),
    total: { value: users.length },
  },
});
const search = searchQuery as jest.Mock;
const grant = () =>
  screen.getByRole('button', { name: 'label.grant-admin-access' });

const openPicker = async () => {
  const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
  renderWithQueryClient(
    <AddAdmin onCreate={jest.fn()} onPromoted={jest.fn()} />
  );
  await user.click(screen.getByTestId('add-user'));
  await user.click(await screen.findByText('label.add-existing-user'));

  return user;
};

describe('AddAdmin', () => {
  beforeEach(() => {
    search.mockResolvedValue(results(member));
    jest.mocked(getUserById).mockResolvedValue(member);
  });

  it('excludes admins, bots, deleted users and the signed-in account before selection', async () => {
    search.mockResolvedValue(
      results(
        member,
        { ...member, id: 'bot', isBot: true },
        { ...member, id: 'admin', isAdmin: true },
        { ...member, id: 'deleted', deleted: true },
        { ...member, id: 'self' }
      )
    );
    await openPicker();

    expect(await screen.findAllByRole('radio')).toHaveLength(1);
    expect(screen.getByText(member.email)).toBeVisible();
    expect(grant()).toBeDisabled();
  });

  it.each([
    { op: 'add', current: member },
    { op: 'replace', current: { ...member, isAdmin: false } },
  ])(
    'uses $op for the freshly read flag and preserves the account',
    async ({ op, current }) => {
      jest.mocked(getUserById).mockResolvedValue(current);
      const user = await openPicker();
      await user.click(await screen.findByRole('radio'));

      expect(updateUserDetail).not.toHaveBeenCalled();

      await user.click(grant());

      await waitFor(() =>
        expect(
          screen.queryByText('label.grant-admin-access')
        ).not.toBeInTheDocument()
      );
      const [[id, patch]] = jest.mocked(updateUserDetail).mock.calls;

      expect(id).toBe(member.id);
      expect(patch).toEqual([{ op, path: '/isAdmin', value: true }]);
      expect(applyPatch(current, patch, true, false).newDocument).toEqual({
        ...member,
        isAdmin: true,
      });
    }
  );

  it.each([
    { isAdmin: true },
    { deleted: true },
    { isBot: true },
    { email: 'changed@example.com' },
  ])(
    'skips the write if eligibility changes after selection (%j)',
    async (change) => {
      jest.mocked(getUserById).mockResolvedValue({ ...member, ...change });
      const user = await openPicker();
      await user.click(await screen.findByRole('radio'));
      await user.click(grant());

      await waitFor(() =>
        expect(
          screen.queryByText('message.grant-admin-access')
        ).not.toBeInTheDocument()
      );

      expect(updateUserDetail).not.toHaveBeenCalled();
    }
  );

  it('ignores late results even when an earlier request finishes last', async () => {
    let resolveFirst: (value: ReturnType<typeof results>) => void;
    search.mockReturnValueOnce(
      new Promise((resolve) => {
        resolveFirst = resolve;
      })
    );
    await openPicker();
    fireEvent.change(screen.getByRole('textbox'), {
      target: { value: member.name },
    });

    expect(await screen.findByText(member.email)).toBeVisible();

    await act(async () => resolveFirst(results()));

    expect(screen.getByText(member.email)).toBeVisible();
  });

  it('recovers from a failed search without showing stale options', async () => {
    search.mockRejectedValueOnce(new Error());
    const user = await openPicker();

    await user.click(await screen.findByText('label.retry'));

    expect(await screen.findByText(member.email)).toBeVisible();
  });

  it.each([
    { status: 403, error: 'message.operation-forbidden-please-contact-admin' },
    { status: 409, error: 'Account changed' },
  ])(
    'keeps the selection and displays the PATCH $status error',
    async ({ status, error }) => {
      jest.mocked(updateUserDetail).mockRejectedValueOnce({
        response: { status, data: { message: 'Account changed' } },
      });
      const user = await openPicker();
      await user.click(await screen.findByRole('radio'));
      await user.click(grant());

      expect(await screen.findByText(error)).toBeVisible();
      expect(screen.getByRole('radio')).toBeChecked();
    }
  );

  it('clears the selection and refreshes when the account no longer exists', async () => {
    search.mockResolvedValueOnce(results(member)).mockResolvedValue(results());
    jest.mocked(getUserById).mockRejectedValueOnce({
      response: { status: 404, data: { message: 'User not found' } },
    });
    const user = await openPicker();
    await user.click(await screen.findByRole('radio'));
    await user.click(grant());

    expect(await screen.findByText('label.no-results-found')).toBeVisible();
    expect(await screen.findByText('User not found')).toBeVisible();
    expect(grant()).toBeDisabled();
    expect(updateUserDetail).not.toHaveBeenCalled();
  });

  it('prevents duplicate writes while saving and allows retry on failure', async () => {
    let rejectPatch: (error: Error) => void;
    jest.mocked(updateUserDetail).mockReturnValueOnce(
      new Promise((_, reject) => {
        rejectPatch = reject;
      })
    );
    const user = await openPicker();
    await user.click(await screen.findByRole('radio'));
    const submit = grant();
    await user.dblClick(submit);

    expect(submit).toBeDisabled();
    expect(updateUserDetail).toHaveBeenCalledTimes(1);

    await act(async () => rejectPatch(new Error()));

    expect(grant()).toBeEnabled();
    expect(screen.getByText(member.email)).toBeVisible();
  });
});
