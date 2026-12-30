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
import { screen, waitFor } from '@testing-library/react';
import { searchRoles } from '../../../../rest/rolesAPIV1';
import { renderWithQueryClient } from '../../../../test/unit/test-utils';
import RoleNameSelect from './RoleNameSelect';

jest.mock('../../../../rest/rolesAPIV1', () => ({
  searchRoles: jest.fn(),
}));

jest.mock('../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

const mockSearchRoles = searchRoles as jest.Mock;

describe('RoleNameSelect', () => {
  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('labels a preselected role with its display name once the roles load', async () => {
    mockSearchRoles.mockResolvedValue([
      { name: 'DataSteward', displayName: 'Data Steward' },
    ]);
    renderWithQueryClient(
      <RoleNameSelect
        aria-label="Roles"
        value={['DataSteward']}
        onChange={jest.fn()}
      />
    );

    await waitFor(() =>
      expect(
        screen.getByTestId('autocomplete-selected-item')
      ).toHaveTextContent('Data Steward')
    );
  });
});
