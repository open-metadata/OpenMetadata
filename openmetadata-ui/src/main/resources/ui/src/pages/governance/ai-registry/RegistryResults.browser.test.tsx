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

import { expect, it } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import {
  AI_APP_MODE,
  DEFAULT_APP_MODE,
} from '../../../constants/appMode.constants';
import type { User } from '../../../generated/entity/teams/user';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useAppModeStore } from '../../../hooks/useAppMode';
import { named } from '../../../test/browser/fixtures/entities';
import { serveConcurrentApprovalTasks } from '../../../test/browser/fixtures/registryReviewTasks';
import { ADMIN_USER } from '../../../test/browser/fixtures/user';
import { currentUrl, renderWithApp } from '../../../test/browser/renderWithApp';
import type { RegistryRow } from './RegistryBrowse.utils';
import RegistryResults from './RegistryResults';

const skill = {
  ...named('review-skill', 1),
  entityType: 'aiSkill',
  status: 'In Review',
} satisfies RegistryRow;

const reviewer = { ...ADMIN_USER, id: 'registry-reviewer', isAdmin: false };
const renderTable = async (
  assignees = [{ id: reviewer.id, type: 'user' }],
  user: User = reviewer
) => {
  useApplicationStore.setState({ currentUser: user });
  const { registryTask } = serveConcurrentApprovalTasks(
    {
      id: skill.id,
      type: skill.entityType,
    },
    assignees
  );
  const { container } = await renderWithApp(
    <RegistryResults rows={[skill]} view="table" />,
    {
      path: '/ai-registry',
      url: '/ai-registry',
    }
  );

  return { container, task: registryTask };
};

const taskPath = `/ai-registry/aiSkill/${skill.fullyQualifiedName}/activity_feed/tasks?taskId=`;

it.each([DEFAULT_APP_MODE, AI_APP_MODE])(
  'opens the asset review task on click in %s mode',
  async (mode) => {
    useAppModeStore.getState().setMode(mode);
    const { task } = await renderTable();

    await page.getByRole('link', { name: 'Review', exact: true }).click();

    await expect.poll(currentUrl).toBe(taskPath + task.id);
  }
);

it('opens the focused review link with Enter', async () => {
  const { task } = await renderTable();
  const link = page.getByRole('link', { name: 'Review', exact: true });

  await expect.element(link).toBeVisible();

  await userEvent.tab();
  await userEvent.keyboard('{ArrowRight}{End}');

  await expect.element(link).toHaveFocus();

  await userEvent.keyboard('{Enter}');

  await expect.poll(currentUrl).toBe(taskPath + task.id);
});

it('keeps the registry open when modifier-clicking the review link', async () => {
  const { container, task } = await renderTable();
  const link = page.getByRole('link', { name: 'Review', exact: true });

  await expect.element(link).toHaveAttribute('href', taskPath + task.id);

  // Observe the click after React handles it. Booting the app in another tab
  // would unregister the mock service worker shared by the remaining tests.
  let browserWouldNavigate = false;
  container.addEventListener(
    'click',
    (event) => {
      browserWouldNavigate = !event.defaultPrevented;
      event.preventDefault();
    },
    { once: true }
  );
  await link.click({ modifiers: ['ControlOrMeta'] });

  expect(browserWouldNavigate).toBe(true);
  expect(currentUrl()).toBe('/ai-registry');
});

it.each(['asset name', 'status cell'])(
  'opens the registry asset when clicking its %s',
  async (target) => {
    await renderTable();
    const item =
      target === 'asset name'
        ? page.getByRole('link', { name: skill.displayName })
        : page.getByRole('gridcell', { name: /In Review/ });

    await item.click();

    await expect
      .poll(currentUrl)
      .toBe('/ai-registry/aiSkill/' + skill.fullyQualifiedName);
  }
);

it('hides Review from an unassigned administrator while retaining the request attribution', async () => {
  await renderTable([{ id: reviewer.id, type: 'user' }], ADMIN_USER);

  await expect.element(page.getByText(/Sara Chen/)).toBeVisible();
  await expect
    .element(page.getByRole('link', { name: 'Review', exact: true }))
    .not.toBeInTheDocument();
});

it('shows Review to a member of the assigned reviewer team', async () => {
  const team = { id: 'governance-team', type: 'team' };
  const { task } = await renderTable([team], {
    ...ADMIN_USER,
    isAdmin: false,
    teams: [team],
  });

  await expect
    .element(page.getByRole('link', { name: 'Review', exact: true }))
    .toHaveAttribute('href', taskPath + task.id);
});
