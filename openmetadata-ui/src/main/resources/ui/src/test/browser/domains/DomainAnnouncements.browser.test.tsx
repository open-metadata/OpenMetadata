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
 * An announcement on a domain and on a data product: created from the manage
 * menu, shown on the header after a reload, edited, then deleted, with the
 * same steps the data-asset pages run (`announcementLifecycle`).
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page } from 'vitest/browser';
import { DataProduct } from '../../../generated/entity/domains/dataProduct';
import { Domain } from '../../../generated/entity/domains/domain';
import {
  announcementLifecycle,
  EntityLike,
} from '../entity-matrix/entityMatrix';
import { serveAnnouncements } from '../fixtures/announcements';
import { DATA_PRODUCTS, DOMAINS } from '../fixtures/domains';
import { EntityServer, serveEntity } from '../fixtures/entityPage';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const mount = async (url: string, entity: Domain | DataProduct) => {
  await renderApp(url);

  await expect
    .element(page.getByTestId('entity-header-name'), {
      timeout: scaled(60_000),
    })
    .toHaveTextContent(entity.name);

  await networkIdle();
};

describe('Domain and data product announcements', suiteTimeout(240_000), () => {
  test.each([
    [
      'domain',
      'domains',
      DOMAINS[0],
      `/domain/${DOMAINS[0].fullyQualifiedName}`,
    ],
    [
      'data product',
      'dataProducts',
      DATA_PRODUCTS[0],
      `/dataProduct/${DATA_PRODUCTS[0].fullyQualifiedName}`,
    ],
  ] as const)(
    'a %s announcement is created, shown, edited and deleted',
    async (_, endpoint, entity, url) => {
      const server = serveEntity(endpoint, entity);
      const announcements = serveAnnouncements();
      // Tab counts and a data product's ports: none.
      worker.use(
        http.get('/api/v1/search/query', () =>
          HttpResponse.json({ hits: { total: { value: 0 }, hits: [] } })
        ),
        http.get('/api/v1/dataProducts/name/:fqn/portsView', () =>
          HttpResponse.json({
            entity: { id: entity.id, type: 'dataProduct' },
            inputPorts: { data: [], paging: { total: 0 } },
            outputPorts: { data: [], paging: { total: 0 } },
          })
        )
      );
      await mount(url, entity);

      await announcementLifecycle(
        {
          server: server as unknown as EntityServer<EntityLike>,
          child: undefined,
          reload: async () => {
            await cleanup();
            await mount(url, entity);
          },
        },
        announcements
      );
    }
  );
});
