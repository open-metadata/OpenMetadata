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
import { ToastProvider, toastQueue } from '@openmetadata/ui-core-components';
import { afterEach, describe, expect, test } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import { Role } from '../../../generated/entity/teams/role';
import { openPicker } from '../entity-matrix/entityMatrix';
import {
  DATA_CONSUMER_POLICY,
  DATA_STEWARD_POLICY,
  ORGANIZATION_POLICY,
  role,
  serveAccessControl,
} from '../fixtures/accessControl';
import { networkIdle } from '../network';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

// The toast queue is module state: a toast left by one test would cover the
// next one's targets.
afterEach(() => {
  toastQueue.visibleToasts.forEach(({ key }) => toastQueue.close(key));
});

const ROLES_URL = '/settings/access/roles';
const ROLE = role('Role-test', 1, [DATA_CONSUMER_POLICY, DATA_STEWARD_POLICY], {
  displayName: 'PW Role test',
  description: 'This is Role-test description',
});
const roleUrl = (r: Role) => `${ROLES_URL}/${r.fullyQualifiedName}`;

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

const roleLink = (r: Role) =>
  page.getByCSS(`[data-testid="role-name"][href="${roleUrl(r)}"]`);
const policyLink = (name: string) =>
  page.getByRole('link', { name, exact: true });
const editor = () => page.getByCSS('.om-block-editor[contenteditable="true"]');
const descriptionViewer = () =>
  page
    .getByTestId('asset-description-container')
    .getByTestId('viewer-container');

const pickPolicy = async (name: string) => {
  const input = page.getByTestId('policies').getByRole('combobox');
  await userEvent.fill(input, 'Data');
  await userEvent.click(page.getByRole('option', { name, exact: true }));

  await expect
    .element(
      page
        .getByTestId('policies')
        .getByTestId('autocomplete-selected-item')
        .filter({ hasText: name })
    )
    .toBeVisible();
};

const fillNameAndDescription = async (name: string, description: string) => {
  await userEvent.fill(page.getByTestId('name'), name);
  await userEvent.click(editor());
  await userEvent.keyboard(description);
};

const removePolicy = async (policyName: string, roleName: string) => {
  await userEvent.click(page.getByTestId(`remove-action-${policyName}`));

  await expect
    .element(page.getByRole('dialog'))
    .toHaveTextContent(
      `Are you sure you want to remove the ${policyName} from ${roleName}?`
    );

  await userEvent.click(
    page.getByRole('dialog').getByRole('button', { name: 'Confirm' })
  );
};

describe('Settings › Roles', suiteTimeout(150_000), () => {
  test('adds a role and shows it on its detail tabs and in the list', async () => {
    const server = serveAccessControl();
    await mount(ROLES_URL, page.getByTestId('add-role'));
    await userEvent.click(page.getByTestId('add-role'));

    await expect
      .element(page.getByTestId('inactive-link'))
      .toHaveTextContent('Add New Role');

    await fillNameAndDescription(ROLE.name, ROLE.description ?? '');
    await pickPolicy(DATA_CONSUMER_POLICY.displayName ?? '');
    await pickPolicy(DATA_STEWARD_POLICY.displayName ?? '');
    await userEvent.keyboard('{Escape}');

    await expect.element(page.getByRole('listbox')).not.toBeInTheDocument();

    await userEvent.click(page.getByTestId('submit-btn'));

    await expect.poll(currentUrl).toBe(roleUrl(ROLE));
    await expect
      .element(page.getByTestId('inactive-link'))
      .toHaveTextContent(ROLE.name);
    await expect
      .element(descriptionViewer())
      .toHaveTextContent(ROLE.description ?? '');

    expect(server.roleCreates).toEqual([
      {
        name: ROLE.name,
        description: `<p>${ROLE.description}</p>`,
        policies: [
          DATA_CONSUMER_POLICY.fullyQualifiedName,
          DATA_STEWARD_POLICY.fullyQualifiedName,
        ],
      },
    ]);

    await userEvent.click(page.getByRole('tab', { name: /^Policies/ }));

    await expect
      .element(policyLink(DATA_CONSUMER_POLICY.displayName ?? ''))
      .toBeVisible();
    await expect
      .element(policyLink(DATA_STEWARD_POLICY.displayName ?? ''))
      .toBeVisible();

    for (const name of [/^Teams/, /^Users/]) {
      const tab = page.getByRole('tab', { name });
      await userEvent.click(tab);

      await expect.element(tab).toHaveAttribute('aria-selected', 'true');
      await expect
        .element(
          page.getByRole('tabpanel').getByRole('row', { name: 'No data' })
        )
        .toBeVisible();
    }

    await userEvent.click(page.getByRole('link', { name: 'Roles' }));
    const row = page.getByRole('row').filter({ has: roleLink(ROLE) });

    await expect.element(roleLink(ROLE)).toBeVisible();
    await expect
      .element(row)
      .toHaveTextContent(DATA_CONSUMER_POLICY.displayName ?? '');

    // The row lists one policy and folds the rest behind "+1 more".
    await userEvent.click(row.getByTestId('plus-more-count'));

    await expect
      .element(page.getByRole('dialog'))
      .toHaveTextContent(DATA_STEWARD_POLICY.displayName ?? '');

    await userEvent.keyboard('{Escape}');

    await expect.element(page.getByRole('dialog')).not.toBeInTheDocument();
  });

  test('does not add a role without a policy', async () => {
    const server = serveAccessControl();
    await mount(`${ROLES_URL}/add-role`, page.getByTestId('submit-btn'));
    await fillNameAndDescription(ROLE.name, ROLE.description ?? '');
    await userEvent.click(page.getByTestId('submit-btn'));

    await expect
      .element(page.getByText('Enter at least one policy'))
      .toBeVisible();

    await networkIdle();

    expect(server.roleCreates).toEqual([]);
  });

  test('edits the role description', async () => {
    const server = serveAccessControl({ roles: [ROLE] });
    await mount(roleUrl(ROLE), page.getByTestId('edit-description'));
    await openPicker(page.getByTestId('edit-description'), editor());
    await userEvent.click(editor());
    await userEvent.keyboard('{ControlOrMeta>}a{/ControlOrMeta}{Backspace}');
    await userEvent.keyboard(`${ROLE.description}-updated`);
    await userEvent.click(page.getByTestId('save'));

    await expect
      .element(descriptionViewer())
      .toHaveTextContent(`${ROLE.description}-updated`);

    expect(server.role(ROLE.name)?.description).toBe(
      `<p>${ROLE.description}-updated</p>`
    );
  });

  test('renames the role display name from the manage menu', async () => {
    const server = serveAccessControl({ roles: [ROLE] });
    await mount(roleUrl(ROLE), page.getByTestId('manage-button'));
    await userEvent.click(page.getByTestId('manage-button'));
    await userEvent.click(page.getByTestId('rename-button-title'));
    await userEvent.fill(page.getByCSS('#displayName'), 'PW Updated Role');
    await userEvent.click(page.getByTestId('save-button'));

    await expect
      .element(page.getByTestId('entity-header-display-name'))
      .toHaveTextContent('PW Updated Role');

    expect(server.role(ROLE.name)?.displayName).toBe('PW Updated Role');
  });

  test('adds a policy from the Add Policy dialog', async () => {
    const server = serveAccessControl({ roles: [ROLE] });
    await mount(roleUrl(ROLE), page.getByTestId('add-policy'));
    await userEvent.click(page.getByTestId('add-policy'));
    const dialog = page.getByRole('dialog', { name: 'Add Policy' });
    const row = dialog
      .getByTestId('policy-row')
      .filter({ hasText: ORGANIZATION_POLICY.displayName ?? '' });
    await userEvent.click(row.getByText(ORGANIZATION_POLICY.displayName ?? ''));

    await expect.element(row.getByTestId('selected-check-icon')).toBeVisible();

    await userEvent.click(dialog.getByRole('button', { name: 'Save' }));

    await expect.element(dialog).not.toBeInTheDocument();
    await expect
      .element(policyLink(ORGANIZATION_POLICY.displayName ?? ''))
      .toBeVisible();

    expect(
      server.role(ROLE.name)?.policies?.map((p) => p.fullyQualifiedName)
    ).toEqual([
      DATA_CONSUMER_POLICY.fullyQualifiedName,
      DATA_STEWARD_POLICY.fullyQualifiedName,
      ORGANIZATION_POLICY.fullyQualifiedName,
    ]);
  });

  test('removes policies but keeps the last one', async () => {
    const server = serveAccessControl({ roles: [ROLE] });
    await mount(
      roleUrl(ROLE),
      policyLink(DATA_STEWARD_POLICY.displayName ?? '')
    );
    await removePolicy(
      DATA_STEWARD_POLICY.displayName ?? '',
      ROLE.displayName ?? ''
    );

    await expect
      .element(policyLink(DATA_STEWARD_POLICY.displayName ?? ''))
      .not.toBeInTheDocument();

    await removePolicy(
      DATA_CONSUMER_POLICY.displayName ?? '',
      ROLE.displayName ?? ''
    );

    await expect
      .element(page.getByText('At least one policy is required in a role'))
      .toBeVisible();
    await expect
      .element(policyLink(DATA_CONSUMER_POLICY.displayName ?? ''))
      .toBeVisible();

    expect(
      server.role(ROLE.name)?.policies?.map((p) => p.fullyQualifiedName)
    ).toEqual([DATA_CONSUMER_POLICY.fullyQualifiedName]);
  });

  test('deletes a role opened from the list from its manage menu', async () => {
    const kept = role('Role-kept', 2, [DATA_CONSUMER_POLICY]);
    const server = serveAccessControl({ roles: [ROLE, kept] });
    await mount(ROLES_URL, roleLink(ROLE));
    await userEvent.click(roleLink(ROLE));
    const manage = page
      .getByTestId('role-details-container')
      .getByTestId('manage-button');
    await userEvent.click(manage);
    await userEvent.click(page.getByTestId('delete-button-title'));
    await userEvent.click(page.getByTestId('confirm-button'));

    await expect.poll(currentUrl).toBe(ROLES_URL);
    // The kept row marks the reloaded list as loaded.
    await expect.element(roleLink(kept)).toBeVisible();
    await expect.element(roleLink(ROLE)).not.toBeInTheDocument();

    expect(server.deletes).toHaveLength(1);
    expect(server.deletes[0]).toMatch(/^roles:Role-test\?.*hardDelete=true/);
  });
});
