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
import { Operation } from '../generated/entity/policies/policy';
import {
  getPrioritizedEditPermission,
  getPrioritizedViewPermission,
} from './PermissionsUtils';

describe('PermissionsUtils', () => {
  it('fails closed when the permission entry is missing', () => {
    expect(getPrioritizedViewPermission(undefined, Operation.ViewUsage)).toBe(
      false
    );
    expect(getPrioritizedEditPermission(undefined, Operation.EditTags)).toBe(
      false
    );
  });
});
