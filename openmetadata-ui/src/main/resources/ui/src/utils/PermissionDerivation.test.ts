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

import { OperationPermission } from '../context/PermissionProvider/PermissionProvider.interface';
import { Operation } from '../generated/entity/policies/policy';
import { getDerivedPermissionFlags } from './PermissionDerivation';

const perms = (
  overrides: Partial<Record<Operation, boolean>>
): OperationPermission => ({ ...overrides } as OperationPermission);

describe('getDerivedPermissionFlags', () => {
  it.each([
    ['canCreateProperty', Operation.CreateProperty],
    ['canEditProperty', Operation.EditProperty],
    ['canDeleteProperty', Operation.DeleteProperty],
    ['canEditPropertyValues', Operation.EditPropertyValues],
  ] as const)(
    '%s follows its own operation, falling back to EditAll',
    (flag, operation) => {
      expect(
        getDerivedPermissionFlags(perms({ [operation]: true }))[flag]
      ).toBe(true);
      expect(
        getDerivedPermissionFlags(perms({ [Operation.EditAll]: true }))[flag]
      ).toBe(true);
      expect(
        getDerivedPermissionFlags(
          perms({ [operation]: false, [Operation.EditAll]: true })
        )[flag]
      ).toBe(false);
      expect(
        getDerivedPermissionFlags(perms({ [operation]: true }), true)[flag]
      ).toBe(false);
      expect(
        getDerivedPermissionFlags(perms({ [operation]: true })).canEditTags
      ).toBe(false);
    }
  );

  it.each([
    ['canComment', Operation.Comment],
    ['canSuggest', Operation.Suggest],
  ] as const)(
    '%s follows its own operation, falling back to CollaborateAll and to no other group',
    (flag, operation) => {
      const all = { [Operation.CollaborateAll]: true };

      expect(
        getDerivedPermissionFlags(perms({ [operation]: true }))[flag]
      ).toBe(true);
      expect(getDerivedPermissionFlags(perms(all))[flag]).toBe(true);
      expect(getDerivedPermissionFlags(perms(all)).can(operation)).toBe(true);
      expect(
        getDerivedPermissionFlags(perms({ ...all, [operation]: false }))[flag]
      ).toBe(false);
      expect(getDerivedPermissionFlags(perms(all), true)[flag]).toBe(false);
      expect(
        getDerivedPermissionFlags(
          perms({ [Operation.EditAll]: true, [Operation.ViewAll]: true })
        )[flag]
      ).toBe(false);
    }
  );

  it('a role with only EditPropertyValues fills values but declares nothing', () => {
    const flags = getDerivedPermissionFlags(
      perms({ [Operation.EditPropertyValues]: true })
    );

    expect(flags.canEditPropertyValues).toBe(true);
    expect(flags.canCreateProperty).toBe(false);
    expect(flags.canEditProperty).toBe(false);
    expect(flags.canDeleteProperty).toBe(false);
  });

  it('field-level edit permission wins over EditAll (prioritization)', () => {
    const flags = getDerivedPermissionFlags(
      perms({ [Operation.EditTags]: false, [Operation.EditAll]: true })
    );

    expect(flags.canEditTags).toBe(false); // explicit field denial beats EditAll
    expect(flags.canEditDescription).toBe(true); // absent field falls back to EditAll
  });

  it('EditAll=false with no field grants denies everything editable', () => {
    const flags = getDerivedPermissionFlags(
      perms({ [Operation.EditAll]: false })
    );

    expect(flags.canEditTags).toBe(false);
    expect(flags.canEditAll).toBe(false);
  });

  it('canEditDomains follows EditDomains, falling back to EditAll (matches server subsumption)', () => {
    // EditDomains granted on its own is enough — no EditAll needed.
    expect(
      getDerivedPermissionFlags(perms({ [Operation.EditDomains]: true }))
        .canEditDomains
    ).toBe(true);

    // Absent EditDomains falls back to EditAll, exactly as the server's EditAll
    // subsumes every Edit* operation.
    expect(
      getDerivedPermissionFlags(perms({ [Operation.EditAll]: true }))
        .canEditDomains
    ).toBe(true);

    // Explicit EditDomains denial beats EditAll — lets a policy grant EditAll
    // yet withhold domain reassignment.
    expect(
      getDerivedPermissionFlags(
        perms({ [Operation.EditDomains]: false, [Operation.EditAll]: true })
      ).canEditDomains
    ).toBe(false);
  });

  it('fails closed when the permission entry is missing', () => {
    const flags = getDerivedPermissionFlags(undefined);

    expect(flags.hasViewAccess).toBe(false);
    expect(flags.canViewUsage).toBe(false);
    expect(flags.canEditAll).toBe(false);
    expect(flags.can(Operation.EditTags)).toBe(false);
  });

  it('deleted=true switches off every edit flag but not view or delete', () => {
    const flags = getDerivedPermissionFlags(
      perms({
        [Operation.EditAll]: true,
        [Operation.Delete]: true,
        [Operation.ViewAll]: true,
      }),
      true
    );

    expect(flags.canEditTags).toBe(false);
    expect(flags.canEditAll).toBe(false);
    expect(flags.canDelete).toBe(true); // restore/hard-delete still offered
    expect(flags.canViewSampleData).toBe(true);
  });

  it('view flags prioritize field over ViewAll', () => {
    const flags = getDerivedPermissionFlags(
      perms({ [Operation.ViewSampleData]: false, [Operation.ViewAll]: true })
    );

    expect(flags.canViewSampleData).toBe(false);
    expect(flags.canViewQueries).toBe(true);
  });

  it('canViewBasic is prioritized like the other view flags, not a raw read', () => {
    // ViewBasic key absent, ViewAll true: falls back to ViewAll, page-access
    // gates driven by canViewBasic must still render the page.
    expect(
      getDerivedPermissionFlags(perms({ [Operation.ViewAll]: true }))
        .canViewBasic
    ).toBe(true);

    // ViewBasic explicitly denied beats ViewAll — an explicit field-level
    // deny is not overridden by a broader grant.
    expect(
      getDerivedPermissionFlags(
        perms({ [Operation.ViewBasic]: false, [Operation.ViewAll]: true })
      ).canViewBasic
    ).toBe(false);
  });

  it('flags are real booleans even when no keys exist (never undefined)', () => {
    const flags = getDerivedPermissionFlags(perms({}));

    expect(flags.canEditTags).toBe(false); // not undefined
    expect(flags.canViewSampleData).toBe(false);
  });

  it('hasViewAccess is ViewBasic OR ViewAll', () => {
    expect(
      getDerivedPermissionFlags(perms({ [Operation.ViewBasic]: true }))
        .hasViewAccess
    ).toBe(true);
    expect(getDerivedPermissionFlags(perms({})).hasViewAccess).toBeFalsy();
  });

  it('can() escape hatch applies edit prioritization for Edit* and view for View*', () => {
    const flags = getDerivedPermissionFlags(
      perms({ [Operation.EditAll]: true })
    );

    expect(flags.can(Operation.EditUsers)).toBe(true); // falls back to EditAll
    expect(flags.can(Operation.Trigger)).toBeFalsy(); // non-edit op: direct lookup only
  });

  it('can() respects deleted for edit operations', () => {
    const flags = getDerivedPermissionFlags(
      perms({ [Operation.EditAll]: true }),
      true
    );

    expect(flags.can(Operation.EditUsers)).toBe(false);
  });
});
