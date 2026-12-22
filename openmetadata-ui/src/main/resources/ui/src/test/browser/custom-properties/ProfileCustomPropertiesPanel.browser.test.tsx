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
 * The Custom Properties section of the AI-mode profile panel, per permission
 * (playwright/e2e/Features/AIMode/CustomPropertiesPanel.spec.ts): who sees
 * the nav item, the entity-type cards, and the Add / Edit / Delete controls.
 * The personas are built from the spec's own policies, not the shipped
 * roles. Adding, editing and deleting a property are UI writes and stay in
 * Playwright; what the type API allows is TypeResourceIT's job.
 */
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { Operation } from '../../../generated/entity/policies/policy';
import { customProperty, serveEntityType } from '../fixtures/customProperties';
import {
  ADMIN,
  DATA_CONSUMER,
  Persona,
  servePersona,
} from '../fixtures/personas';
import { networkIdle } from '../network';
import {
  renderSettings,
  resetSettingsModalAfterEach,
} from '../settings/settingsModal';
import { scaled, suiteTimeout } from '../timeouts';

const PROPERTY = 'cp_perm_property';

// A plain non-admin user; its permissions come only from the rules below.
const withRules = (rules: Omit<Persona, 'user'>): Persona => ({
  user: DATA_CONSUMER.user,
  ...rules,
});
/** ViewAll on All, denied ViewAll on `type`. */
const TYPE_DENIED = withRules({
  allowed: [Operation.ViewAll],
  deniedOn: { type: [Operation.ViewAll] },
});
/** ViewAll on All; ViewAll, EditAll, Create and Delete on `type`. */
const TYPE_MANAGER = withRules({
  allowed: [Operation.ViewAll],
  allowedOn: {
    type: [
      Operation.ViewAll,
      Operation.EditAll,
      Operation.Create,
      Operation.Delete,
    ],
  },
});
/** ViewAll on All only. */
const VIEW_ALL = withRules({ allowed: [Operation.ViewAll] });

resetSettingsModalAfterEach();

const nav = () => page.getByTestId('profile-nav-custom-properties');
const landing = () => page.getByTestId('custom-properties-landing');
const tableCard = () => page.getByTestId('entity-type-card-table');

/** Opens the profile panel as `persona`, with one property on Table. */
const openProfile = async (persona: Persona) => {
  servePersona(persona);
  const types = serveEntityType('table', [customProperty('string', PROPERTY)]);
  await renderSettings('profile', persona.user);

  return types;
};

/** From the profile panel: Custom Properties, then Table's properties. */
const openTableProperties = async () => {
  await userEvent.click(nav());

  await expect.element(landing()).toBeVisible();

  await userEvent.click(tableCard());

  await expect
    .element(page.getByTestId('custom-property-table'), {
      timeout: scaled(30_000),
    })
    .toBeVisible();
  await expect
    .element(page.getByRole('row').filter({ hasText: PROPERTY }))
    .toBeVisible();
};

describe(
  'Custom Properties in the AI-mode profile panel',
  suiteTimeout(200_000),
  () => {
    test('landing page shows grouped entity-type cards', async () => {
      await openProfile(ADMIN);

      await userEvent.click(nav());

      await expect.element(landing()).toBeVisible();
      await expect.element(tableCard()).toBeVisible();
      await expect
        .element(page.getByTestId('entity-type-card-dashboard'))
        .toBeVisible();
    });

    test('Custom Properties nav item is not visible without permission on types', async () => {
      await openProfile(TYPE_DENIED);
      await networkIdle();

      // The nav has rendered: an item every user gets is there.
      await expect
        .element(page.getByTestId('profile-nav-preferences'))
        .toBeVisible();
      await expect.element(nav()).not.toBeInTheDocument();
    });

    test('a non-admin with type permissions sees the nav and the entity cards', async () => {
      await openProfile(TYPE_MANAGER);

      await expect.element(nav()).toBeVisible();

      await userEvent.click(nav());

      await expect.element(landing()).toBeVisible();
      await expect.element(tableCard()).toBeVisible();
    });

    test('detail page shows Add, Edit and Delete with type permissions', async () => {
      await openProfile(TYPE_MANAGER);
      await openTableProperties();

      await expect
        .element(page.getByTestId('add-custom-property-btn'))
        .toBeVisible();

      await userEvent.click(
        page
          .getByRole('row')
          .filter({ hasText: PROPERTY })
          .getByTestId('property-actions')
      );

      await expect
        .element(page.getByRole('menuitem', { name: 'Edit' }))
        .toBeVisible();
      await expect
        .element(page.getByRole('menuitem', { name: 'Delete' }))
        .toBeVisible();
    });

    test('detail page shows no Add, Edit or Delete with ViewAll only', async () => {
      const types = await openProfile(VIEW_ALL);
      await openTableProperties();

      await expect
        .element(page.getByTestId('add-custom-property-btn'))
        .not.toBeInTheDocument();
      await expect
        .element(
          page
            .getByRole('row')
            .filter({ hasText: PROPERTY })
            .getByTestId('property-actions')
        )
        .not.toBeInTheDocument();
      expect(types.patches).toEqual([]);
      expect(types.added).toEqual([]);
    });
  }
);
