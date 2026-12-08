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
 * The flows of playwright/e2e/Pages/EntityDataConsumer.spec.ts: a Data Consumer
 * (who does not own the entity) edits what that role allows on an entity's
 * details page, and finds the rest closed. Real page, real widgets, real
 * permission-driven rendering; only the network is mocked. Each edit asserts
 * the write the page sent and what it shows after the round trip.
 *
 * Owners follow OrganizationPolicy's `noOwner()` rule: the consumer may set
 * the owners of an unowned entity, and loses the control once it has some.
 *
 * One `EntityDataConsumer.<Type>.browser.test.tsx` per entity type calls
 * `describeDataConsumerFlows`; the shared configs and steps are in
 * `entityMatrix.ts`.
 */
import { beforeEach, describe, expect, test } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import { customProperty, serveEntityType } from '../fixtures/customProperties';
import {
  ALLOWED_EVERY_OPERATION,
  DATA_CONSUMER,
  DENIED_EVERY_OPERATION,
} from '../fixtures/personas';
import { scaled, suiteTimeout } from '../timeouts';
import {
  addUpdateRemoveChildDescription,
  addUpdateRemoveGlossaryTerms,
  addUpdateRemoveTags,
  childRow,
  ChildServer,
  entityConfig,
  EntityLabel,
  EntityPage,
  expectOwners,
  followThenUnfollow,
  mountEntityPage,
  openChildrenTab,
  openPicker,
  PageConfig,
  setReplaceClearTier,
  setUserOwners,
  tagFqns,
  updateDescription,
  upVoteThenDownVote,
  USERS,
} from './entityMatrix';

/** Asserts `locator` is shown when `open`, and absent otherwise. */
const expectShown = (locator: Locator, open: boolean) =>
  open
    ? expect.element(locator).toBeVisible()
    : expect.element(locator).not.toBeInTheDocument();

/**
 * The common checks of playwright/e2e/Features/Permissions/EntityPermissions.spec.ts:
 * a user whose role allows, or denies, every entity operation finds every
 * edit control on the page open, or closed. One custom property is served so
 * its card is there to offer an edit or not. The page renders a loader until
 * its permissions arrive, so the header `mountEntityPage` waits for means the
 * controls below already reflect them.
 *
 * `manageMenuWhenDenied` is whether the page still renders the manage menu
 * with everything denied (a table's export keeps it).
 */
export const describeEveryOperation = (
  label: string,
  config: PageConfig,
  entityType: string,
  manageMenuWhenDenied = false
) => {
  const property = customProperty('string', 'cp-every-operation');

  describe.each([
    ['allowed', ALLOWED_EVERY_OPERATION],
    ['denied', DENIED_EVERY_OPERATION],
  ] as const)(
    `A ${label}, every operation %s`,
    suiteTimeout(60_000),
    (effect, persona) => {
      const open = effect === 'allowed';

      beforeEach(async () => {
        serveEntityType(entityType, [property]);
        await mountEntityPage(config, persona);
      }, scaled(90_000));

      test('edit controls on the header, tags, glossary terms, manage menu and custom properties', async () => {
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

        await expectShown(
          page.getByTestId('manage-button'),
          open || manageMenuWhenDenied
        );
        if (open || manageMenuWhenDenied) {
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

        await userEvent.click(page.getByTestId('custom_properties'));
        const card = page.getByTestId(`custom-property-${property.name}-card`);

        await expect.element(card).toBeVisible();
        // An empty property offers Add; one with a value offers its pencil.
        await expectShown(
          card
            .getByTestId('edit-icon')
            .or(card.getByTestId('add-value-button')),
          open
        );
      });
    }
  );
};

/** The entity type a label's custom properties and permissions belong to. */
const ENTITY_TYPES: Record<EntityLabel, string> = {
  ApiEndpoint: 'apiEndpoint',
  Chart: 'chart',
  Container: 'container',
  Dashboard: 'dashboard',
  DashboardDataModel: 'dashboardDataModel',
  Directory: 'directory',
  File: 'file',
  Metric: 'metric',
  MlModel: 'mlmodel',
  Pipeline: 'pipeline',
  SearchIndex: 'searchIndex',
  Spreadsheet: 'spreadsheet',
  StoredProcedure: 'storedProcedure',
  Table: 'table',
  Topic: 'topic',
  Worksheet: 'worksheet',
};

export const describeDataConsumerFlows = (label: EntityLabel) => {
  const config = entityConfig(label);

  describe(`Data Consumer edits a ${label}`, suiteTimeout(60_000), () => {
    let entity: EntityPage;
    const server = () => entity.server;
    const editOwner = () => page.getByTestId('edit-owner');

    beforeEach(async () => {
      entity = await mountEntityPage(config, DATA_CONSUMER);
    }, scaled(90_000));

    test('user owners: add two to an unowned entity', async () => {
      await setUserOwners([USERS[0], USERS[2]]);

      await expectOwners(server(), [USERS[0], USERS[2]]);

      expect(server().patches).toHaveLength(1);
    });

    test('owned entity: no edit-owner control', async () => {
      await setUserOwners([USERS[0]]);
      await expectOwners(server(), [USERS[0]]);

      await entity.reload();

      await expect.element(editOwner()).not.toBeInTheDocument();
    });

    test('tier: add, replace, remove', () =>
      setReplaceClearTier(server(), ['Tier1', 'Tier4']));

    test('description: update', () => updateDescription(server()));

    test('tags: add, update, remove', async () => {
      await addUpdateRemoveTags(
        () => page.getByTestId('KnowledgePanel.Tags'),
        () => tagFqns(server().current())
      );

      expect(server().patches).toHaveLength(4);
    });

    test('glossary terms: add, update, remove', async () => {
      await addUpdateRemoveGlossaryTerms(
        () => page.getByTestId('KnowledgePanel.GlossaryTerms'),
        () => tagFqns(server().current())
      );

      expect(server().patches).toHaveLength(4);
    });

    test('votes: up-vote, then down-vote', () => upVoteThenDownVote(server()));

    test('follow, then un-follow', () =>
      followThenUnfollow(server(), DATA_CONSUMER.user.id));

    describe.runIf(config.children)('children', () => {
      const row = childRow(config);
      const child = () => entity.child as ChildServer;

      beforeEach(() => openChildrenTab(config));

      test('child tags: add, update, remove', async () => {
        await addUpdateRemoveTags(row, () => tagFqns(child().current()));

        expect(child().writes()).toHaveLength(4);
      });

      test('child glossary terms: add, update, remove', async () => {
        await addUpdateRemoveGlossaryTerms(row, () =>
          tagFqns(child().current())
        );

        expect(child().writes()).toHaveLength(4);
      });

      test.runIf(config.children?.displayName)(
        'child display name: no edit control',
        async () => {
          await expect
            .element(row().getByTestId('edit-displayName-button'))
            .not.toBeInTheDocument();
        }
      );

      test('child description: add, update, remove', () =>
        addUpdateRemoveChildDescription(row, child()));
    });
  });

  describeEveryOperation(label, config, ENTITY_TYPES[label], label === 'Table');
};
