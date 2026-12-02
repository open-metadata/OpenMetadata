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
/**
 * A domain-scoped user (a `hasDomain()` rule on `databaseService`) gets a conditional answer from
 * the resource-level permission check, because there is no service yet to evaluate the condition
 * on. The Services list must open for them and show what the list API returns, while the Add
 * button stays hidden (OpenMetadata#31783,
 * ADR:2026-12-02-resource-level-view-checks-read-conditional-access-as-allowed).
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import { ResourceEntity } from '../../enums/permissions.enum';
import { Access } from '../../generated/entity/policies/accessControl/resourcePermission';
import { Operation } from '../../generated/entity/policies/policy';
import { makeDatabaseService } from '../../test/browser/fixtures/services';
import { ADMIN_USER } from '../../test/browser/fixtures/user';
import { allowAll, worker } from '../../test/browser/msw';
import { renderApp } from '../../test/browser/renderWithApp';
import { scaled, suiteTimeout } from '../../test/browser/timeouts';

const DOMAIN_USER = {
  ...ADMIN_USER,
  name: 'domain_user',
  fullyQualifiedName: 'domain_user',
  isAdmin: false,
};

const SERVICE = makeDatabaseService();

const withAccess = (resource: string, access: Access) => ({
  resource,
  permissions: Object.values(Operation).map((operation) => ({
    operation,
    access,
  })),
});

/** Every resource allowed except `databaseService`, which answers `access` for every operation. */
const serveDatabaseServiceAccess = (access: Access) => {
  const permissionOf = (resource: string) =>
    resource === ResourceEntity.DATABASE_SERVICE
      ? withAccess(resource, access)
      : allowAll(resource);

  worker.use(
    http.get('/api/v1/permissions', () =>
      HttpResponse.json({
        data: Object.values(ResourceEntity).map(permissionOf),
      })
    ),
    http.get('/api/v1/permissions/:resource', ({ params }) =>
      HttpResponse.json(permissionOf(String(params.resource)))
    )
  );
};

/** The list the backend returns: only the services the caller can read. */
const serveDatabaseServices = () => {
  const requests: URL[] = [];
  worker.use(
    http.get('/api/v1/services/databaseServices', ({ request }) => {
      requests.push(new URL(request.url));

      return HttpResponse.json({ data: [SERVICE], paging: { total: 1 } });
    })
  );

  return requests;
};

describe(
  'Settings → Services → Databases for a domain-scoped user',
  suiteTimeout(120_000),
  () => {
    test.each([Access.ConditionalAllow, Access.ConditionalDeny])(
      'lists the services the backend returns, without Add, when access is %s',
      async (access) => {
        serveDatabaseServiceAccess(access);
        const requests = serveDatabaseServices();

        await renderApp('/settings/services/databases', DOMAIN_USER);

        await expect
          .element(page.getByTestId(`service-name-${SERVICE.name}`), {
            timeout: scaled(60_000),
          })
          .toBeVisible();

        expect(requests.length).toBeGreaterThan(0);
        await expect
          .element(page.getByTestId('permission-error-placeholder'))
          .not.toBeInTheDocument();
        await expect
          .element(page.getByTestId('add-service-button'))
          .not.toBeInTheDocument();
      }
    );

    test('shows the permission placeholder and skips the list when access is notAllow', async () => {
      serveDatabaseServiceAccess(Access.NotAllow);
      const requests = serveDatabaseServices();

      await renderApp('/settings/services/databases', DOMAIN_USER);

      await expect
        .element(page.getByTestId('permission-error-placeholder'), {
          timeout: scaled(60_000),
        })
        .toBeVisible();

      expect(requests).toHaveLength(0);
    });

    // A conditional answer only filters the list when the backend can honour the condition at list
    // time (e.g. hasDomain()). For a condition it cannot evaluate without an entity (isOwner(),
    // matchTeam(), …) the list call is 403, even though the resource-level check said "conditional".
    // The page opens, the list is attempted, and the 403 must flip it to the permission placeholder
    // rather than a broken/empty page.
    test('shows the permission placeholder when the list call is forbidden', async () => {
      serveDatabaseServiceAccess(Access.ConditionalAllow);
      const requests: URL[] = [];
      worker.use(
        http.get('/api/v1/services/databaseServices', ({ request }) => {
          requests.push(new URL(request.url));

          return HttpResponse.json(
            { message: 'Principal does not have permission' },
            { status: 403 }
          );
        })
      );

      await renderApp('/settings/services/databases', DOMAIN_USER);

      await expect
        .element(page.getByTestId('permission-error-placeholder'), {
          timeout: scaled(60_000),
        })
        .toBeVisible();

      expect(requests.length).toBeGreaterThan(0);
      await expect
        .element(page.getByTestId(`service-name-${SERVICE.name}`))
        .not.toBeInTheDocument();
    });
  }
);
