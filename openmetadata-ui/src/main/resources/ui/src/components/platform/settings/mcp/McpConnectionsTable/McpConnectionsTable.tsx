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

import {
  Box,
  Button,
  Card,
  Dropdown,
  Table,
  Typography,
} from '@openmetadata/ui-core-components';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import {
  INITIAL_PAGING_VALUE,
  NO_DATA_PLACEHOLDER,
} from '../../../../../constants/constants';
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
import { getBotsPath } from '../../../../../utils/RouterUtils';
import {
  showErrorToast,
  showSuccessToast,
} from '../../../../../utils/ToastUtils';
import NoDataPlaceholder from '../../../../common/EmptyPlaceholder/NoDataPlaceholder';
import SomethingWentWrongPlaceholder from '../../../../common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import Loader from '../../../../common/Loader/Loader';
import NextPrevious from '../../../../common/NextPrevious/NextPrevious';
import ConfirmationModal from '../../../../Modals/ConfirmationModal/ConfirmationModal';
import {
  McpTableVariant,
  MCP_TABLE_CARD_CLASS_NAME,
} from '../mcpTables.constants';
import {
  CONNECTION_KIND_LABEL,
  MCP_CONNECTIONS_QUERY_KEY,
  RevokeScope,
  REVOKE_ACTION_LABEL,
  REVOKE_CONFIRMATION,
} from './McpConnectionsTable.constants';
import {
  formatConnectionTime,
  getConnectionCalls,
  getConnectionClient,
  getConnectionRowId,
  getConnectionsPaging,
} from './McpConnectionsTable.utils';

/** The page state, owned by the caller: the URL on the app page, the settings hash in the modal. */
export interface McpConnectionsPaging {
  currentPage: number;
  pageSize: number;
  handlePageChange: (page: number) => void;
  handlePageSizeChange: (size: number) => void;
}

interface McpConnectionsTableProps {
  paging: McpConnectionsPaging;
  variant?: McpTableVariant;
  /** Opens a bot inside the settings modal; without it, a bot row links to the bot page. */
  onOpenBot?: (botName: string) => void;
}

interface PendingRevoke {
  scope: RevokeScope;
  connection: MCPConnection;
}

const McpConnectionsTable = ({
  paging,
  variant = 'outlined',
  onOpenBot,
}: McpConnectionsTableProps) => {
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  const { currentPage, pageSize, handlePageChange, handlePageSizeChange } =
    paging;
  const [pending, setPending] = useState<PendingRevoke>();
  const offset = (currentPage - 1) * pageSize;
  const { data, isLoading, isFetching, isError, refetch } = useQuery({
    queryKey: [MCP_CONNECTIONS_QUERY_KEY, offset, pageSize],
    queryFn: () => getMcpConnections({ limit: pageSize, offset }),
    retry: false,
  });
  // A page kept in the URL or hash can outlive the list (grants expire, the window moves on).
  const isPastTheEnd =
    currentPage > INITIAL_PAGING_VALUE &&
    data?.data?.length === 0 &&
    (data?.paging?.total ?? 0) > 0;
  useEffect(() => {
    if (isPastTheEnd) {
      handlePageChange(INITIAL_PAGING_VALUE);
    }
  }, [isPastTheEnd, handlePageChange]);
  const revocation = useMutation({
    mutationFn: async ({ scope, connection }: PendingRevoke) => {
      switch (scope) {
        case RevokeScope.CLIENT:
          await revokeMcpUserClientGrant(
            connection.userName,
            connection.clientId ?? ''
          );

          break;
        case RevokeScope.USER:
          await revokeMcpUserGrants(connection.userName);

          break;
        case RevokeScope.PERSONAL_ACCESS_TOKENS:
          await revokeAccessToken(
            new URLSearchParams({
              username: connection.userName,
              removeAll: 'true',
            }).toString()
          );

          break;
      }
    },
    onSuccess: async (_, { scope }) => {
      setPending(undefined);
      handlePageChange(INITIAL_PAGING_VALUE);
      await queryClient.invalidateQueries({
        queryKey: [MCP_CONNECTIONS_QUERY_KEY],
      });
      showSuccessToast(t(REVOKE_CONFIRMATION[scope].done));
    },
    onError: (error: AxiosError) => showErrorToast(error),
  });
  const listPaging = getConnectionsPaging(data?.paging, currentPage, pageSize);

  const renderEmptyState = () => {
    if (isLoading) {
      return <Loader />;
    }

    return (
      <div className="tw:relative tw:min-h-60">
        {isError ? (
          <SomethingWentWrongPlaceholder onReload={() => void refetch()} />
        ) : (
          <NoDataPlaceholder description={t('message.mcp-no-connections')} />
        )}
      </div>
    );
  };

  // An OAuth row with no calls in the window shows its last token refresh instead.
  const renderLastUsed = (connection: MCPConnection) =>
    connection.kind === ConnectionKind.OAuth && connection.lastUsed == null ? (
      <Box direction="col" gap={1}>
        <span>{formatConnectionTime(connection.lastRefreshedAt)}</span>
        <Typography color="secondary" size="text-xs">
          {t('label.mcp-last-token-refresh')}
        </Typography>
      </Box>
    ) : (
      formatConnectionTime(connection.lastUsed)
    );

  // A menu keeps the column narrow; each revoke still asks for confirmation.
  const revokeMenu = (connection: MCPConnection, scopes: RevokeScope[]) => (
    <Dropdown.Root>
      <Dropdown.DotsButton
        data-testid="connection-actions"
        isDisabled={revocation.isPending}
      />
      <Dropdown.Popover className="tw:w-64">
        <Dropdown.Menu
          aria-label={t('label.action-plural')}
          selectionMode="none"
          onAction={(key) =>
            setPending({ scope: key as RevokeScope, connection })
          }>
          {scopes.map((scope) => (
            <Dropdown.Item
              id={scope}
              key={scope}
              label={t(REVOKE_ACTION_LABEL[scope])}
            />
          ))}
        </Dropdown.Menu>
      </Dropdown.Popover>
    </Dropdown.Root>
  );

  const renderPersonalAccessTokens = (connection: MCPConnection) =>
    connection.hasPersonalAccessTokens
      ? revokeMenu(connection, [RevokeScope.PERSONAL_ACCESS_TOKENS])
      : // No token left looks the same whether one was revoked or never made, so nothing claims "revoked".
        NO_DATA_PLACEHOLDER;

  const renderBotLink = (botName: string) =>
    onOpenBot ? (
      <Button color="link-color" size="sm" onClick={() => onOpenBot(botName)}>
        {t('label.manage-entity', { entity: botName })}
      </Button>
    ) : (
      <Link to={getBotsPath(botName)}>
        {t('label.manage-entity', { entity: botName })}
      </Link>
    );

  const renderActions = (connection: MCPConnection) => {
    switch (connection.kind) {
      case ConnectionKind.OAuth:
        // A grant that has ended has no last refresh and nothing left to revoke.
        return connection.lastRefreshedAt == null
          ? NO_DATA_PLACEHOLDER
          : revokeMenu(connection, [RevokeScope.CLIENT, RevokeScope.USER]);
      case ConnectionKind.Bot:
        return connection.botName
          ? renderBotLink(connection.botName)
          : NO_DATA_PLACEHOLDER;
      default:
        return renderPersonalAccessTokens(connection);
    }
  };

  const renderConfirmationBody = () =>
    pending &&
    t(REVOKE_CONFIRMATION[pending.scope].body, {
      user: pending.connection.userName,
      client: getConnectionClient(pending.connection),
    });

  return (
    <Card
      className={MCP_TABLE_CARD_CLASS_NAME[variant]}
      data-testid="mcp-connections"
      variant={variant}>
      <Card.Header
        extra={
          <Button
            color="secondary"
            isDisabled={isFetching}
            onClick={() => void refetch()}>
            {t('label.refresh')}
          </Button>
        }
        subtitle={t('message.mcp-connections-description')}
        title={t('label.connection-plural')}
      />
      <Card.Content>
        <Table aria-label={t('label.connection-plural')}>
          <Table.Header>
            <Table.Head isRowHeader id="user" label={t('label.user')} />
            <Table.Head id="client" label={t('label.client')} />
            <Table.Head id="access" label={t('label.access')} />
            <Table.Head
              id="connectedSince"
              label={t('label.connected-since')}
            />
            <Table.Head id="lastUsed" label={t('label.last-used')} />
            <Table.Head id="calls" label={t('label.mcp-tool-call-plural')} />
            <Table.Head id="actions" label={t('label.action-plural')} />
          </Table.Header>
          <Table.Body
            items={isError ? [] : data?.data ?? []}
            renderEmptyState={renderEmptyState}>
            {(connection) => (
              <Table.Row id={getConnectionRowId(connection)}>
                <Table.Cell>
                  <span className="tw:wrap-anywhere">
                    {connection.userName}
                  </span>
                </Table.Cell>
                <Table.Cell>
                  <span className="tw:wrap-anywhere">
                    {getConnectionClient(connection)}
                  </span>
                </Table.Cell>
                <Table.Cell>
                  {t(CONNECTION_KIND_LABEL[connection.kind])}
                </Table.Cell>
                <Table.Cell>
                  {formatConnectionTime(connection.connectedSince)}
                </Table.Cell>
                <Table.Cell>{renderLastUsed(connection)}</Table.Cell>
                <Table.Cell>{getConnectionCalls(connection)}</Table.Cell>
                <Table.Cell>{renderActions(connection)}</Table.Cell>
              </Table.Row>
            )}
          </Table.Body>
        </Table>
      </Card.Content>
      {listPaging?.total ? (
        <Card.Footer>
          <NextPrevious
            isNumberBased
            currentPage={currentPage}
            isLoading={isFetching}
            pageSize={pageSize}
            paging={listPaging}
            pagingHandler={({ currentPage: page }) => handlePageChange(page)}
            onShowSizeChange={handlePageSizeChange}
          />
        </Card.Footer>
      ) : null}
      <ConfirmationModal
        isDestructive
        bodyText={renderConfirmationBody()}
        cancelText={t('label.cancel')}
        confirmText={t('label.revoke')}
        header={pending && t(REVOKE_CONFIRMATION[pending.scope].header)}
        isLoading={revocation.isPending}
        visible={Boolean(pending)}
        onCancel={() => {
          if (!revocation.isPending) {
            setPending(undefined);
          }
        }}
        onConfirm={() => pending && revocation.mutate(pending)}
      />
    </Card>
  );
};

export default McpConnectionsTable;
