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
 * playwright/e2e/Features/Permissions/ServiceEntityPermissions.spec.ts: a
 * user whose role allows, or denies, every entity operation opens a service's
 * details page and finds its edit controls open, or closed; and the AutoPilot
 * trigger shows only when the role grants Trigger on both the service and the
 * AutoPilot application. Real page, real permission-driven rendering; only the
 * network is mocked. Each persona mirrors the policy the spec created.
 */
import { afterEach, beforeEach, describe, expect, test } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import { AUTO_PILOT_APP_NAME } from '../../../constants/Applications.constant';
import { Operation } from '../../../generated/entity/policies/policy';
import {
  ALLOWED_EVERY_OPERATION,
  DATA_CONSUMER,
  DENIED_EVERY_OPERATION,
  Persona,
} from '../fixtures/personas';
import { worker } from '../msw';
import { networkIdle } from '../network';
import { scaled, suiteTimeout } from '../timeouts';
import { mountEntityPage, openPicker } from './entityMatrix';
import { serviceConfigOf, ServiceLabel } from './serviceEntity.contract';

/** The service types the spec runs on. */
const SERVICES: ServiceLabel[] = [
  'ApiService',
  'DashboardService',
  'DatabaseService',
  'MessagingService',
  'MlmodelService',
  'PipelineService',
  'SearchIndexService',
  'StorageService',
];

/** The services whose spec also checks the children list loads. */
const CHILDREN_LIST: Partial<Record<ServiceLabel, string>> = {
  DatabaseService: '/api/v1/databases',
  DashboardService: '/api/v1/dashboards',
};

/**
 * A denied database service keeps its manage menu for the actions no denied
 * operation guards; the rename and delete items still close.
 */
const MANAGE_MENU_WHEN_DENIED: Set<ServiceLabel> = new Set(['DatabaseService']);

const EFFECTS = [
  ['allowed', ALLOWED_EVERY_OPERATION],
  ['denied', DENIED_EVERY_OPERATION],
] as const;

/** A role with the spec's ViewAll rule plus the rule under test. */
const role = (rule: Partial<Persona>): Persona => ({
  user: DATA_CONSUMER.user,
  allowed: [Operation.ViewAll],
  ...rule,
});

/** Each Trigger policy the spec set up, and whether AutoPilot can be triggered. */
const TRIGGER_POLICIES: Array<[string, Persona, boolean]> = [
  [
    'Trigger allowed on every resource',
    role({ allowed: [Operation.ViewAll, Operation.Trigger] }),
    true,
  ],
  [
    'Trigger allowed on applications only',
    role({ allowedOn: { app: [Operation.Trigger] } }),
    false,
  ],
  [
    'ViewAll only on applications',
    role({ allowedOn: { app: [Operation.ViewAll] } }),
    false,
  ],
  [
    'Trigger denied on applications',
    role({ deniedOn: { app: [Operation.Trigger] } }),
    false,
  ],
  // Not in the spec: its deny granted no Trigger to begin with, so only this
  // case shows the AutoPilot application's own permission is required.
  [
    'Trigger allowed on every resource but denied on applications',
    role({
      allowed: [Operation.ViewAll, Operation.Trigger],
      deniedOn: { app: [Operation.Trigger] },
    }),
    false,
  ],
];

const expectShown = (locator: Locator, open: boolean) =>
  open
    ? expect.element(locator).toBeVisible()
    : expect.element(locator).not.toBeInTheDocument();

let requests: URL[] = [];
const record = ({ request }: { request: Request }) => {
  requests.push(new URL(request.url));
};
const requested = (path: string) =>
  requests.some(({ pathname }) => pathname === path);

describe('Service permissions', suiteTimeout(90_000), () => {
  beforeEach(() => {
    requests = [];
    worker.events.on('request:start', record);
  });

  afterEach(() => {
    worker.events.removeListener('request:start', record);
  });

  describe.each(SERVICES)('a %s', (label) => {
    const config = serviceConfigOf(label);
    const service = config.make();
    const children = CHILDREN_LIST[label];

    describe.each(EFFECTS)('every operation %s', (effect, persona) => {
      const open = effect === 'allowed';

      beforeEach(async () => {
        await mountEntityPage(config, persona);
      }, scaled(90_000));

      test('edit controls on the header, tags, glossary terms and manage menu', async () => {
        for (const panel of [
          'KnowledgePanel.Tags',
          'KnowledgePanel.GlossaryTerms',
        ]) {
          await expect.element(page.getByTestId(panel)).toBeVisible();

          await expectShown(
            page.getByTestId(panel).getByTestId('add-tag'),
            open
          );
        }
        for (const control of ['edit-description', 'edit-tier', 'edit-owner']) {
          await expectShown(page.getByTestId(control), open);
        }

        const hasMenu = open || MANAGE_MENU_WHEN_DENIED.has(label);

        await expectShown(page.getByTestId('manage-button'), hasMenu);
        if (hasMenu) {
          await openPicker(
            page.getByTestId('manage-button'),
            page.getByRole('menu')
          );
          for (const action of ['rename-button', 'delete-button']) {
            await expectShown(page.getByRole('menu').getByTestId(action), open);
          }
          await userEvent.keyboard('{Escape}');

          await expect.element(page.getByRole('menu')).not.toBeInTheDocument();
        }
      });

      test.runIf(children)('lists its children', async () => {
        await expect
          .element(page.getByTestId('service-children-table'))
          .toBeVisible();

        expect(requested(children as string)).toBe(true);
      });
    });

    describe.each(TRIGGER_POLICIES)('%s', (_policy, persona, canTrigger) => {
      beforeEach(async () => {
        await mountEntityPage(config, persona);
      }, scaled(90_000));

      test(`the AutoPilot trigger is ${
        canTrigger ? 'shown' : 'hidden'
      }`, async () => {
        await expect
          .element(page.getByTestId('entity-header-name'))
          .toBeVisible();
        await expect.element(page.getByTestId('insights')).toBeVisible();

        if (canTrigger) {
          await expect
            .element(page.getByTestId('trigger-auto-pilot-application-button'))
            .toBeVisible();
        } else {
          // Hidden means both lookups answered, not that they are pending.
          await expect
            .poll(() =>
              requested(`/api/v1/permissions/app/name/${AUTO_PILOT_APP_NAME}`)
            )
            .toBe(true);

          await networkIdle();

          // A service is top level: its FQN is its name.
          expect(
            requests.some(
              ({ pathname }) =>
                pathname.startsWith('/api/v1/permissions/') &&
                pathname.endsWith(`/name/${encodeURIComponent(service.name)}`)
            )
          ).toBe(true);
          await expect
            .element(page.getByTestId('trigger-auto-pilot-application-button'))
            .not.toBeInTheDocument();
        }
      });
    });
  });
});
