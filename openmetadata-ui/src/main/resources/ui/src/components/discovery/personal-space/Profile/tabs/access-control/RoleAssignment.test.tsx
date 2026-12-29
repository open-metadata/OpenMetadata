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

import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import {
  getTeamByName,
  patchTeamDetail,
} from '../../../../../../rest/teamsAPI';
import { getUserById, updateUserDetail } from '../../../../../../rest/userAPI';
import { RoleAssignment } from './RoleAssignment';

jest.mock('../../../../../../rest/userAPI', () => ({
  getUserById: jest.fn(),
  updateUserDetail: jest.fn(),
}));
jest.mock('../../../../../../rest/teamsAPI', () => ({
  getTeamByName: jest.fn(),
  patchTeamDetail: jest.fn(),
}));
jest.mock('../../../../../../utils/ToastUtils', () => ({
  showSuccessToast: jest.fn(),
  showErrorToast: jest.fn(),
}));

jest.mock(
  '../../../../../common/UserTeamSelectableList/UserTeamSelectableList.component',
  () => ({
    UserTeamSelectableList: ({
      onUpdate,
    }: {
      onUpdate: (items: unknown[]) => void;
    }) => (
      <>
        {['team', 'user'].map((type) => (
          <button
            key={type}
            onClick={() =>
              onUpdate([{ id: 'subject', type, name: 'Analyst' }])
            }>
            {type}
          </button>
        ))}
      </>
    ),
  })
);

describe('role assignment', () => {
  beforeEach(() => jest.clearAllMocks());

  it.each(['user', 'team'])(
    'adds a role to the %s without removing existing grants',
    async (type) => {
      const ref = { id: 'existing', type: 'role' };
      (getUserById as jest.Mock).mockResolvedValue({
        id: 'subject',
        roles: [ref],
      });
      (getTeamByName as jest.Mock).mockResolvedValue({
        id: 'subject',
        defaultRoles: [ref],
      });
      const refresh = jest.fn();
      render(
        <RoleAssignment
          role={{ id: 'role', name: 'Reader' }}
          onAssigned={refresh}
        />
      );
      fireEvent.click(screen.getByText(type));
      fireEvent.click(screen.getByText('label.assign-entity'));
      await waitFor(() => expect(refresh).toHaveBeenCalledTimes(1));

      expect(
        type === 'team' ? patchTeamDetail : updateUserDetail
      ).toHaveBeenCalledWith('subject', [
        {
          op: 'add',
          path: type === 'team' ? '/defaultRoles/1' : '/roles/1',
          value: { id: 'role', type: 'role' },
        },
      ]);
    }
  );

  it('retains the selection on failure and ignores duplicate grants on retry', async () => {
    (getUserById as jest.Mock)
      .mockResolvedValueOnce({ id: 'subject', roles: [] })
      .mockResolvedValueOnce({
        id: 'subject',
        roles: [{ id: 'role', type: 'role' }],
      });
    (updateUserDetail as jest.Mock).mockRejectedValueOnce(new Error('failed'));
    const refresh = jest.fn();
    render(
      <RoleAssignment
        role={{ id: 'role', name: 'Reader' }}
        onAssigned={refresh}
      />
    );
    fireEvent.click(screen.getByText('user'));
    fireEvent.click(screen.getByText('label.assign-entity'));
    await waitFor(() => expect(updateUserDetail).toHaveBeenCalledTimes(1));

    expect(refresh).not.toHaveBeenCalled();

    fireEvent.click(screen.getByText('label.assign-entity'));
    await waitFor(() => expect(refresh).toHaveBeenCalledTimes(1));

    expect(updateUserDetail).toHaveBeenCalledTimes(1);
  });
});
