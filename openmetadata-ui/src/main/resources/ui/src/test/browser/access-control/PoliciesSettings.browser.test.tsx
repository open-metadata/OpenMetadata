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
 * Settings › Policies, from playwright/e2e/Pages/Policies.spec.ts: the list,
 * adding a policy with a validated condition, editing it and its rules,
 * keeping its last rule, its rules, roles and teams, and deleting it from the
 * list or its manage menu. Real pages; only the network is mocked. What the
 * server accepts is PolicyResourceIT#test_removingThePolicysLastRuleIsRejected
 * and #test_validateConditionAcceptsAValidConditionAndRejectsAnInvalidOne.
 */
import { ToastProvider, toastQueue } from '@openmetadata/ui-core-components';
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import {
  Effect,
  Operation,
  Policy,
} from '../../../generated/entity/policies/policy';
import { openPicker, replaceEditorText } from '../entity-matrix/entityMatrix';
import {
  DATA_CONSUMER_POLICY,
  ORGANIZATION,
  ORGANIZATION_POLICY,
  policy,
  ref,
  role,
  SEEDED_POLICIES,
  serveAccessControl,
  VIEW_ALL_RULE,
} from '../fixtures/accessControl';
import { worker } from '../msw';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

afterEach(() => {
  toastQueue.visibleToasts.forEach(({ key }) => toastQueue.close(key));
});

const POLICIES_URL = '/settings/access/policies';
const POLICY = policy('Policy-test', 11, {
  displayName: 'Policy-test',
  description: 'Policy-test description',
});
const policyUrl = (p: Policy) => `${POLICIES_URL}/${p.fullyQualifiedName}`;
const CONDITION = 'isOwner()';

const mount = async (url: string, ready: Locator) => {
  // The app's toast host (AppContainer) is outside the router renderApp mounts.
  await renderApp(url, undefined, {
    wrap: (app) => (
      <>
        <ToastProvider />
        {app}
      </>
    ),
  });

  await expect.element(ready, { timeout: scaled(60_000) }).toBeVisible();
};

/** `GET /policies/validation/condition/{expression}`: each expression checked. */
const serveConditionValidation = () => {
  const checked: string[] = [];
  worker.use(
    http.get(
      '/api/v1/policies/validation/condition/:expression',
      ({ params }) => {
        checked.push(String(params.expression));

        return new HttpResponse(null, { status: 204 });
      }
    )
  );

  return checked;
};

const policyLink = (p: Policy) =>
  page.getByCSS(`[data-testid="policy-name"][href="${policyUrl(p)}"]`);
const editor = () => page.getByCSS('.om-block-editor[contenteditable="true"]');
const descriptionViewer = () =>
  page
    .getByTestId('asset-description-container')
    .getByTestId('viewer-container');
const ruleCard = (name: string) =>
  page
    .getByTestId('rule-card')
    .filter({ has: page.getByText(name, { exact: true }) });
const toast = (text: string) =>
  page.getByRole('alertdialog').or(page.getByRole('alert')).filter({
    hasText: text,
  });

/** Picks `option` in a core Autocomplete and waits for its chip. */
const pick = async (field: Locator, option: string) => {
  await userEvent.fill(field.getByRole('combobox'), option);
  await userEvent.click(
    page.getByRole('option', { name: option, exact: true })
  );

  await expect
    .element(
      field
        .getByTestId('autocomplete-selected-item')
        .filter({ hasText: option })
    )
    .toBeVisible();

  await userEvent.keyboard('{Escape}');

  await expect.element(page.getByRole('listbox')).not.toBeInTheDocument();
};

/** Fills the rule form: name, all resources and operations, a valid condition. */
const fillRule = async (checked: string[], name: string) => {
  await userEvent.fill(
    page.getByTestId('rule-name').getByRole('textbox'),
    name
  );
  await pick(page.getByTestId('resources'), 'All');
  await pick(page.getByTestId('operations'), 'All');
  const condition = page.getByTestId('condition').getByRole('combobox');
  await userEvent.fill(condition, CONDITION);
  // Its suggestion list would cover the form's buttons.
  await userEvent.keyboard('{Escape}');

  await expect.element(page.getByRole('listbox')).not.toBeInTheDocument();
  await expect.element(condition).toHaveValue(CONDITION);

  // Validated after a debounce, against the server.
  await expect.poll(() => checked).toContain(CONDITION);
  await expect
    .element(page.getByTestId('condition-success'))
    .toHaveTextContent('Valid condition');
};

describe('Settings › Policies', suiteTimeout(150_000), () => {
  test('lists the seeded policies and adds one with a validated condition', async () => {
    const server = serveAccessControl();
    const checked = serveConditionValidation();
    await mount(POLICIES_URL, page.getByTestId('add-policy'));

    for (const seeded of SEEDED_POLICIES) {
      await expect.element(policyLink(seeded)).toBeVisible();
    }

    await userEvent.click(page.getByTestId('add-policy'));
    await userEvent.fill(page.getByTestId('policy-name'), POLICY.name);
    await userEvent.click(editor().first());
    await userEvent.keyboard(POLICY.description ?? '');
    await fillRule(checked, 'Rule-test');
    await userEvent.click(page.getByTestId('submit-btn'));

    await expect.poll(currentUrl).toBe(policyUrl(POLICY));
    await expect
      .element(page.getByTestId('inactive-link'))
      .toHaveTextContent(POLICY.name);
    await expect
      .element(descriptionViewer())
      .toHaveTextContent(POLICY.description ?? '');

    const card = ruleCard('Rule-test');

    await expect
      .element(card.getByTestId('resources'))
      .toHaveTextContent('All');
    await expect
      .element(card.getByTestId('operations'))
      .toHaveTextContent('All');
    await expect.element(card.getByTestId('effect')).toHaveTextContent('Allow');
    await expect
      .element(card.getByTestId('condition'))
      .toHaveTextContent(CONDITION);

    expect(server.policyCreates).toEqual([
      expect.objectContaining({
        name: POLICY.name,
        description: `<p>${POLICY.description}</p>`,
        rules: [
          expect.objectContaining({
            name: 'Rule-test',
            resources: ['All'],
            operations: [Operation.All],
            effect: Effect.Allow,
            condition: CONDITION,
          }),
        ],
      }),
    ]);
  });

  test('edits the policy description and display name', async () => {
    const server = serveAccessControl({ policies: [POLICY] });
    await mount(policyUrl(POLICY), page.getByTestId('edit-description'));
    await openPicker(page.getByTestId('edit-description'), editor());

    // Filling before the editor loads the current text appends to it.
    await expect
      .element(editor())
      .toHaveTextContent(POLICY.description as string);

    await replaceEditorText(editor(), 'Updated policy description');
    await userEvent.click(page.getByTestId('save'));

    await expect
      .element(descriptionViewer())
      .toHaveTextContent('Updated policy description');

    await userEvent.click(page.getByTestId('manage-button'));
    await userEvent.click(page.getByTestId('rename-button-title'));
    await userEvent.fill(page.getByCSS('#displayName'), 'Updated Policy');
    await userEvent.click(page.getByTestId('save-button'));

    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveTextContent('Updated Policy');

    expect(server.policy(POLICY.name)).toMatchObject({
      description: '<p>Updated policy description</p>',
      displayName: 'Updated Policy',
    });
  });

  test('adds, renames and deletes rules, but keeps the last one', async () => {
    const server = serveAccessControl({ policies: [POLICY] });
    const checked = serveConditionValidation();
    await mount(policyUrl(POLICY), page.getByTestId('add-rule'));
    await userEvent.click(page.getByTestId('add-rule'));
    await fillRule(checked, 'New-rule');
    await userEvent.click(page.getByTestId('submit-btn'));

    await expect.poll(currentUrl).toBe(policyUrl(POLICY));
    await expect.element(ruleCard('New-rule')).toBeVisible();
    await expect.element(ruleCard(VIEW_ALL_RULE.name)).toBeVisible();

    await userEvent.click(page.getByTestId('manage-button-New-rule'));
    await userEvent.click(page.getByTestId('edit-rule'));
    const name = page.getByTestId('rule-name').getByRole('textbox');

    await expect.element(name).toHaveValue('New-rule');

    await userEvent.fill(name, 'Renamed-rule');
    await userEvent.click(page.getByTestId('submit-btn'));

    await expect.poll(currentUrl).toBe(policyUrl(POLICY));
    await expect.element(ruleCard('Renamed-rule')).toBeVisible();

    await userEvent.click(page.getByTestId('manage-button-Renamed-rule'));
    await userEvent.click(page.getByTestId('delete-rule'));

    await expect.element(ruleCard('Renamed-rule')).not.toBeInTheDocument();

    await userEvent.click(
      page.getByTestId(`manage-button-${VIEW_ALL_RULE.name}`)
    );
    await userEvent.click(page.getByTestId('delete-rule'));

    await expect
      .element(toast('At least one rule is required in a policy'))
      .toBeVisible();
    await expect.element(ruleCard(VIEW_ALL_RULE.name)).toBeVisible();

    expect(server.policy(POLICY.name)?.rules?.map((r) => r.name)).toEqual([
      VIEW_ALL_RULE.name,
    ]);
  });

  test('the policy detail lists its rules, roles and teams', async () => {
    const linkedRole = role('Policy-role', 2, [ORGANIZATION_POLICY], {
      displayName: 'Policy role',
    });
    serveAccessControl({
      roles: [linkedRole],
      teams: [
        { ...ORGANIZATION, policies: [ref(ORGANIZATION_POLICY, 'policy')] },
      ],
    });
    await mount(POLICIES_URL, policyLink(ORGANIZATION_POLICY));
    await userEvent.click(policyLink(ORGANIZATION_POLICY));

    for (const rule of ORGANIZATION_POLICY.rules ?? []) {
      await expect.element(ruleCard(rule.name)).toBeVisible();
    }

    await userEvent.click(page.getByRole('tab', { name: /^Roles/ }));

    await expect
      .element(
        page.getByRole('tabpanel').getByRole('link', { name: 'Policy role' })
      )
      .toBeVisible();

    await userEvent.click(page.getByRole('tab', { name: /^Teams/ }));

    await expect
      .element(
        page
          .getByRole('tabpanel')
          .getByRole('link', { name: ORGANIZATION.name, exact: true })
      )
      .toBeVisible();
  });

  test('deletes a policy from the list', async () => {
    const server = serveAccessControl({
      policies: [POLICY, DATA_CONSUMER_POLICY],
    });
    await mount(POLICIES_URL, policyLink(POLICY));
    await userEvent.click(
      page.getByTestId(`delete-action-${POLICY.displayName}`)
    );
    await userEvent.click(page.getByTestId('confirm-button'));

    // The kept row marks the reloaded list as loaded.
    await expect.element(policyLink(DATA_CONSUMER_POLICY)).toBeVisible();
    await expect.element(policyLink(POLICY)).not.toBeInTheDocument();

    expect(server.deletes).toHaveLength(1);
    expect(server.deletes[0]).toMatch(
      /^policies:Policy-test\?.*hardDelete=true/
    );
  });

  test('deletes a policy from its manage menu', async () => {
    const server = serveAccessControl({
      policies: [POLICY, DATA_CONSUMER_POLICY],
    });
    await mount(POLICIES_URL, policyLink(POLICY));
    await userEvent.click(policyLink(POLICY));
    await userEvent.click(page.getByTestId('manage-button'));
    await userEvent.click(page.getByTestId('delete-button'));
    await userEvent.click(page.getByTestId('confirm-button'));

    await expect.poll(currentUrl).toBe(POLICIES_URL);
    await expect.element(policyLink(DATA_CONSUMER_POLICY)).toBeVisible();
    await expect.element(policyLink(POLICY)).not.toBeInTheDocument();

    expect(server.deletes).toHaveLength(1);
    expect(server.deletes[0]).toMatch(
      /^policies:Policy-test\?.*hardDelete=true/
    );
  });
});
