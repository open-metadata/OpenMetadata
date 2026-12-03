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
 * A domain-scoped user (`ViewAll` on `databaseService` if `hasDomain()`) gets `conditionalAllow`
 * from `/permissions`, which the UI reads as not allowed. The Services page must not pre-gate on
 * that answer: it calls the list API and shows what the backend returns, or the permission
 * placeholder on a 403 (OpenMetadata#31783).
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

/** What `/permissions` answers for a `hasDomain()` grant: every databaseService operation is conditional. */
const serveConditionalDatabaseServiceAccess = () => {
  const permissionOf = (resource: string) =>
    resource === ResourceEntity.DATABASE_SERVICE
      ? {
          resource,
          permissions: Object.values(Operation).map((operation) => ({
            operation,
            access: Access.ConditionalAllow,
          })),
        }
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

const serveDatabaseServices = (response: () => Response) => {
  const requests: URL[] = [];
  worker.use(
    http.get('/api/v1/services/databaseServices', ({ request }) => {
      requests.push(new URL(request.url));

      return response();
    })
  );

  return requests;
};

describe(
  'Settings → Services → Databases for a domain-scoped user',
  suiteTimeout(120_000),
  () => {
    test('lists the services the backend returns, without the Add button', async () => {
      serveConditionalDatabaseServiceAccess();
      const requests = serveDatabaseServices(() =>
        HttpResponse.json({ data: [SERVICE], paging: { total: 1 } })
      );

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
    });

    test('shows the permission placeholder when the backend answers 403', async () => {
      serveConditionalDatabaseServiceAccess();
      const requests = serveDatabaseServices(() =>
        HttpResponse.json(
          { code: 403, message: 'Principal does not have permission' },
          { status: 403 }
        )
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
