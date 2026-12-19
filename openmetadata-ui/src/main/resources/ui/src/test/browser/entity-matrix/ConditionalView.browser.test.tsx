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
 * The page half of playwright/e2e/Flow/ConditionalPermissions.spec.ts: a user
 * whose only view rule is conditional opens the entity the condition holds for,
 * with its children, and finds the other one closed. The server evaluates the
 * condition per entity and answers `allow` or `notAllow`; the resource-level
 * answer stays `conditionalAllow`, which the page must not treat as a grant.
 * Ownership stands in for every condition here: a tag condition reaches the
 * page the same way. Which entities a conditional allow opens on a real
 * server stays with the Playwright spec.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Operation } from '../../../generated/entity/policies/policy';
import { uid } from '../fixtures/entities';
import { serveEntity } from '../fixtures/entityPage';
import { DATA_CONSUMER, Persona, servePersona } from '../fixtures/personas';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  entityConfig,
  EntityLike,
  mountEntityPage,
  PageConfig,
  servePickers,
} from './entityMatrix';
import { serviceConfigOf, ServiceLabel } from './serviceEntity.contract';

/** A user whose only role allows ViewAll on what it owns (`isOwner()`). */
const VIEW_IF_OWNER: Persona = {
  user: DATA_CONSUMER.user,
  allowed: [],
  ifOwner: [Operation.ViewAll],
};

const OWNED = [{ id: VIEW_IF_OWNER.user.id, type: 'user' }];

interface Case {
  label: string;
  config: PageConfig;
  /** The list request the page's children tab makes, and the child's name. */
  children: string;
  child: string;
  /** The tab that lists the children, when the page does not open on it. */
  childrenTab?: string;
}

/** A service page and the list its children tab (the page's second tab) loads. */
const service = (label: ServiceLabel, children: string): Case => ({
  label,
  config: serviceConfigOf(label),
  children: `/api/v1/${children}`,
  child: `pw_child_of_${label}`,
});

// The asset pages ConditionalPermissions.spec.ts opens.
const CASES: Case[] = [
  service('ApiService', 'apiCollections'),
  service('StorageService', 'containers'),
  service('DashboardService', 'dashboards'),
  service('MlmodelService', 'mlmodels'),
  service('PipelineService', 'pipelines'),
  service('SearchIndexService', 'searchIndexes'),
  service('DatabaseService', 'databases'),
  service('MessagingService', 'topics'),
  service('Database', 'databaseSchemas'),
  service('DatabaseSchema', 'tables'),
  {
    label: 'Container',
    config: entityConfig('Container'),
    children: '/api/v1/containers/name/:fqn/children',
    child: 'pw_child_of_Container',
    childrenTab: 'children',
  },
];

/** The case's page config, with one child in its children list. */
const withOneChild = (
  { config, children, child }: Case,
  owners: typeof OWNED | [] = []
): PageConfig => ({
  ...config,
  make: () => ({ ...config.make(), owners } as EntityLike),
  serveExtras: (server) => {
    const served = config.serveExtras(server);
    worker.use(
      http.get(children, () =>
        HttpResponse.json({
          data: [
            {
              id: uid('a7100001', 1),
              name: child,
              displayName: `${child} display`,
              fullyQualifiedName: child,
            },
          ],
          paging: { total: 1 },
        })
      )
    );

    return served;
  },
});

/** Mounts `config` without waiting for its header, which a closed page lacks. */
const mountClosed = async (config: PageConfig) => {
  servePickers();
  const server = serveEntity(config.endpoint, config.make(), {
    ...VIEW_IF_OWNER.user,
    type: 'user',
  });
  servePersona(VIEW_IF_OWNER, () => server.current());
  config.serveExtras(server);
  await renderApp(config.url, VIEW_IF_OWNER.user);
};

const placeholder = () => page.getByTestId('permission-error-placeholder');

describe('Conditional view permission', suiteTimeout(90_000), () => {
  describe.each(CASES)('a $label', (entry) => {
    test(
      'opens with its children when the user owns it',
      async () => {
        await mountEntityPage(withOneChild(entry, OWNED), VIEW_IF_OWNER);
        if (entry.childrenTab) {
          await userEvent.click(page.getByTestId(entry.childrenTab));
        }

        await expect
          .element(page.getByText(`${entry.child} display`, { exact: true }))
          .toBeVisible();
        await expect.element(placeholder()).not.toBeInTheDocument();
      },
      scaled(90_000)
    );

    test(
      'stays closed when the user does not own it',
      async () => {
        await mountClosed(withOneChild(entry));

        await expect
          .element(placeholder(), { timeout: scaled(60_000) })
          .toBeVisible();
        await expect
          .element(page.getByTestId('data-assets-header'))
          .not.toBeInTheDocument();
      },
      scaled(90_000)
    );
  });

  test(
    'a service the server refuses with a 403 stays closed',
    async () => {
      const owned = withOneChild(
        service('DatabaseService', 'databases'),
        OWNED
      );
      // Registered after the entity's own handlers, so the refusal wins.
      const config: PageConfig = {
        ...owned,
        serveExtras: (server) => {
          const served = owned.serveExtras(server);
          worker.use(
            http.get(`/api/v1/${owned.endpoint}/name/:fqn`, () =>
              HttpResponse.json(
                { code: 403, message: 'Forbidden' },
                { status: 403 }
              )
            )
          );

          return served;
        },
      };
      await mountClosed(config);

      await expect
        .element(placeholder(), { timeout: scaled(60_000) })
        .toBeVisible();
    },
    scaled(90_000)
  );
});
