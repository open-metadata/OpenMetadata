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
import { EmptyAssigneeStrategy } from '../../../../generated/governance/workflows/elements/nodes/userTask/userApprovalTask';
import {
  keepsDeprecatedCascade,
  readEmptyAssigneeStrategy,
} from './UserApprovalForm.utils';

describe('readEmptyAssigneeStrategy', () => {
  it.each([
    [{}, EmptyAssigneeStrategy.None],
    [
      { emptyAssigneeStrategy: EmptyAssigneeStrategy.Wait },
      EmptyAssigneeStrategy.Wait,
    ],
    [
      {
        cascadeOwners: true,
        emptyAssigneeStrategy: EmptyAssigneeStrategy.AssignAdmins,
      },
      EmptyAssigneeStrategy.ServiceAndDomainOwners,
    ],
    [
      {
        cascadeOwners: true,
        emptyAssigneeStrategy: EmptyAssigneeStrategy.None,
      },
      EmptyAssigneeStrategy.None,
    ],
  ])('reads %j as %s', (stored, expected) => {
    expect(readEmptyAssigneeStrategy(stored)).toBe(expected);
  });
});

describe('keepsDeprecatedCascade', () => {
  it('keeps the flag paired with another strategy saved unchanged', () => {
    expect(
      keepsDeprecatedCascade(
        {
          cascadeOwners: true,
          emptyAssigneeStrategy: EmptyAssigneeStrategy.None,
        },
        EmptyAssigneeStrategy.None
      )
    ).toBe(true);
  });

  it('drops the flag when another strategy is picked', () => {
    expect(
      keepsDeprecatedCascade(
        {
          cascadeOwners: true,
          emptyAssigneeStrategy: EmptyAssigneeStrategy.None,
        },
        EmptyAssigneeStrategy.AssignAdmins
      )
    ).toBe(false);
  });

  it('drops the flag the service and domain owner strategy replaces', () => {
    expect(
      keepsDeprecatedCascade(
        {
          cascadeOwners: true,
          emptyAssigneeStrategy: EmptyAssigneeStrategy.AssignAdmins,
        },
        EmptyAssigneeStrategy.ServiceAndDomainOwners
      )
    ).toBe(false);
  });

  it('has no flag to keep when none is stored', () => {
    expect(
      keepsDeprecatedCascade(
        { emptyAssigneeStrategy: EmptyAssigneeStrategy.None },
        EmptyAssigneeStrategy.None
      )
    ).toBe(false);
  });
});
