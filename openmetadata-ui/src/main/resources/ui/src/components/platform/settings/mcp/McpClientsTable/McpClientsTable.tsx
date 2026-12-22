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
  Dialog,
  Modal,
  ModalOverlay,
  Table,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  keepPreviousData,
  useMutation,
  useQuery,
  useQueryClient,
} from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  NO_DATA_PLACEHOLDER,
  PAGE_SIZE_MEDIUM,
} from '../../../../../constants/constants';
import { CursorType } from '../../../../../enums/pagination.enum';
import { OauthClient } from '../../../../../generated/api/mcp/oauthClient';
import {
  getMcpClients,
  revokeMcpClient,
  revokeMcpClientTokens,
} from '../../../../../rest/mcpConfigAPI';
import { formatDateTimeLong } from '../../../../../utils/date-time/DateTimeUtils';
import {
  showErrorToast,
  showSuccessToast,
} from '../../../../../utils/ToastUtils';
import Loader from '../../../../common/Loader/Loader';
import NextPrevious from '../../../../common/NextPrevious/NextPrevious';
import {
  McpTableVariant,
  MCP_TABLE_CARD_CLASS_NAME,
} from '../mcpTables.constants';
import { withPreviousPage } from './McpClientsTable.utils';

interface McpClientsTableProps {
  variant?: McpTableVariant;
}

const McpClientsTable = ({ variant = 'outlined' }: McpClientsTableProps) => {
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  // Kept here, not in usePaging: the Connections tab already owns this screen's URL or hash page.
  const [cursors, setCursors] = useState<string[]>(['']);
  const [pageSize, setPageSize] = useState(PAGE_SIZE_MEDIUM);
  const [pendingClient, setPendingClient] = useState<OauthClient>();
  const [revokeTokensOnly, setRevokeTokensOnly] = useState(false);
  const after = cursors[cursors.length - 1];
  const { data, isLoading, isFetching, isError, refetch } = useQuery({
    queryKey: ['mcp-clients', after, pageSize],
    queryFn: () => getMcpClients(after, pageSize),
    placeholderData: keepPreviousData,
    retry: false,
  });
  const clients = data?.data ?? [];
  const listPaging = withPreviousPage(data?.paging, cursors.length);
  const handlePaging = ({ cursorType }: { cursorType?: CursorType }) => {
    const next = listPaging.after;
    if (cursorType === CursorType.AFTER && next) {
      setCursors((previous) => [...previous, next]);
    } else if (cursorType === CursorType.BEFORE) {
      setCursors((previous) => previous.slice(0, -1));
    }
  };
  const revoke = useMutation({
    mutationFn: (clientId: string) =>
      revokeTokensOnly
        ? revokeMcpClientTokens(clientId)
        : revokeMcpClient(clientId),
    onSuccess: async () => {
      setPendingClient(undefined);
      setCursors(['']);
      await queryClient.invalidateQueries({ queryKey: ['mcp-clients'] });
      showSuccessToast(
        t(
          revokeTokensOnly
            ? 'message.mcp-tokens-revoked'
            : 'message.mcp-client-revoked'
        )
      );
    },
    onError: (error: AxiosError) => showErrorToast(error),
  });
  const closeDialog = () => {
    if (!revoke.isPending) {
      setPendingClient(undefined);
    }
  };

  const confirmation = () =>
    revokeTokensOnly
      ? {
          title: 'label.mcp-revoke-tokens',
          message: 'message.mcp-revoke-tokens-confirm',
        }
      : {
          title: 'label.mcp-remove-client',
          message: 'message.mcp-revoke-client-confirm',
        };

  return (
    <Card
      className={MCP_TABLE_CARD_CLASS_NAME[variant]}
      data-testid="mcp-clients"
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
        subtitle={t('message.mcp-client-inventory-description')}
        title={t('label.mcp-registered-clients')}
      />
      <Card.Content>
        {isError ? (
          <Box direction="col" gap={3}>
            <Typography role="alert">
              {t('message.mcp-clients-load-error')}
            </Typography>
            <Button color="secondary" onClick={() => void refetch()}>
              {t('label.retry')}
            </Button>
          </Box>
        ) : null}
        {!isError && isLoading && <Loader />}
        {!isError && !isLoading && (
          <Table aria-label={t('label.mcp-registered-clients')}>
            <Table.Header>
              <Table.Head isRowHeader id="name" label={t('label.name')} />
              <Table.Head id="clientId" label={t('label.client-id')} />
              <Table.Head
                id="redirectUris"
                label={t('label.mcp-redirect-uris')}
              />
              <Table.Head id="issuedAt" label={t('label.created-at')} />
              <Table.Head
                id="accessTokens"
                label={t('label.mcp-active-access-tokens')}
              />
              <Table.Head
                id="refreshTokens"
                label={t('label.mcp-active-refresh-tokens')}
              />
              <Table.Head id="actions" label={t('label.action-plural')} />
            </Table.Header>
            <Table.Body
              items={clients}
              renderEmptyState={() => (
                <Typography>{t('message.mcp-no-clients')}</Typography>
              )}>
              {(client) => (
                <Table.Row id={client.clientId} key={client.clientId}>
                  <Table.Cell>
                    {client.clientName ?? client.clientId}
                  </Table.Cell>
                  <Table.Cell>
                    <span className="tw:break-all">{client.clientId}</span>
                  </Table.Cell>
                  <Table.Cell>
                    <Box direction="col" gap={1}>
                      {client.redirectUris?.map((uri) => (
                        <span className="tw:break-all" key={uri}>
                          {uri}
                        </span>
                      ))}
                    </Box>
                  </Table.Cell>
                  <Table.Cell>
                    {client.issuedAt == null
                      ? NO_DATA_PLACEHOLDER
                      : formatDateTimeLong(client.issuedAt)}
                  </Table.Cell>
                  <Table.Cell>
                    {client.activeAccessTokens ?? NO_DATA_PLACEHOLDER}
                  </Table.Cell>
                  <Table.Cell>
                    {client.activeRefreshTokens ?? NO_DATA_PLACEHOLDER}
                  </Table.Cell>
                  <Table.Cell>
                    <Box direction="col" gap={2}>
                      <Button
                        color="secondary"
                        isDisabled={!client.clientId || revoke.isPending}
                        size="sm"
                        onClick={() => {
                          setRevokeTokensOnly(true);
                          setPendingClient(client);
                        }}>
                        {t('label.mcp-revoke-tokens')}
                      </Button>
                      <Button
                        color="primary-destructive"
                        isDisabled={!client.clientId || revoke.isPending}
                        size="sm"
                        onClick={() => {
                          setRevokeTokensOnly(false);
                          setPendingClient(client);
                        }}>
                        {t('label.mcp-remove-client')}
                      </Button>
                    </Box>
                  </Table.Cell>
                </Table.Row>
              )}
            </Table.Body>
          </Table>
        )}
      </Card.Content>
      {/* A later page that failed has no paging, but Previous must still lead back. */}
      {listPaging.total || cursors.length > 1 ? (
        <Card.Footer>
          <NextPrevious
            currentPage={cursors.length}
            isLoading={isFetching}
            pageSize={pageSize}
            paging={listPaging}
            pagingHandler={handlePaging}
            onShowSizeChange={(size) => {
              setPageSize(size);
              setCursors(['']);
            }}
          />
        </Card.Footer>
      ) : null}
      <ModalOverlay
        isDismissable={!revoke.isPending}
        isOpen={Boolean(pendingClient)}
        onOpenChange={(open) => !open && closeDialog()}>
        <Modal>
          <Dialog dividers="scroll" onClose={closeDialog}>
            <Dialog.Header title={t(confirmation().title)} />
            <Dialog.Content>
              <Typography>
                {t(confirmation().message, {
                  name: pendingClient?.clientName ?? pendingClient?.clientId,
                })}
              </Typography>
              <Typography>{pendingClient?.clientId}</Typography>
            </Dialog.Content>
            <Dialog.Footer>
              <Button
                color="secondary"
                isDisabled={revoke.isPending}
                onClick={closeDialog}>
                {t('label.cancel')}
              </Button>
              <Button
                color="primary-destructive"
                isLoading={revoke.isPending}
                onClick={() =>
                  pendingClient?.clientId &&
                  revoke.mutate(pendingClient.clientId)
                }>
                {t('label.revoke')}
              </Button>
            </Dialog.Footer>
          </Dialog>
        </Modal>
      </ModalOverlay>
    </Card>
  );
};

export default McpClientsTable;
