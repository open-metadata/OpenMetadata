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
import { page, userEvent } from 'vitest/browser';
import { TeamType } from '../../../generated/entity/teams/team';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { childTeam, serveTeamTree } from '../fixtures/teams';
import { networkIdle } from '../network';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';

const BU = childTeam('pw_bu', TeamType.BusinessUnit, undefined, 1);
const DIVISION = childTeam('pw_division', TeamType.Division, undefined, 2);
const DEPARTMENT = childTeam(
  'pw_department',
  TeamType.Department,
  undefined,
  3
);
const GROUP = childTeam('pw_group', TeamType.Group, undefined, 4);
const ALL = [BU, DIVISION, DEPARTMENT, GROUP];

const row = (name: string) => page.getByCSS(`[data-row-key="${name}"]`);

const mountHierarchy = async (teams = ALL) => {
  const server = serveTeamTree(teams);
  // The app's toast host (AppContainer) is outside the router renderApp mounts.
  await renderApp('/settings/members/teams/Organization', undefined, {
    wrap: (app) => (
      <>
        <ToastProvider />
        {app}
      </>
    ),
  });

  await expect.element(row(BU.name), { timeout: scaled(60_000) }).toBeVisible();

  return server;
};

const drag = (from: string, to: string) =>
  userEvent.dragAndDrop(
    row(from).getByCSS('.drag-icon'),
    // The toolbar sits inside the root DropZone but outside the grid, so a
    // drop there moves the team to the root.
    to === 'root' ? page.getByTestId('table-toolbar') : row(to)
  );

const confirmMove = async (from: string, to: string) => {
  const modal = page.getByTestId('confirmation-modal');

  await expect
    .element(modal)
    .toHaveTextContent(
      `Click on Confirm if you’d like to move ${from} team under ${to} team.`
    );

  await userEvent.click(
    modal.getByRole('button', { name: 'Confirm', exact: true })
  );

  await expect.element(modal).not.toBeInTheDocument();
};

describe('Teams hierarchy › drag and drop', suiteTimeout(150_000), () => {
  // The toast queue is module state: a refusal toast left over from one test
  // would sit over the rows the next test drops on.
  afterEach(() => {
    toastQueue.visibleToasts.forEach(({ key }) => toastQueue.close(key));
  });

  test.each(
    [
      [BU, GROUP],
      [DIVISION, GROUP],
      [DEPARTMENT, GROUP],
      [BU, DEPARTMENT],
      [DIVISION, DEPARTMENT],
      [BU, DIVISION],
    ].map(([from, to]) => [from.teamType, to.teamType, from, to] as const)
  )('refuses to move a %s under a %s', async (_, __, from, to) => {
    const server = await mountHierarchy();
    await drag(from.name, to.name);

    await expect
      .element(
        page.getByText(
          `You cannot move to this team as Team Type ${from.teamType} can't be ${to.teamType} children`
        )
      )
      .toBeVisible();

    await networkIdle();

    expect(server.patches).toEqual([]);
    expect(page.getByTestId('confirmation-modal').query()).toBeNull();
  });

  test.each([BU, DIVISION, DEPARTMENT])(
    'moves a Group under a $teamType after confirmation',
    async (target) => {
      const server = await mountHierarchy();
      await drag(GROUP.name, target.name);
      await confirmMove(GROUP.name, target.name);

      await expect.poll(() => server.parentOf(GROUP.name)).toBe(target.name);
      // The refreshed root list no longer has it; it shows under its new parent.
      await expect.element(row(GROUP.name)).not.toBeInTheDocument();

      await userEvent.click(row(target.name).getByTestId('expand-icon'));

      await expect.element(row(GROUP.name)).toBeVisible();
    }
  );

  test('moves a nested team to the root when dropped on the toolbar', async () => {
    const nested = childTeam(GROUP.name, TeamType.Group, BU, 4);
    const server = await mountHierarchy([BU, DIVISION, DEPARTMENT, nested]);
    await userEvent.click(row(BU.name).getByTestId('expand-icon'));

    await expect.element(row(GROUP.name)).toBeVisible();

    await drag(GROUP.name, 'root');
    await confirmMove(GROUP.name, 'Organization');

    await expect.poll(() => server.parentOf(GROUP.name)).toBe('Organization');
    // Its old parent has no children left to expand.
    await expect
      .element(row(BU.name).getByTestId('expand-icon'))
      .not.toBeInTheDocument();
    await expect.element(row(GROUP.name)).toBeVisible();
  });

  test('cancelling the confirmation leaves the team where it was', async () => {
    const server = await mountHierarchy();
    await drag(GROUP.name, BU.name);
    const modal = page.getByTestId('confirmation-modal');

    await expect.element(modal).toBeVisible();

    await userEvent.click(modal.getByRole('button', { name: 'Cancel' }));

    await expect.element(modal).not.toBeInTheDocument();

    await networkIdle();

    expect(server.patches).toEqual([]);
  });
});
