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
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { Access } from '../../../generated/entity/policies/accessControl/resourcePermission';
import { Operation } from '../../../generated/entity/policies/policy';
import { Role } from '../../../generated/entity/teams/role';
import { many, named } from '../../../test/browser/fixtures/entities';
import { ADMIN_USER } from '../../../test/browser/fixtures/user';
import { allowAll, worker } from '../../../test/browser/msw';
import { describePaginatedList } from '../../../test/browser/paginationContract';
import { renderApp } from '../../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../../test/browser/timeouts';

const roles: Role[] = many(40, (i) => ({ ...named('role', i), policies: [] }));

describePaginatedList({
  name: 'Settings › Roles',
  route: '/settings/access/roles',
  listPath: '/api/v1/roles',
  items: roles,
  itemLabel: (r) => r.displayName ?? r.name,
});

// A conditional ViewAll on `role` (e.g. the Owner rule's isOwner()) opens this page via the route
// guard, but `GET /roles` cannot honour that condition at list time and returns 403. The page must
// then show the permission placeholder, not the misleading "create a role" empty state.
describe(
  'Settings › Roles for a conditional-grant user',
  suiteTimeout(120_000),
  () => {
    test('shows the permission placeholder when the roles list is forbidden', async () => {
      worker.use(
        http.get('/api/v1/permissions', () =>
          HttpResponse.json({
            data: Object.values(ResourceEntity).map((resource) =>
              resource === ResourceEntity.ROLE
                ? {
                    resource,
                    permissions: Object.values(Operation).map((operation) => ({
                      operation,
                      access: Access.ConditionalAllow,
                    })),
                  }
                : allowAll(resource)
            ),
          })
        ),
        http.get('/api/v1/roles', () =>
          HttpResponse.json(
            { message: 'Principal does not have permission' },
            { status: 403 }
          )
        )
      );

      await renderApp('/settings/access/roles', {
        ...ADMIN_USER,
        name: 'domain_user',
        fullyQualifiedName: 'domain_user',
        isAdmin: false,
      });

      await expect
        .element(page.getByTestId('permission-error-placeholder'), {
          timeout: scaled(60_000),
        })
        .toBeVisible();
    });
  }
);
