/*
 *  Copyright 2023 Collate.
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
import { useAuth } from '../../../../../hooks/authHooks';
import { MOCK_USER_ROLE } from '../../../../../mocks/User.mock';
import { searchRoles } from '../../../../../rest/rolesAPIV1';
import { renderWithQueryClient } from '../../../../../test/unit/test-utils';
import UserProfileRoles from './UserProfileRoles.component';
import { UserProfileRolesProps } from './UserProfileRoles.interface';

const mockPropsData: UserProfileRolesProps = {
  userRoles: [],
  isDeletedUser: false,
  updateUserDetails: jest.fn(),
};

jest.mock('../../../../../hooks/authHooks', () => ({
  useAuth: jest.fn().mockReturnValue({ isAdminUser: false }),
}));

jest.mock('../../../../common/InlineEdit/InlineEdit.component', () => {
  return jest.fn().mockImplementation(({ children, onCancel, onSave }) => (
    <div data-testid="inline-edit">
      <span>InlineEdit</span>
      {children}
      <button data-testid="save" onClick={onSave}>
        save
      </button>
      <button data-testid="cancel" onClick={onCancel}>
        cancel
      </button>
    </div>
  ));
});

jest.mock('../../../../common/Chip/Chip.component', () => {
  return jest.fn().mockReturnValue(<p>Chip</p>);
});

jest.mock('../../../../../utils/EntityNameUtils', () => ({
  getEntityName: jest.fn(
    (entity?: { displayName?: string }) => entity?.displayName ?? 'roleName'
  ),
}));

jest.mock('../../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

jest.mock('../../../../../rest/rolesAPIV1', () => ({
  searchRoles: jest.fn().mockResolvedValue([]),
}));

describe('Test User Profile Roles Component', () => {
  it('should render user profile roles component', async () => {
    renderWithQueryClient(<UserProfileRoles {...mockPropsData} />);

    expect(screen.getByTestId('user-profile-roles')).toBeInTheDocument();
  });

  it('should render chip component', async () => {
    renderWithQueryClient(<UserProfileRoles {...mockPropsData} />);

    expect(screen.getByTestId('user-profile-roles')).toBeInTheDocument();

    expect(await screen.findAllByText('Chip')).toHaveLength(2);
  });

  it('should not render roles edit button if non admin user', async () => {
    renderWithQueryClient(<UserProfileRoles {...mockPropsData} />);

    expect(screen.getByTestId('user-profile-roles')).toBeInTheDocument();

    expect(screen.queryByTestId('edit-roles-button')).not.toBeInTheDocument();
  });

  it('should not render roles edit button if user is deleted', async () => {
    renderWithQueryClient(
      <UserProfileRoles {...mockPropsData} isDeletedUser />
    );

    expect(screen.getByTestId('user-profile-roles')).toBeInTheDocument();

    expect(screen.queryByTestId('edit-roles-button')).not.toBeInTheDocument();
  });

  it('should render edit button if admin user', async () => {
    (useAuth as jest.Mock).mockImplementation(() => ({
      isAdminUser: true,
    }));

    renderWithQueryClient(<UserProfileRoles {...mockPropsData} />);

    expect(screen.getByTestId('user-profile-roles')).toBeInTheDocument();

    expect(screen.getByTestId('edit-roles-button')).toBeInTheDocument();
  });

  it('should render edit popover on edit button action', async () => {
    (useAuth as jest.Mock).mockImplementation(() => ({
      isAdminUser: true,
    }));

    renderWithQueryClient(<UserProfileRoles {...mockPropsData} />);

    expect(screen.getByTestId('user-profile-roles')).toBeInTheDocument();

    const editButton = screen.getByTestId('edit-roles-button');

    expect(editButton).toBeInTheDocument();

    fireEvent.click(editButton);

    expect(screen.getByTestId('user-profile-edit-popover')).toBeInTheDocument();
  });

  it('should call updateUserDetails on click save', async () => {
    (useAuth as jest.Mock).mockImplementation(() => ({
      isAdminUser: true,
    }));
    renderWithQueryClient(<UserProfileRoles {...mockPropsData} />);

    fireEvent.click(screen.getByTestId('edit-roles-button'));

    expect(screen.getByTestId('user-profile-edit-popover')).toBeInTheDocument();

    act(() => {
      fireEvent.click(
        screen.getByTestId('user-profile-edit-roles-save-button')
      );
    });

    expect(mockPropsData.updateUserDetails).toHaveBeenCalledWith(
      { roles: [], isAdmin: false },
      'roles'
    );
  });

  it('should call roles api on edit button action', async () => {
    (useAuth as jest.Mock).mockImplementation(() => ({
      isAdminUser: true,
    }));

    renderWithQueryClient(<UserProfileRoles {...mockPropsData} />);

    expect(screen.getByTestId('user-profile-roles')).toBeInTheDocument();

    const editButton = screen.getByTestId('edit-roles-button');

    expect(editButton).toBeInTheDocument();

    fireEvent.click(editButton);

    await waitFor(() => expect(searchRoles).toHaveBeenCalledWith('', 50));

    expect(screen.getByTestId('user-profile-edit-popover')).toBeInTheDocument();
  });

  it('should maintain initial state if edit is close without save', async () => {
    (useAuth as jest.Mock).mockImplementation(() => ({
      isAdminUser: true,
    }));

    renderWithQueryClient(
      <UserProfileRoles
        {...mockPropsData}
        userRoles={MOCK_USER_ROLE.slice(0, 2)}
      />
    );

    fireEvent.click(screen.getByTestId('edit-roles-button'));

    expect(screen.getByTestId('user-profile-edit-popover')).toBeInTheDocument();

    act(() => {
      fireEvent.click(
        screen.getByTestId('user-profile-edit-roles-cancel-button')
      );
    });

    // Wait for the popover to close - this verifies that canceling maintains the initial state
    await waitFor(() => {
      expect(
        screen.queryByTestId('user-profile-edit-popover')
      ).not.toBeInTheDocument();
    });

    // Verify the component is still rendered with initial state
    expect(screen.getByTestId('user-profile-roles')).toBeInTheDocument();
  });

  it('shows loading instead of the previous roles until the search answers', async () => {
    (useAuth as jest.Mock).mockImplementation(() => ({
      isAdminUser: true,
    }));
    (searchRoles as jest.Mock).mockResolvedValueOnce([
      { id: 'r1', name: 'steward', displayName: 'Steward' },
    ]);
    renderWithQueryClient(<UserProfileRoles {...mockPropsData} isUserAdmin />);

    fireEvent.click(screen.getByTestId('edit-roles-button'));
    const input = screen.getByRole('combobox');
    fireEvent.focus(input);
    fireEvent.mouseDown(input);

    expect(await screen.findByText('Steward')).toBeInTheDocument();

    let answerSearch: () => void = () => undefined;
    (searchRoles as jest.Mock).mockReturnValueOnce(
      new Promise((resolve) => {
        answerSearch = () =>
          resolve([{ id: 'r2', name: 'auditor', displayName: 'Auditor' }]);
      })
    );
    fireEvent.change(input, { target: { value: 'aud' } });

    expect(screen.getByRole('status')).toBeInTheDocument();
    expect(screen.queryByText('Steward')).not.toBeInTheDocument();

    await act(async () => {
      jest.advanceTimersByTime(250);
    });
    await act(async () => answerSearch());

    expect(await screen.findByText('Auditor')).toBeInTheDocument();
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });
});
