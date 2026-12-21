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
import { ComponentProps, useState } from 'react';

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import {
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { NO_DATA_PLACEHOLDER } from '../../../../../constants/constants';
import {
  ConnectionKind,
  MCPConnection,
} from '../../../../../generated/api/mcp/mcpConnection';
import {
  getMcpConnections,
  revokeMcpUserClientGrant,
  revokeMcpUserGrants,
} from '../../../../../rest/mcpConfigAPI';
import { revokeAccessToken } from '../../../../../rest/userAPI';
import { showSuccessToast } from '../../../../../utils/ToastUtils';
import McpConnectionsTable from './McpConnectionsTable';

jest.mock('../../../../../rest/mcpConfigAPI', () => ({
  getMcpConnections: jest.fn(),
  revokeMcpUserClientGrant: jest.fn(),
  revokeMcpUserGrants: jest.fn(),
}));
jest.mock('../../../../../rest/userAPI', () => ({
  revokeAccessToken: jest.fn(),
}));
jest.mock('../../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));
jest.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string, params?: Record<string, string>) =>
      params ? `${key} ${Object.values(params).join(' ')}` : key,
  }),
}));

const oauth: MCPConnection = {
  userName: 'alice',
  kind: ConnectionKind.OAuth,
  clientId: 'client-1',
  clientName: 'Claude',
  connectedSince: 1_700_000_000_000,
  lastRefreshedAt: 1_700_000_100_000,
};
const personWithTokens: MCPConnection = {
  userName: 'bob',
  kind: ConnectionKind.Unknown,
  clientName: 'Cursor',
  connectedSince: 1_700_000_000_000,
  lastUsed: 1_700_000_200_000,
  calls: 7,
  hasPersonalAccessTokens: true,
};
const personWithoutTokens: MCPConnection = {
  ...personWithTokens,
  userName: 'dave',
  hasPersonalAccessTokens: false,
};
const bot: MCPConnection = {
  userName: 'slack-bot-user',
  kind: ConnectionKind.Bot,
  botName: 'slack-bot',
  connectedSince: 1_700_000_000_000,
  lastUsed: 1_700_000_300_000,
  calls: 2,
};
const list = jest.mocked(getMcpConnections);
const page = (data: MCPConnection[]) => ({
  data,
  paging: { total: data.length },
});
type TableProps = Omit<ComponentProps<typeof McpConnectionsTable>, 'paging'>;

// The caller owns the page; this stands in for usePaging or the settings hash.
const PagedTable = ({
  startPage = 1,
  ...props
}: TableProps & { startPage?: number }) => {
  const [currentPage, setCurrentPage] = useState(startPage);
  const [pageSize, setPageSize] = useState(25);

  return (
    <McpConnectionsTable
      paging={{
        currentPage,
        pageSize,
        handlePageChange: setCurrentPage,
        handlePageSizeChange: setPageSize,
      }}
      {...props}
    />
  );
};

const renderTable = (props: TableProps = {}, startPage = 1) =>
  render(
    <MemoryRouter>
      <QueryClientProvider
        client={
          new QueryClient({
            defaultOptions: { queries: { retry: false, gcTime: 0 } },
          })
        }>
        <PagedTable {...props} startPage={startPage} />
      </QueryClientProvider>
    </MemoryRouter>
  );

const rowOf = async (text: string) =>
  (await screen.findByText(text)).closest('tr') as HTMLElement;

const chooseAction = async (row: HTMLElement, action: string) => {
  fireEvent.click(within(row).getByTestId('connection-actions'));
  fireEvent.click(await screen.findByRole('menuitem', { name: action }));
};

const confirmIn = async () =>
  fireEvent.click(
    within(await screen.findByRole('dialog')).getByRole('button', {
      name: 'label.revoke',
    })
  );

describe('McpConnectionsTable', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    list.mockResolvedValue(
      page([oauth, personWithTokens, personWithoutTokens, bot])
    );
  });

  it('shows a loader until the first page arrives', async () => {
    list.mockReturnValue(new Promise(() => undefined));
    renderTable();

    expect(await screen.findByTestId('loader')).toBeInTheDocument();
    expect(screen.queryByText('alice')).not.toBeInTheDocument();
  });

  it('says no one is connected when the page is empty', async () => {
    list.mockResolvedValue(page([]));
    renderTable();

    expect(await screen.findByText('message.mcp-no-connections')).toBeVisible();
  });

  it('shows an error, not the empty state, when loading fails, and reloads', async () => {
    list.mockRejectedValueOnce(new Error('unavailable'));
    renderTable();

    expect(
      await screen.findByText('message.something-went-wrong')
    ).toBeVisible();
    expect(
      screen.queryByText('message.mcp-no-connections')
    ).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'label.reload' }));

    expect(await screen.findByText('alice')).toBeVisible();
  });

  it('revokes an OAuth sign-in on its client, or all of the users sign-ins', async () => {
    jest.mocked(revokeMcpUserClientGrant).mockResolvedValue(undefined);
    jest.mocked(revokeMcpUserGrants).mockResolvedValue(undefined);
    renderTable();
    const row = await rowOf('alice');

    expect(within(row).getByText('label.mcp-last-token-refresh')).toBeVisible();
    // A grant with no calls in the window has no call count to show.
    expect(within(row).getByText(NO_DATA_PLACEHOLDER)).toBeVisible();

    await chooseAction(row, 'label.mcp-revoke-access');

    expect(await screen.findByRole('dialog')).toHaveTextContent(
      'message.mcp-revoke-connection-confirm alice Claude'
    );

    await confirmIn();
    await waitFor(() =>
      expect(revokeMcpUserClientGrant).toHaveBeenCalledWith('alice', 'client-1')
    );
    await waitFor(() =>
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
    );

    await chooseAction(await rowOf('alice'), 'label.mcp-revoke-all-sign-ins');
    await confirmIn();
    await waitFor(() =>
      expect(revokeMcpUserGrants).toHaveBeenCalledWith('alice')
    );
    // Each revoke reloads the list: the first load and one reload per revoke.
    await waitFor(() => expect(list).toHaveBeenCalledTimes(3));

    expect(showSuccessToast).toHaveBeenCalledWith(
      'message.mcp-sign-in-revoked'
    );
  });

  it('warns that revoking personal access tokens also stops other API use', async () => {
    jest.mocked(revokeAccessToken).mockResolvedValue([]);
    renderTable();
    await chooseAction(
      await rowOf('bob'),
      'label.mcp-revoke-personal-access-tokens'
    );

    expect(await screen.findByRole('dialog')).toHaveTextContent(
      'message.mcp-revoke-personal-access-tokens-confirm bob'
    );

    await confirmIn();
    await waitFor(() =>
      expect(revokeAccessToken).toHaveBeenCalledWith(
        'username=bob&removeAll=true'
      )
    );
    await waitFor(() =>
      expect(showSuccessToast).toHaveBeenCalledWith(
        'message.mcp-personal-access-tokens-revoked'
      )
    );
  });

  it('shows a person with no personal access token without claiming one was revoked', async () => {
    renderTable();
    const row = await rowOf('dave');

    expect(within(row).queryByText('label.revoked')).not.toBeInTheDocument();
    expect(within(row).queryByRole('button')).not.toBeInTheDocument();
  });

  it('shows OAuth sign-ins with their own calls, and personal access token calls on their own row', async () => {
    list.mockResolvedValue(
      page([
        { ...oauth, lastUsed: 1_700_000_400_000, calls: 4 },
        {
          ...personWithTokens,
          userName: 'erin',
          kind: ConnectionKind.PersonalAccessToken,
        },
        {
          ...oauth,
          userName: 'frank',
          clientId: 'client-ended',
          lastRefreshedAt: undefined,
          lastUsed: 1_700_000_500_000,
          calls: 5,
        },
      ])
    );
    renderTable();
    const signIn = await rowOf('alice');

    expect(within(signIn).getByText('4')).toBeVisible();
    expect(
      within(signIn).queryByText('label.mcp-last-token-refresh')
    ).not.toBeInTheDocument();

    const tokenCalls = await rowOf('erin');

    expect(
      within(tokenCalls).getByText('label.personal-access-token')
    ).toBeVisible();

    fireEvent.click(within(tokenCalls).getByTestId('connection-actions'));

    expect(
      await screen.findByRole('menuitem', {
        name: 'label.mcp-revoke-personal-access-tokens',
      })
    ).toBeVisible();

    // A sign-in that has ended keeps its calls but has nothing left to revoke.
    const ended = await rowOf('frank');

    expect(within(ended).getByText('5')).toBeVisible();
    expect(
      within(ended).queryByTestId('connection-actions')
    ).not.toBeInTheDocument();
  });

  it('goes back to the first page when a kept page is past the end of the list', async () => {
    list.mockImplementation(async ({ offset }) =>
      offset === 0
        ? { data: [oauth], paging: { total: 1 } }
        : { data: [], paging: { total: 1 } }
    );
    renderTable({}, 3);

    expect(await screen.findByText('alice')).toBeInTheDocument();
    expect(list).toHaveBeenLastCalledWith(
      expect.objectContaining({ offset: 0 })
    );
  });

  it('keeps Previous, with Next off, when a later page fails to load', async () => {
    list.mockImplementation(async ({ offset }) => {
      if (offset) {
        throw new Error('unavailable');
      }

      return { data: [oauth], paging: { total: 30 } };
    });
    renderTable({}, 2);

    expect(
      await screen.findByText('message.something-went-wrong')
    ).toBeVisible();
    expect(screen.getByTestId('previous')).toBeEnabled();
    expect(screen.getByTestId('next')).toBeDisabled();

    fireEvent.click(screen.getByTestId('previous'));

    expect(await screen.findByText('alice')).toBeInTheDocument();
  });

  it('asks the server for the next page by offset', async () => {
    list.mockResolvedValue({ data: [oauth], paging: { total: 1000 } });
    renderTable();
    await screen.findByText('alice');
    const [{ limit }] = list.mock.calls[0];

    expect(list).toHaveBeenLastCalledWith({ limit, offset: 0 });

    fireEvent.click(screen.getByTestId('next'));

    await waitFor(() =>
      expect(list).toHaveBeenLastCalledWith({ limit, offset: limit })
    );
  });

  it('opens a bot through onOpenBot inside the settings modal', async () => {
    const onOpenBot = jest.fn();
    renderTable({ onOpenBot });
    const row = await rowOf('slack-bot-user');

    expect(within(row).queryByRole('link')).not.toBeInTheDocument();

    fireEvent.click(
      within(row).getByRole('button', { name: 'label.manage-entity slack-bot' })
    );

    expect(onOpenBot).toHaveBeenCalledWith('slack-bot');
  });

  it('links a bot user to the bot that owns it instead of offering a revoke', async () => {
    renderTable();
    const row = await rowOf('slack-bot-user');

    expect(
      within(row).getByRole('link', { name: 'label.manage-entity slack-bot' })
    ).toHaveAttribute('href', '/bots/slack-bot');
    expect(within(row).queryByRole('button')).not.toBeInTheDocument();
  });
});
