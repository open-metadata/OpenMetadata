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

import { Button } from '@openmetadata/ui-core-components';
import { http, HttpResponse } from 'msw';
import { afterEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import ProfilePage from '../../../components/discovery/personal-space/Profile/ProfilePage';
import {
  AI_APP_MODE,
  DEFAULT_APP_MODE,
} from '../../../constants/appMode.constants';
import { ApplicationsContext } from '../../../context/ApplicationsProvider/ApplicationsContext';
import { Effect, Operation } from '../../../generated/entity/policies/policy';
import { useAppModeStore } from '../../../hooks/useAppMode';
import { ExtensionPointRegistry } from '../../../utils/ExtensionPointRegistry';
import {
  AccessControlActionContribution,
  AccessControlLandingSectionContribution,
  AccessControlServiceAgentTypeContribution,
  AccessControlViewContribution,
  EXTENSION_POINTS,
} from '../../../utils/ExtensionPointTypes';
import { openPicker } from '../entity-matrix/entityMatrix';
import { policy, serveAccessControl } from '../fixtures/accessControl';
import { serveSearch } from '../fixtures/paging';
import { ADMIN_USER } from '../fixtures/user';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { suiteTimeout } from '../timeouts';

const service = policy('Manage', 1, {
  rules: [
    {
      name: 'Service',
      resources: ['databaseService'],
      operations: [Operation.All],
      effect: Effect.Allow,
    },
    {
      name: 'Agents',
      condition: "matchAnyServiceEntityType('databaseService')",
      resources: ['ingestionPipeline'],
      operations: [Operation.All],
      effect: Effect.Allow,
    },
  ],
});

const mount = async (path = '', populated = true) => {
  const server = serveAccessControl({ policies: [service] });
  worker.use(
    http.get('/api/v1/users/loggedInUser', () => HttpResponse.json(ADMIN_USER)),
    http.get('/api/v1/users/name/:name', () => HttpResponse.json(ADMIN_USER))
  );
  const extensionRegistry = new ExtensionPointRegistry();
  if (populated) {
    extensionRegistry.contribute<AccessControlLandingSectionContribution>({
      extensionPointId: EXTENSION_POINTS.ACCESS_CONTROL_LANDING_SECTIONS,
      data: {
        key: 'launch',
        component: ({ onNavigate }) => (
          <Button
            onPress={() => onNavigate('plan', { prompt: 'manage Finance' })}>
            Open plan
          </Button>
        ),
      },
    });
    extensionRegistry.contribute<AccessControlViewContribution>({
      extensionPointId: EXTENSION_POINTS.ACCESS_CONTROL_VIEWS,
      data: {
        key: 'plan',
        titleKey: 'label.automation',
        component: ({ context }) => (
          <span>
            {context?.prompt ??
              context?.question?.checks[0]?.assetFqn ??
              'New plan'}
          </span>
        ),
      },
    });
    extensionRegistry.contribute<AccessControlActionContribution>({
      extensionPointId: EXTENSION_POINTS.ACCESS_CONTROL_ACTIONS,
      data: {
        key: 'fix',
        placement: 'debugger-result',
        component: ({ context, onNavigate }) => (
          <Button onPress={() => onNavigate('plan', context)}>
            {'Resolve ' + context?.result?.saved.decision}
          </Button>
        ),
      },
    });
    for (const placement of ['roles', 'policies'] as const) {
      extensionRegistry.contribute<AccessControlActionContribution>({
        extensionPointId: EXTENSION_POINTS.ACCESS_CONTROL_ACTIONS,
        data: {
          key: placement,
          placement,
          component: ({ onNavigate }) => (
            <Button onPress={() => onNavigate('plan')}>
              {'Plan ' + placement}
            </Button>
          ),
        },
      });
    }
    extensionRegistry.contribute<AccessControlServiceAgentTypeContribution>({
      extensionPointId: EXTENSION_POINTS.ACCESS_CONTROL_SERVICE_AGENT_TYPES,
      data: { key: 'aiAutomation', labelKey: 'label.automation' },
    });
  }
  useAppModeStore.setState({ currentMode: AI_APP_MODE });
  await renderApp('/my-data#access-control' + path, ADMIN_USER, {
    router: (
      <ApplicationsContext.Provider
        value={{
          applications: [],
          isLoading: false,
          plugins: [],
          extensionRegistry,
          contributionsVersion: 1,
          contributionsReady: true,
          getContributions: (id) => extensionRegistry.getContributions(id),
        }}>
        <ProfilePage />
      </ApplicationsContext.Provider>
    ),
  });

  return server;
};

const header = () => page.getByTestId('profile-content-header');
const launch = () => page.getByRole('button', { name: 'Open plan' });
const landing = () => page.getByTestId('access-control-landing');

describe('Access control extensions', suiteTimeout(90000), () => {
  const wasDark = document.documentElement.classList.contains('dark-mode');

  afterEach(() => {
    document.documentElement.classList.toggle('dark-mode', wasDark);
  });

  test('falls back to the built-in cards for an unregistered section', async () => {
    await mount('/section/plan', false);

    await expect.element(landing()).toBeVisible();
    expect(landing().getByRole('button').all()).toHaveLength(4);
    await expect.element(launch()).not.toBeInTheDocument();
  });

  test('opens the view from the keyboard and clears private context when leaving AI', async () => {
    await mount();

    await expect.element(launch()).toBeVisible();
    expect(
      launch().element().compareDocumentPosition(landing().element()) &
        Node.DOCUMENT_POSITION_FOLLOWING
    ).toBeTruthy();

    launch().element().focus();
    await userEvent.keyboard('{Enter}');

    await expect.element(page.getByText('manage Finance')).toBeVisible();
    await expect
      .poll(() => window.location.hash)
      .toBe('#access-control/section/plan');
    await expect.element(header()).toHaveTextContent('Automation');
    await expect.element(landing()).not.toBeInTheDocument();

    useAppModeStore.setState({ currentMode: DEFAULT_APP_MODE });

    await expect
      .element(page.getByText('manage Finance'))
      .not.toBeInTheDocument();
    await expect.element(header()).not.toHaveTextContent('Automation');

    useAppModeStore.setState({ currentMode: AI_APP_MODE });

    await expect.element(page.getByText('New plan')).toBeVisible();

    await userEvent.click(
      header().getByRole('link', { name: 'Access Control', exact: true })
    );

    await expect.element(landing()).toBeVisible();
    await expect.poll(() => window.location.hash).toBe('#access-control');
  });

  test.each(['roles', 'policies'])(
    'keeps Add and renders only the matching %s action',
    async (kind) => {
      await mount('/' + kind);

      await expect
        .element(
          header().getByTestId(kind === 'roles' ? 'add-role' : 'add-policy')
        )
        .toBeVisible();

      expect(
        header().getByRole('button', { name: /Plan / }).all()
      ).toHaveLength(1);

      await userEvent.click(
        header().getByRole('button', { name: 'Plan ' + kind })
      );

      await expect.element(page.getByText('New plan')).toBeVisible();
      await expect
        .element(header().getByRole('button', { name: /Plan / }))
        .not.toBeInTheDocument();
    }
  );

  test('passes the evaluated question to a result action without exposing the asset in the hash', async () => {
    serveSearch('user', []);
    serveSearch('team', [{ name: 'Growth' }]);
    serveSearch('all', [
      { entityType: 'table', fullyQualifiedName: 'prod.sales' },
    ]);
    worker.use(
      http.get('/api/v1/teams', () =>
        HttpResponse.json({
          data: [{ name: 'Growth', userCount: 2 }],
          paging: { total: 1 },
        })
      ),
      http.get('/api/v1/permissions/debug/team/Growth', () =>
        HttpResponse.json({ directRoles: [], teamPermissions: [] })
      ),
      http.post('/api/v1/permissions/debug/evaluate', () =>
        HttpResponse.json({
          results: [
            {
              principal: { name: 'Growth', type: 'team' },
              check: {
                resource: 'table',
                assetFqn: 'prod.sales',
                operation: 'ViewAll',
              },
              members: [],
              membersChecked: 0,
              membersTotal: 0,
              saved: { decision: 'Deny', reason: 'NoRule' },
            },
          ],
        })
      )
    );
    await mount('/permission-debugger');
    const action = page.getByRole('button', { name: 'Resolve Deny' });
    const question = page.getByTestId('debugger-question');

    await expect.element(question).toBeVisible();
    await expect.element(action).not.toBeInTheDocument();

    await question
      .getByRole('combobox', { name: 'Can this team or person' })
      .fill('Growth');

    await expect
      .element(page.getByRole('option', { name: /Growth/ }))
      .toBeVisible();

    await userEvent.keyboard('{ArrowDown}{Enter}');
    await question
      .getByRole('combobox', { name: 'On this asset' })
      .fill('sales');

    await expect
      .element(page.getByRole('option', { name: /prod.sales/ }))
      .toBeVisible();

    await userEvent.keyboard('{ArrowDown}{Enter}');
    await openPicker(
      question.getByRole('button', { name: /Do this/i }),
      page.getByRole('option', { name: 'View All' })
    );
    await userEvent.click(page.getByRole('option', { name: 'View All' }));

    await expect.element(page.getByTestId('debugger-verdict')).toBeVisible();
    await expect.element(action).toBeVisible();

    await userEvent.click(action);

    await expect
      .element(page.getByText('prod.sales', { exact: true }))
      .toBeVisible();
    expect(window.location.hash).toBe('#access-control/section/plan');
  });

  test('only adds a selected agent resource and reopens the pair in the same rule editor', async () => {
    const server = await mount('/policies/Manage/rules/Service/edit');
    document.documentElement.classList.add('dark-mode');
    const extra = page.getByRole('checkbox', {
      name: 'Automation',
      exact: true,
    });

    await expect.element(extra).toBeInTheDocument();
    await expect.element(extra).not.toBeChecked();

    extra.element().focus();
    await userEvent.keyboard(' ');
    await userEvent.click(page.getByTestId('save-rule'));

    await expect
      .poll(() => server.patches)
      .toEqual([
        {
          target: 'policies:Manage',
          ops: [
            { op: 'add', path: '/rules/1/resources/1', value: 'aiAutomation' },
          ],
        },
      ]);

    await userEvent.click(page.getByTestId('edit-rule-Service'));

    await expect.element(extra).toBeChecked();

    extra.element().focus();
    await userEvent.keyboard(' ');
    await userEvent.click(page.getByTestId('save-rule'));

    await expect
      .poll(() => server.patches.at(-1)?.ops)
      .toEqual([{ op: 'remove', path: '/rules/1/resources/1' }]);
  });
});
