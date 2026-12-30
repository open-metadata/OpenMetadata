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
import { waitFor } from '@testing-library/react';
import { renderWithQueryClient } from '../test/unit/test-utils';
import { showErrorToast } from '../utils/ToastUtils';
import { useRoleSearch } from './useRoleSearch';

const mockSearchRoles = jest.fn();

jest.mock('../rest/rolesAPIV1', () => ({
  searchRoles: (...args: unknown[]) => mockSearchRoles(...args),
}));

jest.mock('../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

const RolePicker = () => {
  useRoleSearch(true);

  return null;
};

describe('useRoleSearch', () => {
  it('reports a failed search once, however many pickers read it', async () => {
    const error = new Error('Network error');
    mockSearchRoles.mockRejectedValue(error);

    renderWithQueryClient(
      <>
        <RolePicker />
        <RolePicker />
      </>
    );

    await waitFor(() =>
      expect(showErrorToast).toHaveBeenCalledWith(error, expect.any(String))
    );

    expect(showErrorToast).toHaveBeenCalledTimes(1);
    expect(mockSearchRoles).toHaveBeenCalledWith('', 50);
  });
});
