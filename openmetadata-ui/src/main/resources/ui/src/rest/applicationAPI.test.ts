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
import { getAiAutomationsByService } from './applicationAPI';
import APIClient from './axiosClient';

jest.mock('./axiosClient', () => ({
  __esModule: true,
  default: { get: jest.fn() },
}));

describe('getAiAutomationsByService', () => {
  beforeEach(() => jest.clearAllMocks());

  it('follows the after cursor past the endpoint default page and returns every automation', async () => {
    (APIClient.get as jest.Mock)
      .mockResolvedValueOnce({
        data: { data: [{ id: 'a1' }], paging: { after: 'c1', total: 2 } },
      })
      .mockResolvedValueOnce({
        data: { data: [{ id: 'a2' }], paging: { total: 2 } },
      });

    const result = await getAiAutomationsByService('svc', 'databaseService');

    expect(result).toEqual({ data: [{ id: 'a1' }, { id: 'a2' }] });
    expect(APIClient.get).toHaveBeenCalledTimes(2);
    expect(APIClient.get).toHaveBeenNthCalledWith(1, '/ai/automations', {
      params: expect.objectContaining({
        service: 'svc',
        serviceType: 'databaseService',
        limit: 100,
        after: undefined,
      }),
    });
    expect(APIClient.get).toHaveBeenNthCalledWith(2, '/ai/automations', {
      params: expect.objectContaining({ after: 'c1', limit: 100 }),
    });
  });
});
