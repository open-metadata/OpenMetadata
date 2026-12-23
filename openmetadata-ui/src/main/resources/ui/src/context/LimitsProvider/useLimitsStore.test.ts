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

import { getLimitByResource } from '../../rest/limitsAPI';
import { LimitConfig, ResourceLimit, useLimitStore } from './useLimitsStore';

jest.mock('../../rest/limitsAPI');

const mockGetLimitByResource = getLimitByResource as jest.MockedFunction<
  typeof getLimitByResource
>;

const getConfig = (enable: boolean): LimitConfig => ({
  enable,
  limits: {
    config: {
      version: 'test',
      plan: 'FREE',
      installationType: 'test',
      deployment: 'test',
      companyName: 'test',
      domain: 'test',
      instances: 1,
      featureLimits: [],
    },
  },
});

const userStatus: ResourceLimit['featureLimitStatuses'][number] = {
  name: 'user',
  limitReached: false,
  currentCount: 1,
  configuredLimit: {
    name: 'user',
    limits: { softLimit: 10, hardLimit: 20 },
  },
};

describe('useLimitStore.getResourceLimit', () => {
  beforeEach(() => {
    useLimitStore.setState({
      config: null,
      resourceLimit: {},
      bannerDetails: null,
    });
    mockGetLimitByResource.mockReset();
  });

  it('returns a disabled limit without a request when limits are off', async () => {
    useLimitStore.setState({ config: getConfig(false) });

    const result = await useLimitStore.getState().getResourceLimit('user');

    expect(result.currentCount).toBe(-1);
    expect(mockGetLimitByResource).not.toHaveBeenCalled();
  });

  it.each([
    ['an empty body', ''],
    ['a body without statuses', {}],
    ['an empty status list', { featureLimitStatuses: [] }],
  ])(
    'treats %s as disabled while the config is not loaded yet',
    async (_, response) => {
      mockGetLimitByResource.mockResolvedValue(response as ResourceLimit);

      const result = await useLimitStore.getState().getResourceLimit('user');

      expect(result.currentCount).toBe(-1);
      expect(useLimitStore.getState().resourceLimit).toEqual({});
      expect(useLimitStore.getState().bannerDetails).toBeNull();
    }
  );

  it('caches the first status of a populated response', async () => {
    useLimitStore.setState({ config: getConfig(true) });
    mockGetLimitByResource.mockResolvedValue({
      featureLimitStatuses: [userStatus],
    });

    const result = await useLimitStore.getState().getResourceLimit('user');

    expect(result).toEqual(userStatus);
    expect(useLimitStore.getState().resourceLimit).toEqual({
      user: userStatus,
    });
  });
});
