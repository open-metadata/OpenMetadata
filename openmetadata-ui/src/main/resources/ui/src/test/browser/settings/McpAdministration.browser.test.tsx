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
 * The MCP app's admin page, `/settings/apps/McpApplication`: the Configuration
 * tab saves the `mcpConfiguration` setting through `/system/mcp/config`, and
 * the Registered MCP clients tab pages the OAuth clients and revokes their
 * tokens or the client itself. That the server honours the setting (MCP off,
 * registration off) is McpAvailabilityIT's; that only an admin may list and
 * remove clients is McpOAuthClientIT's.
 */
import { http, HttpResponse } from 'msw';
import { beforeEach, describe, expect, test } from 'vitest';
import { cleanup } from 'vitest-browser-react';
import { page, userEvent } from 'vitest/browser';
import {
  ConnectionKind,
  MCPConnection,
} from '../../../generated/api/mcp/mcpConnection';
import { OauthClient } from '../../../generated/api/mcp/oauthClient';
import { MCPConfiguration } from '../../../generated/configuration/mcpConfiguration';
import { App, ScheduleType } from '../../../generated/entity/applications/app';
import { ADMIN, servePersona } from '../fixtures/personas';
import { worker } from '../msw';
import { renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { dataRetentionApp, serveApps } from './applications';
import { serveNoSettingsSource } from './platformSettings';
import { renderSettings, resetSettingsModalAfterEach } from './settingsModal';

resetSettingsModalAfterEach();

const ROUTE = '/settings/apps/McpApplication';

const mcpApp = (): App => ({
  ...dataRetentionApp(),
  id: 'app-mcp',
  name: 'McpApplication',
  fullyQualifiedName: 'McpApplication',
  displayName: 'MCP Server',
  // As McpApplication.json seeds it: no schedule and no app configuration.
  scheduleType: ScheduleType.NoSchedule,
  allowConfiguration: false,
  appConfiguration: {},
  appSchedule: undefined,
});

/** `/system/mcp/config` as the server keeps it: GET the stored value, PUT replaces it. */
const serveMcpConfig = (initial: MCPConfiguration) => {
  const state = { value: initial, puts: [] as MCPConfiguration[] };
  worker.use(
    http.get('/api/v1/system/mcp/config', () => HttpResponse.json(state.value)),
    http.put('/api/v1/system/mcp/config', async ({ request }) => {
      state.value = (await request.json()) as MCPConfiguration;
      state.puts.push(state.value);

      return HttpResponse.json(state.value);
    }),
    http.get('/api/v1/system/mcp/tools', () =>
      HttpResponse.json(['search_metadata', 'get_entity_details'])
    )
  );

  return state;
};

const client = (i: number): OauthClient => ({
  clientId: `client-${String(i).padStart(3, '0')}`,
  clientName: `MCP client ${i}`,
  redirectUris: ['http://127.0.0.1:8123/callback'],
  issuedAt: 1_700_000_000_000,
  activeAccessTokens: 1,
  activeRefreshTokens: 1,
});

/**
 * `/mcp/clients` keyset-paged by `after` (the last client id of the previous
 * page) with the total count, and the two DELETEs, recording each `after` and
 * each deleted path.
 */
const serveClients = (count: number) => {
  let clients = Array.from({ length: count }, (_, i) => client(i + 1));
  const state = { afters: [] as string[], deletes: [] as string[] };
  worker.use(
    http.get('/api/v1/mcp/clients', ({ request }) => {
      const params = new URL(request.url).searchParams;
      const after = params.get('after') ?? '';
      const limit = Number(params.get('limit'));
      state.afters.push(after);
      const start = after
        ? clients.findIndex(({ clientId }) => clientId === after) + 1
        : 0;

      const data = clients.slice(start, start + limit);
      const hasMore = start + limit < clients.length;

      return HttpResponse.json({
        data,
        paging: {
          after: hasMore ? data.at(-1)?.clientId : undefined,
          total: clients.length,
        },
      });
    }),
    http.delete('/api/v1/mcp/clients/:id/tokens', ({ request, params }) => {
      state.deletes.push(new URL(request.url).pathname);
      clients = clients.map((item) =>
        item.clientId === params.id
          ? { ...item, activeAccessTokens: 0, activeRefreshTokens: 0 }
          : item
      );

      return new HttpResponse(null, { status: 204 });
    }),
    http.delete('/api/v1/mcp/clients/:id', ({ request, params }) => {
      state.deletes.push(new URL(request.url).pathname);
      clients = clients.filter(({ clientId }) => clientId !== params.id);

      return new HttpResponse(null, { status: 204 });
    })
  );

  return state;
};

/**
 * `/mcp/connections` offset-paged, and the per-client revoke, which ends that
 * OAuth grant so the row leaves the next listing.
 */
const serveConnections = (extraCallers = 0, lastRows: MCPConnection[] = []) => {
  let connections: MCPConnection[] = [
    {
      userName: 'alice',
      kind: ConnectionKind.OAuth,
      clientId: 'client-001',
      clientName: 'Claude',
      connectedSince: 1_700_000_000_000,
      lastRefreshedAt: 1_700_000_100_000,
    },
    {
      userName: 'bob',
      kind: ConnectionKind.Unknown,
      clientName: 'Cursor',
      connectedSince: 1_700_000_000_000,
      lastUsed: 1_700_000_050_000,
      calls: 1,
      hasPersonalAccessTokens: true,
    },
    ...Array.from({ length: extraCallers }, (_, index) => ({
      userName: `caller-${String(index).padStart(3, '0')}`,
      kind: ConnectionKind.Unknown,
      clientName: 'Cursor',
      connectedSince: 1_700_000_000_000,
      lastUsed: 1_700_000_050_000,
      calls: 1,
      hasPersonalAccessTokens: false,
    })),
    ...lastRows,
  ];
  const state = { deletes: [] as string[], offsets: [] as number[] };
  worker.use(
    http.get('/api/v1/mcp/connections', ({ request }) => {
      const params = new URL(request.url).searchParams;
      const offset = Number(params.get('offset'));
      state.offsets.push(offset);

      return HttpResponse.json({
        data: connections.slice(offset, offset + Number(params.get('limit'))),
        paging: { total: connections.length },
      });
    }),
    http.delete(
      '/api/v1/mcp/connections/:user/clients/:client',
      ({ request, params }) => {
        state.deletes.push(new URL(request.url).pathname);
        connections = connections.filter(
          ({ userName, clientId }) =>
            userName !== params.user || clientId !== params.client
        );

        return new HttpResponse(null, { status: 204 });
      }
    )
  );

  return state;
};

const mcpSwitch = (name: string) =>
  page.getByRole('switch', { name, exact: true });

/** The visual track covers the input, so toggle it as a keyboard user would. */
const toggle = async (name: string) => {
  (mcpSwitch(name).element() as HTMLElement).focus();
  await userEvent.keyboard(' ');
};

const openMcpApp = async () => {
  await renderApp(ROUTE);
  const tab = page.getByRole('tab', { name: 'Configuration', exact: true });

  await expect.element(tab, { timeout: scaled(60_000) }).toBeVisible();

  await userEvent.click(tab);

  await expect
    .element(mcpSwitch('Enable MCP Server'), { timeout: scaled(60_000) })
    .toBeVisible();
};

const save = () =>
  userEvent.click(page.getByRole('button', { name: 'Save', exact: true }));

const remount = async () => {
  await cleanup();
  await openMcpApp();
};

const STORED: MCPConfiguration = {
  enabled: true,
  dynamicClientRegistrationEnabled: true,
  allowLoopbackRedirects: true,
  allowedRedirectHosts: [],
  // Not on the form: a save must carry it back, since the PUT replaces the setting.
  connectionTimeout: 30,
} as MCPConfiguration;

describe('MCP administration', suiteTimeout(180_000), () => {
  beforeEach(() => {
    servePersona(ADMIN);
    serveNoSettingsSource();
    serveApps([mcpApp()]);
  });

  test('turning the server off saves enabled=false with the rest of the setting, and stays off', async () => {
    const config = serveMcpConfig(STORED);
    await openMcpApp();

    await expect.element(mcpSwitch('Enable MCP Server')).toBeChecked();

    await toggle('Enable MCP Server');

    await expect.element(mcpSwitch('Enable MCP Server')).not.toBeChecked();

    await save();

    await expect.poll(() => config.puts).toHaveLength(1);
    expect(config.puts[0]).toMatchObject({
      ...STORED,
      enabled: false,
    });

    await remount();

    await expect.element(mcpSwitch('Enable MCP Server')).not.toBeChecked();
  });

  test('turning dynamic client registration off saves it, and stays off', async () => {
    const config = serveMcpConfig(STORED);
    await openMcpApp();
    await toggle('Allow Dynamic Client Registration');
    await save();

    await expect.poll(() => config.puts).toHaveLength(1);
    expect(config.puts[0]).toMatchObject({
      enabled: true,
      dynamicClientRegistrationEnabled: false,
    });

    await remount();

    await expect.element(mcpSwitch('Enable MCP Server')).toBeChecked();
    await expect
      .element(mcpSwitch('Allow Dynamic Client Registration'))
      .not.toBeChecked();
  });

  test('the AI-mode settings dialog shows Connections, and revoking one user on one client removes the row', async () => {
    serveMcpConfig(STORED);
    const connections = serveConnections();
    await renderSettings('applications/McpApplication');
    const tab = page.getByRole('tab', { name: 'Connections', exact: true });

    await expect.element(tab, { timeout: scaled(60_000) }).toBeVisible();
    await expect
      .element(page.getByRole('tab', { name: 'Registered MCP clients' }))
      .toBeVisible();

    await userEvent.click(tab);
    const alice = page
      .getByRole('grid', { name: 'Connections' })
      .getByRole('row')
      .filter({ hasText: 'alice' });

    await expect.element(alice).toHaveTextContent('Claude');

    await userEvent.click(alice.getByTestId('connection-actions'));
    await userEvent.click(
      page.getByRole('menuitem', { name: 'Revoke access', exact: true })
    );
    await userEvent.click(
      page
        .getByRole('dialog')
        .filter({ hasText: 'Revoke the access of alice through Claude?' })
        .getByRole('button', { name: 'Revoke', exact: true })
    );

    await expect.poll(() => connections.deletes).toHaveLength(1);
    expect(connections.deletes[0]).toBe(
      '/api/v1/mcp/connections/alice/clients/client-001'
    );
    await expect.element(alice).not.toBeInTheDocument();
  });

  test('pages through Connections on the app page', async () => {
    serveMcpConfig(STORED);
    const connections = serveConnections(60);
    await openMcpApp();
    await userEvent.click(
      page.getByRole('tab', { name: 'Connections', exact: true })
    );
    const grid = page.getByRole('grid', { name: 'Connections' });

    await expect.element(grid.getByText('alice')).toBeVisible();

    await userEvent.click(
      page.getByRole('button', { name: 'Next', exact: true })
    );

    await expect
      .poll(() => connections.offsets.some((offset) => offset > 0))
      .toBe(true);
    await expect.element(grid.getByText('alice')).not.toBeInTheDocument();
  });

  test('pages through Connections in the settings dialog', async () => {
    serveMcpConfig(STORED);
    const connections = serveConnections(60);
    await renderSettings('applications/McpApplication');
    const tab = page.getByRole('tab', { name: 'Connections', exact: true });

    await expect.element(tab, { timeout: scaled(60_000) }).toBeVisible();

    await userEvent.click(tab);
    const grid = page.getByRole('grid', { name: 'Connections' });

    await expect.element(grid.getByText('alice')).toBeVisible();

    await userEvent.click(
      page.getByRole('button', { name: 'Next', exact: true })
    );

    await expect
      .poll(() => connections.offsets.some((offset) => offset > 0))
      .toBe(true);
    await expect.element(grid.getByText('alice')).not.toBeInTheDocument();
  });

  test('Back from a bot opened on page two returns to that Connections page', async () => {
    serveMcpConfig(STORED);
    // Row 27 of 27: on page two at either page size, 15 or 25.
    serveConnections(24, [
      {
        userName: 'ingestion-bot',
        kind: ConnectionKind.Bot,
        botName: 'ingestion-bot',
        clientName: 'python-requests',
        connectedSince: 1_700_000_000_000,
        lastUsed: 1_700_000_050_000,
        calls: 3,
      },
    ]);
    await renderSettings('applications/McpApplication');
    const tab = page.getByRole('tab', { name: 'Connections', exact: true });

    await expect.element(tab, { timeout: scaled(60_000) }).toBeVisible();

    await userEvent.click(tab);
    await userEvent.click(
      page.getByRole('button', { name: 'Next', exact: true })
    );
    const manageBot = page.getByRole('button', {
      name: 'Manage ingestion-bot',
      exact: true,
    });
    await userEvent.click(manageBot);

    await expect.element(manageBot).not.toBeInTheDocument();

    window.history.back();

    await expect
      .element(page.getByRole('tab', { name: 'Connections', exact: true }))
      .toHaveAttribute('aria-selected', 'true');
    await expect.element(manageBot).toBeVisible();
  });

  test('revokes one user on one client from the Connections tab, and the row leaves', async () => {
    serveMcpConfig(STORED);
    const connections = serveConnections();
    await openMcpApp();
    await userEvent.click(
      page.getByRole('tab', { name: 'Connections', exact: true })
    );
    const table = page.getByRole('grid', { name: 'Connections' });
    const alice = table.getByRole('row').filter({ hasText: 'alice' });

    await expect.element(alice).toHaveTextContent('Claude');
    await expect
      .element(
        table
          .getByRole('row')
          .filter({ hasText: 'bob' })
          .getByTestId('connection-actions')
      )
      .toBeVisible();
    await expect.element(alice).toHaveTextContent('Last token refresh');

    await userEvent.click(alice.getByTestId('connection-actions'));
    await userEvent.click(
      page.getByRole('menuitem', { name: 'Revoke access', exact: true })
    );

    await expect
      .element(page.getByRole('dialog'))
      .toHaveTextContent('Revoke the access of alice through Claude?');

    await userEvent.click(
      page
        .getByRole('dialog')
        .getByRole('button', { name: 'Revoke', exact: true })
    );

    await expect.poll(() => connections.deletes).toHaveLength(1);
    expect(connections.deletes[0]).toBe(
      '/api/v1/mcp/connections/alice/clients/client-001'
    );
    await expect.element(alice).not.toBeInTheDocument();
    // Every load, the reload after the revoke included, starts from the first page.
    expect(new Set(connections.offsets)).toEqual(new Set([0]));
  });

  test('pages to a client, revokes its tokens, then removes it after a cancelled first try', async () => {
    serveMcpConfig(STORED);
    const clients = serveClients(30);
    const target = client(28);
    await openMcpApp();
    await userEvent.click(
      page.getByRole('tab', { name: 'Registered MCP clients', exact: true })
    );
    const table = page.getByRole('grid', { name: 'Registered MCP clients' });
    const row = table.getByRole('row').filter({ hasText: target.clientName });

    await expect
      .element(table.getByText('MCP client 1', { exact: true }))
      .toBeVisible();
    await expect
      .element(page.getByTestId('page-indicator'))
      .toHaveTextContent('Page 1 of 2');

    expect(row.query()).toBeNull();

    await userEvent.click(
      page.getByRole('button', { name: 'Next', exact: true })
    );

    await expect.element(row).toHaveTextContent(target.clientId ?? '');

    // The next page starts after the last client of the first.
    expect(clients.afters).toEqual(['', 'client-025']);

    await userEvent.click(
      row.getByRole('button', { name: 'Revoke tokens', exact: true })
    );
    await userEvent.click(
      page
        .getByRole('dialog')
        .getByRole('button', { name: 'Revoke', exact: true })
    );

    await expect.element(page.getByRole('dialog')).not.toBeInTheDocument();

    expect(clients.deletes).toEqual([
      `/api/v1/mcp/clients/${target.clientId}/tokens`,
    ]);
    // Revoking reloads the list from its first page.
    await expect.poll(() => clients.afters.at(-1)).toBe('');

    await userEvent.click(
      page.getByRole('button', { name: 'Next', exact: true })
    );
    await userEvent.click(
      row.getByRole('button', { name: 'Remove client', exact: true })
    );

    await expect
      .element(page.getByRole('dialog'))
      .toHaveTextContent(target.clientId ?? '');

    await userEvent.click(
      page
        .getByRole('dialog')
        .getByRole('button', { name: 'Cancel', exact: true })
    );

    await expect.element(page.getByRole('dialog')).not.toBeInTheDocument();
    await expect.element(row).toBeVisible();

    expect(clients.deletes).toHaveLength(1);

    await userEvent.click(
      row.getByRole('button', { name: 'Remove client', exact: true })
    );
    await userEvent.click(
      page
        .getByRole('dialog')
        .getByRole('button', { name: 'Revoke', exact: true })
    );

    await expect.poll(() => clients.deletes).toHaveLength(2);
    expect(clients.deletes[1]).toBe(`/api/v1/mcp/clients/${target.clientId}`);

    await userEvent.click(
      page.getByRole('button', { name: 'Next', exact: true })
    );

    await expect
      .element(table.getByText('MCP client 30', { exact: true }))
      .toBeVisible();
    await expect.element(row).not.toBeInTheDocument();
  });
});
