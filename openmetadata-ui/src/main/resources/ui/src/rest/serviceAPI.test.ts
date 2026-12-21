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

import { ServiceCategory } from '../enums/service.enum';
import APIClient from './axiosClient';
import { addServiceFollower, removeServiceFollower } from './serviceAPI';

jest.mock('./axiosClient', () => ({
  __esModule: true,
  default: {
    put: jest.fn(),
    delete: jest.fn(),
  },
}));

jest.mock('./searchAPI', () => ({
  searchQuery: jest.fn(),
}));

const mockPut = APIClient.put as jest.Mock;
const mockDelete = APIClient.delete as jest.Mock;

describe('service followers', () => {
  beforeEach(() => jest.clearAllMocks());

  it('follows a service through its own category', async () => {
    const data = { changeDescription: { fieldsAdded: [] } };
    mockPut.mockResolvedValue({ data });

    const result = await addServiceFollower(
      'svc-1',
      'user-1',
      ServiceCategory.DASHBOARD_SERVICES
    );

    expect(mockPut).toHaveBeenCalledWith(
      '/services/dashboardServices/svc-1/followers',
      'user-1',
      expect.anything()
    );
    expect(result).toBe(data);
  });

  it('unfollows a service through its own category', async () => {
    const data = { changeDescription: { fieldsDeleted: [] } };
    mockDelete.mockResolvedValue({ data });

    const result = await removeServiceFollower(
      'svc-1',
      'user-1',
      ServiceCategory.PIPELINE_SERVICES
    );

    expect(mockDelete).toHaveBeenCalledWith(
      '/services/pipelineServices/svc-1/followers/user-1',
      expect.anything()
    );
    expect(result).toBe(data);
  });
});
