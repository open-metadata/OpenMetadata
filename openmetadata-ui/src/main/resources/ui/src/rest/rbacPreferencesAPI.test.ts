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
import axiosClient from './axiosClient';
import { getRbacPreferences, setPolicyEnforcement } from './rbacPreferencesAPI';

jest.mock('./axiosClient');

describe('rbacPreferencesAPI', () => {
  const mockClient = axiosClient as jest.Mocked<typeof axiosClient>;

  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('reads the preferences', async () => {
    const preferences = {
      policyEnforcement: { search: { enabled: true } },
    };
    mockClient.get.mockResolvedValue({ data: preferences });

    await expect(getRbacPreferences()).resolves.toEqual(preferences);
    expect(mockClient.get).toHaveBeenCalledWith('/rbac/preferences');
  });

  it('patches only the toggle of the given surface', async () => {
    mockClient.patch.mockResolvedValue({ data: {} });

    await setPolicyEnforcement('listApis', true);

    expect(mockClient.put).not.toHaveBeenCalled();
    expect(mockClient.patch).toHaveBeenCalledWith(
      '/rbac/preferences',
      [
        {
          op: 'replace',
          path: '/policyEnforcement/listApis/enabled',
          value: true,
        },
      ],
      { headers: { 'Content-Type': 'application/json-patch+json' } }
    );
  });
});
