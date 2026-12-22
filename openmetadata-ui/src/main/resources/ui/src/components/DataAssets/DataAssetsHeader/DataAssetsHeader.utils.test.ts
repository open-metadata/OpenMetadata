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
import { EntityStatus } from '../../../generated/entity/data/glossaryTerm';
import { NO_LIFECYCLE_REQUESTS } from '../../../hooks/useLifecycleRequests';
import { MOCK_TABLE } from '../../../mocks/TableData.mock';
import {
  lifecycleRequestsOrNone,
  lifecycleStatusOf,
  listOrEmpty,
} from './DataAssetsHeader.utils';

describe('DataAssetsHeader utils', () => {
  it('reads the lifecycle status of an asset that carries one', () => {
    expect(
      lifecycleStatusOf({
        ...MOCK_TABLE,
        entityStatus: EntityStatus.Deprecated,
      })
    ).toBe(EntityStatus.Deprecated);
  });

  it('reads no lifecycle status from an asset without one', () => {
    expect('entityStatus' in MOCK_TABLE).toBe(false);
    expect(lifecycleStatusOf(MOCK_TABLE)).toBeUndefined();
  });

  it('offers no lifecycle requests when the header is given none', () => {
    const requests = { stages: [], request: jest.fn() };

    expect(lifecycleRequestsOrNone(requests)).toBe(requests);
    expect(lifecycleRequestsOrNone()).toBe(NO_LIFECYCLE_REQUESTS);
  });

  it('treats missing menu items as an empty list', () => {
    expect(listOrEmpty(['a'])).toEqual(['a']);
    expect(listOrEmpty()).toEqual([]);
  });
});
