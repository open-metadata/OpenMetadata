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
import APIClient from './axiosClient';
import { getDataProductMembershipRequests } from './changeRequestsAPI';

jest.mock('./axiosClient', () => ({ get: jest.fn() }));

describe('getDataProductMembershipRequests', () => {
  const mockGet = jest.mocked(APIClient.get);

  beforeEach(() => {
    jest.clearAllMocks();
  });

  it('fetches unresolved requests without sending a history cursor or page limit', async () => {
    const response = { data: [] };
    mockGet.mockResolvedValueOnce({ data: response });

    await expect(
      getDataProductMembershipRequests('product/test', {
        statusGroup: 'open',
      })
    ).resolves.toBe(response);

    expect(mockGet).toHaveBeenCalledWith(
      '/changeRequests/dataProduct/product%2Ftest',
      { params: { statusGroup: 'open' } }
    );
  });

  it('passes continuation to the history endpoint unchanged', async () => {
    const response = { data: [], after: null };
    mockGet.mockResolvedValueOnce({ data: response });

    await expect(
      getDataProductMembershipRequests('product/test', {
        statusGroup: 'history',
        after: 'opaque+cursor=',
        limit: 10,
      })
    ).resolves.toBe(response);

    expect(mockGet).toHaveBeenCalledWith(
      '/changeRequests/dataProduct/product%2Ftest/history',
      { params: { after: 'opaque+cursor=', limit: 10 } }
    );
  });
});
