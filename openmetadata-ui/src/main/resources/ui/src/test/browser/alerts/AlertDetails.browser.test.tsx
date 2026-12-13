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
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Operation } from '../../../generated/entity/policies/policy';
import { Status, TypedEvent } from '../../../generated/events/api/typedEvent';
import {
  AlertType,
  EventSubscription,
  SubscriptionCategory,
  SubscriptionType,
} from '../../../generated/events/eventSubscription';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { makeAlert, serveAlerts } from '../fixtures/alerts';
import { DATA_CONSUMER, Persona, servePersona } from '../fixtures/personas';
import { serveSearch } from '../fixtures/search';
import { currentUrl } from '../renderWithApp';
import { renderWithToasts } from '../session';
import { scaled, suiteTimeout } from '../timeouts';

const user = (n: number, name: string) => ({
  ...DATA_CONSUMER.user,
  id: `0a8f0c1e-0000-4000-8000-0000000004${String(n).padStart(2, '0')}`,
  name,
  displayName: name,
  fullyQualifiedName: name,
  email: `${name}@open-metadata.org`,
});

// The two users of playwright/constant/alert.ts: an alert role on top of what every user inherits.
const WITH_PERMISSION: Persona = {
  ...DATA_CONSUMER,
  user: user(1, 'pw_alert_editor'),
  allowedOn: {
    ...DATA_CONSUMER.allowedOn,
    eventsubscription: [
      Operation.Create,
      Operation.EditAll,
      Operation.ViewAll,
      Operation.Delete,
    ],
  },
};

const WITHOUT_PERMISSION: Persona = {
  ...DATA_CONSUMER,
  user: user(2, 'pw_alert_viewer'),
  allowedOn: {
    ...DATA_CONSUMER.allowedOn,
    eventsubscription: [Operation.ViewAll],
  },
  deniedOn: {
    eventsubscription: [
      Operation.Create,
      Operation.EditAll,
      Operation.Delete,
      Operation.EditOwners,
      Operation.EditDescription,
    ],
  },
};

const NEW_OWNER = {
  id: '0a8f0c1e-0000-4000-8000-000000000410',
  name: 'pw_new_alert_owner',
  displayName: 'PW New Alert Owner',
  fullyQualifiedName: 'pw_new_alert_owner',
  entityType: 'user',
  type: 'user',
};

const TABLE_FQN = 'pw_svc.pw_db.pw_schema.pw_orders';
const TABLE_ID = '0a8f0c1e-0000-4000-8000-000000000420';
// What the server shows in place of a stored credential.
const MASKED_SECRET = '*********';

const event = (n: number, eventType: string): TypedEvent => ({
  status: Status.Successful,
  timestamp: 1_700_000_000_000 + n,
  data: [
    {
      id: `0a8f0c1e-0000-4000-8000-0000000005${String(n).padStart(2, '0')}`,
      eventType: eventType as never,
      entityType: 'table',
      entityId: TABLE_ID,
      entityFullyQualifiedName: TABLE_FQN,
      timestamp: 1_700_000_000_000 + n,
      userName: 'admin',
    },
  ],
});

const PAGES = [
  {
    kind: 'Observability',
    list: '/observability/alerts',
    details: '/observability/alert',
    create: 'create-observability',
    alert: makeAlert(1, {
      name: 'pw_observability_alert',
      displayName: 'PW observability alert',
      alertType: AlertType.Observability,
      filteringRules: { resources: ['table'], rules: [], actions: [] },
      input: {
        filters: [
          {
            name: 'filterByFqn',
            effect: 'include' as never,
            arguments: [{ name: 'fqnList', input: [TABLE_FQN] }],
          },
        ],
        actions: [
          { name: 'GetTableSchemaChanges', effect: 'include' as never },
        ],
      },
      destinations: [
        {
          category: SubscriptionCategory.External,
          type: SubscriptionType.Slack,
          config: { endpoint: MASKED_SECRET } as never,
          timeout: 10,
          readTimeout: 12,
        },
      ],
    }),
    events: [event(1, 'entityUpdated')],
    rule: { select: 'filter-select-0', label: 'Table Name' },
    destination: 'Slack',
  },
  {
    kind: 'Notification',
    list: '/settings/notifications/alerts',
    details: '/settings/notifications/alerts',
    create: 'create-notification',
    alert: makeAlert(2, {
      name: 'pw_notification_alert',
      displayName: 'PW notification alert',
      alertType: AlertType.Notification,
      filteringRules: { resources: ['table'], rules: [], actions: [] },
      input: {
        filters: [
          {
            name: 'filterByEventType',
            effect: 'include' as never,
            arguments: [
              {
                name: 'eventTypeList',
                input: ['entitySoftDeleted', 'entityRestored'],
              },
            ],
          },
          {
            name: 'filterByFqn',
            effect: 'include' as never,
            arguments: [{ name: 'fqnList', input: [TABLE_FQN] }],
          },
        ],
        actions: [],
      },
      destinations: [
        {
          category: SubscriptionCategory.External,
          type: SubscriptionType.Webhook,
          config: { endpoint: MASKED_SECRET } as never,
          timeout: 10,
          readTimeout: 12,
        },
      ],
    }),
    events: [event(2, 'entitySoftDeleted'), event(3, 'entityRestored')],
    rule: { select: 'filter-select-0', label: 'Event Type' },
    destination: 'Webhook',
  },
];

const byTestId = (id: string) => page.getByTestId(id);

const serveAlertPage = (
  persona: Persona,
  alert: EventSubscription,
  events: TypedEvent[]
) => {
  servePersona(persona);
  serveSearch({ user: [NEW_OWNER], table: [] });

  return serveAlerts([alert], { events });
};

describe.each(PAGES)(
  '$kind alert details',
  suiteTimeout(150_000),
  ({ list, details, create, alert, events, rule, destination }) => {
    const configuration = `${details}/${alert.fullyQualifiedName}/configuration`;
    const listRow = () =>
      page.getByRole('link', { name: alert.displayName, exact: true });

    /** The configuration view, read-only for everyone. */
    const expectConfiguration = async () => {
      await expect
        .element(byTestId('source-select'))
        .toHaveTextContent('Table');
      await expect
        .element(byTestId(rule.select).getByRole('button'))
        .toHaveTextContent(rule.label);
      await expect
        .element(
          byTestId('destination-category-select-0').getByRole('combobox')
        )
        .toHaveValue(destination);
      // The endpoint is a credential, so the page shows the mask, never the URL.
      await expect
        .element(byTestId('endpoint-input-field-0'))
        .toHaveValue(MASKED_SECRET);
    };

    /** The Recent Events tab lists each event, and the Failed filter asks for failed ones only. */
    const expectRecentEvents = async (
      server: ReturnType<typeof serveAlerts>
    ) => {
      await expect
        .element(byTestId('total-events-count'))
        .toHaveTextContent(`Total Events: ${events.length}`);
      await expect
        .element(byTestId('failed-events-count'))
        .toHaveTextContent('Failed Events: 0');

      await userEvent.click(page.getByRole('tab', { name: 'Recent Events' }));

      for (const { data } of events) {
        const [change] = data;
        await userEvent.click(byTestId(`event-collapse-${change.id}`));
        const shown = byTestId(`event-details-${change.id}`);

        await expect
          .element(
            shown
              .getByTestId('event-data-entityId')
              .getByTestId('event-data-value')
          )
          .toHaveTextContent(TABLE_ID);
        await expect
          .element(
            shown
              .getByTestId('event-data-eventType')
              .getByTestId('event-data-value')
          )
          .toHaveTextContent(String(change.eventType));
      }

      await userEvent.click(byTestId('filter-button'));
      await userEvent.click(
        page.getByRole('menuitemradio', { name: 'Failed' })
      );

      await expect
        .poll(() => server.eventQueries.at(-1)?.get('status'))
        .toBe('failed');
      await expect
        .element(byTestId(`event-collapse-${events[0].data[0].id}`))
        .not.toBeInTheDocument();
    };

    test('a user without alert permissions gets no create, edit or delete control', async () => {
      const server = serveAlertPage(WITHOUT_PERMISSION, alert, events);
      await renderWithToasts(list, WITHOUT_PERMISSION.user);

      await expect
        .element(listRow(), { timeout: scaled(30_000) })
        .toBeVisible();
      await expect.element(byTestId(create)).not.toBeInTheDocument();
      await expect
        .element(byTestId(`alert-edit-${alert.name}`))
        .not.toBeInTheDocument();
      await expect
        .element(byTestId(`alert-delete-${alert.name}`))
        .not.toBeInTheDocument();

      await userEvent.click(listRow());

      await expect.poll(currentUrl).toBe(configuration);

      await expect
        .element(byTestId('alert-details-container'), {
          timeout: scaled(30_000),
        })
        .toBeVisible();

      await expectConfiguration();

      await expect.element(byTestId('edit-owner')).not.toBeInTheDocument();
      await expect
        .element(byTestId('edit-description'))
        .not.toBeInTheDocument();
      await expect.element(byTestId('edit-button')).not.toBeInTheDocument();
      await expect.element(byTestId('delete-button')).not.toBeInTheDocument();

      await expectRecentEvents(server);
    });

    test('a user with alert permissions changes the owner and description', async () => {
      const server = serveAlertPage(WITH_PERMISSION, alert, events);
      await renderWithToasts(list, WITH_PERMISSION.user);

      await expect
        .element(listRow(), { timeout: scaled(30_000) })
        .toBeVisible();
      await expect.element(byTestId(create)).toBeVisible();
      await expect.element(byTestId(`alert-edit-${alert.name}`)).toBeVisible();
      await expect
        .element(byTestId(`alert-delete-${alert.name}`))
        .toBeVisible();

      await userEvent.click(listRow());

      await expect.poll(currentUrl).toBe(configuration);

      await expect
        .element(byTestId('edit-owner'), { timeout: scaled(30_000) })
        .toBeVisible();
      await expect.element(byTestId('edit-button')).toBeVisible();
      await expect.element(byTestId('delete-button')).toBeVisible();

      await userEvent.click(byTestId('edit-owner'));
      await userEvent.click(
        byTestId('select-owner-tabs').getByRole('tab', { name: 'Users' })
      );
      await userEvent.fill(
        byTestId('owner-select-users-search-bar'),
        NEW_OWNER.displayName
      );
      await userEvent.click(
        byTestId('owner-option').filter({ hasText: NEW_OWNER.displayName })
      );
      await userEvent.click(byTestId('selectable-list-update-btn'));

      await expect
        .poll(() => server.alerts[0].owners?.map(({ id }) => id))
        .toEqual([NEW_OWNER.id]);

      await userEvent.click(byTestId('edit-description'));
      const editor = page.getByCSS('.om-block-editor[contenteditable="true"]');
      await userEvent.click(editor);
      await userEvent.keyboard('Updated alert description');
      await userEvent.click(byTestId('save'));

      await expect
        .poll(() => server.alerts[0].description)
        .toContain('Updated alert description');
      await expect
        .element(byTestId('alert-description'))
        .toHaveTextContent('Updated alert description');

      await expectConfiguration();
      await expectRecentEvents(server);
    });
  }
);
