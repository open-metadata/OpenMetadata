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
  Badge,
  Button,
  SlideoutMenu,
  Tabs,
  Tooltip,
  Typography,
} from '@openmetadata/ui-core-components';
import { ChevronRight } from '@openmetadata/ui-core-components/icons';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { isAxiosError } from 'axios';
import { useId, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { SearchIndex } from '../../../enums/search.enum';
import {
  ChangeRequest,
  ChangeRequestStatus,
  MembershipOperation,
} from '../../../generated/governance/changeRequest/changeRequest';
import { getDataProductMembershipRequests } from '../../../rest/changeRequestsAPI';
import { membershipRequestsQueryKey } from '../../../rest/queries/dataProductQuery';
import { searchQuery } from '../../../rest/searchAPI';
import {
  formatDateTime,
  getRelativeTime,
} from '../../../utils/date-time/DateTimeUtils';
import { EntityIconSize } from '../../../utils/EntityIconUtils';
import entityUtilClassBase from '../../../utils/EntityUtilClassBase';
import { getNameFromFQN } from '../../../utils/FqnUtils';
import { getUserPath } from '../../../utils/RouterPaths';
import searchClassBase from '../../../utils/SearchClassBase';
import { getSettingsLink } from '../../../utils/SettingsModalLinkUtils';
import ContextNewTabLink from '../../common/ContextNewTabLink/ContextNewTabLink';

const STATUS_LABELS = {
  [ChangeRequestStatus.Pending]: 'label.pending',
  [ChangeRequestStatus.Approved]: 'label.approved',
  [ChangeRequestStatus.Applied]: 'label.applied',
  [ChangeRequestStatus.Rejected]: 'label.rejected',
  [ChangeRequestStatus.Conflicted]: 'label.conflict',
  [ChangeRequestStatus.Withdrawn]: 'label.withdrawn',
  [ChangeRequestStatus.Cancelled]: 'label.cancelled',
  [ChangeRequestStatus.Superseded]: 'label.superseded',
} as const;

const STATUS_COLORS = {
  [ChangeRequestStatus.Pending]: 'warning',
  [ChangeRequestStatus.Approved]: 'blue',
  [ChangeRequestStatus.Applied]: 'success',
  [ChangeRequestStatus.Rejected]: 'error',
  [ChangeRequestStatus.Conflicted]: 'warning',
  [ChangeRequestStatus.Withdrawn]: 'gray',
  [ChangeRequestStatus.Cancelled]: 'gray',
  [ChangeRequestStatus.Superseded]: 'gray',
} as const;

const MEMBERSHIP_OPERATION_LABELS = {
  [MembershipOperation.Add]: 'label.membership-add-to-product',
  [MembershipOperation.Remove]: 'label.membership-remove-from-product',
} as const;

const CONTEXT_LINK_CLASS =
  'tw:rounded-xs tw:text-brand-secondary tw:hover:underline tw:focus-visible:outline-2 tw:focus-visible:outline-focus-ring';

const getAssetPath = (entityType: string, fqn: string) =>
  fqn.trim() && entityUtilClassBase.hasEntityLink(entityType)
    ? entityUtilClassBase.getEntityLink(entityType, fqn)
    : undefined;

const getRequesterPath = (username: string) =>
  username.trim() ? getSettingsLink(getUserPath(username)) : undefined;

const fetchAssetNames = async (ids: string[]) => {
  const response = await searchQuery({
    query: '',
    searchIndex: SearchIndex.DATA_ASSET,
    pageSize: ids.length,
    queryFilter: { query: { bool: { must: [{ ids: { values: ids } }] } } },
    fetchSource: true,
    includeFields: ['id', 'displayName'],
  });
  const names = new Map<string, string>();

  for (const hit of response.hits.hits) {
    if ('_source' in hit && hit._source.displayName) {
      names.set(hit._source.id, hit._source.displayName);
    }
  }

  return names;
};

const PAGE_SIZE = 10;

const MembershipRequestList = ({ requests }: { requests: ChangeRequest[] }) => {
  const { t } = useTranslation();
  const listId = useId();
  const ids = [...new Set(requests.map((request) => request.entityId))].sort();
  const { data: assetNames } = useQuery({
    queryKey: ['data-product-membership-asset-names', ids],
    queryFn: () => fetchAssetNames(ids),
    enabled: ids.length > 0,
    retry: false,
  });

  return (
    <ul className="tw:divide-y tw:divide-secondary">
      {requests.map((request) => {
        const assetName =
          assetNames?.get(request.entityId) ||
          getNameFromFQN(request.entityFullyQualifiedName) ||
          request.entityFullyQualifiedName;
        const assetNameId = `${listId}-${request.id}`;
        const assetPath = getAssetPath(
          request.entityType,
          request.entityFullyQualifiedName
        );
        const requesterPath = getRequesterPath(request.requestedBy);

        return (
          <li
            className="tw:grid tw:grid-cols-[auto_minmax(0,1fr)] tw:items-start tw:gap-x-3 tw:gap-y-2 tw:py-4 tw:sm:grid-cols-[auto_minmax(0,1fr)_auto]"
            key={request.id}>
            <span aria-hidden="true" className="tw:shrink-0">
              {searchClassBase.getEntityIconWithBg(
                request.entityType,
                EntityIconSize.Size16
              )}
            </span>
            <div className="tw:min-w-0">
              <div className="tw:flex tw:flex-wrap tw:items-center tw:gap-x-2 tw:gap-y-1">
                <p
                  className="tw:wrap-anywhere tw:text-sm tw:font-semibold tw:text-primary"
                  id={assetNameId}>
                  {assetPath ? (
                    <ContextNewTabLink
                      className={CONTEXT_LINK_CLASS}
                      to={assetPath}>
                      {assetName}
                    </ContextNewTabLink>
                  ) : (
                    assetName
                  )}
                </p>
                {request.status !== ChangeRequestStatus.Pending && (
                  <Badge color={STATUS_COLORS[request.status]} size="sm">
                    {t(STATUS_LABELS[request.status])}
                  </Badge>
                )}
              </div>
              {request.membershipOperation && (
                <p className="tw:mt-1 tw:text-sm tw:text-secondary">
                  {t(MEMBERSHIP_OPERATION_LABELS[request.membershipOperation])}
                </p>
              )}
              <div className="tw:mt-1 tw:flex tw:flex-wrap tw:gap-x-2 tw:gap-y-1 tw:wrap-anywhere tw:text-xs tw:text-tertiary">
                <span>
                  <span className="tw:sr-only">
                    {t('label.requested-by')}:{' '}
                  </span>
                  {requesterPath ? (
                    <ContextNewTabLink
                      className="tw:rounded-xs tw:hover:text-brand-secondary tw:hover:underline tw:focus-visible:outline-2 tw:focus-visible:outline-focus-ring"
                      to={requesterPath}>
                      {request.requestedBy}
                    </ContextNewTabLink>
                  ) : (
                    request.requestedBy
                  )}
                </span>
                <span aria-hidden="true">·</span>
                <Tooltip title={formatDateTime(request.createdAt)}>
                  <time dateTime={new Date(request.createdAt).toISOString()}>
                    {getRelativeTime(request.createdAt) ||
                      formatDateTime(request.createdAt)}
                  </time>
                </Tooltip>
              </div>
              {request.statusReason && (
                <p className="tw:mt-1 tw:wrap-anywhere tw:text-sm tw:text-secondary">
                  {request.statusReason}
                </p>
              )}
            </div>
            {request.taskId && (
              <Link
                aria-describedby={assetNameId}
                className={
                  'tw:col-start-2 tw:inline-flex tw:w-fit tw:items-center tw:gap-1 tw:rounded-xs tw:text-sm tw:font-semibold ' +
                  'tw:text-brand-secondary tw:hover:underline tw:focus-visible:outline-2 tw:focus-visible:outline-focus-ring tw:sm:col-start-3'
                }
                to={`/tasks/${encodeURIComponent(request.taskId)}`}>
                {t('label.view-membership-request')}
                <ChevronRight
                  aria-hidden="true"
                  className="tw:size-4 tw:shrink-0 tw:rtl:rotate-180"
                />
              </Link>
            )}
          </li>
        );
      })}
    </ul>
  );
};

const RequestPagination = ({
  hasNext,
  pageIndex,
  onNext,
  onPrevious,
}: {
  hasNext: boolean;
  pageIndex: number;
  onNext: () => void;
  onPrevious: () => void;
}) => {
  const { t } = useTranslation();

  if (!hasNext && pageIndex === 0) {
    return null;
  }

  return (
    <div className="tw:flex tw:w-full tw:items-center tw:justify-between tw:gap-2 tw:border-t tw:border-secondary tw:pt-3">
      <Button
        color="secondary"
        isDisabled={pageIndex === 0}
        size="sm"
        onPress={onPrevious}>
        {t('label.previous')}
      </Button>
      <Typography aria-live="polite" size="text-sm">
        {t('label.page')} {pageIndex + 1}
      </Typography>
      <Button
        color="secondary"
        isDisabled={!hasNext}
        size="sm"
        onPress={onNext}>
        {t('label.next')}
      </Button>
    </div>
  );
};

const RequestsFeedback = ({
  isError,
  isLoading,
  onRetry,
}: {
  isError: boolean;
  isLoading: boolean;
  onRetry: () => void;
}) => {
  const { t } = useTranslation();

  return (
    <>
      {isLoading && <Typography role="status">{t('label.loading')}</Typography>}
      {isError && (
        <div className="tw:flex tw:flex-wrap tw:items-center tw:gap-2">
          <Typography role="alert">{t('label.error')}</Typography>
          <Button color="secondary" size="sm" onPress={onRetry}>
            {t('label.refresh')}
          </Button>
        </div>
      )}
    </>
  );
};

const getMembershipPageKey = (
  productId: string,
  statusGroup: 'open' | 'history',
  after?: string
) => [...membershipRequestsQueryKey(productId), statusGroup, after] as const;

const useMembershipPage = (
  productId: string,
  statusGroup: 'open' | 'history',
  after?: string
) =>
  useQuery({
    queryKey: getMembershipPageKey(productId, statusGroup, after),
    queryFn: () =>
      getDataProductMembershipRequests(productId, {
        statusGroup,
        limit: PAGE_SIZE,
        after,
      }),
  });

const getEmptyPageLabel = (isOpen: boolean, after?: string, next?: string) =>
  isOpen && !after && !next
    ? 'message.no-pending-membership-requests'
    : 'message.no-data-product-membership-requests';

const MembershipRequestsPage = ({
  productId,
  statusGroup,
}: {
  productId: string;
  statusGroup: 'open' | 'history';
}) => {
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  const [cursors, setCursors] = useState<(string | undefined)[]>([undefined]);
  const after = cursors[cursors.length - 1];
  const page = useMembershipPage(productId, statusGroup, after);
  const nextCursor = page.data?.after ?? undefined;
  const rows = page.data?.data ?? [];
  const refreshPage = () => {
    // The server rejects stale or invalid continuation tokens with 400.
    if (
      after &&
      isAxiosError(page.error) &&
      page.error.response?.status === 400
    ) {
      setCursors([undefined]);
      void queryClient.invalidateQueries({
        queryKey: getMembershipPageKey(productId, statusGroup),
        exact: true,
      });
    } else {
      void page.refetch();
    }
  };
  const emptyLabel = getEmptyPageLabel(
    statusGroup === 'open',
    after,
    nextCursor
  );
  const hasPendingAdditions =
    statusGroup === 'open' &&
    rows.some(
      (request) => request.membershipOperation === MembershipOperation.Add
    );

  return (
    <>
      <RequestsFeedback
        isError={page.isError}
        isLoading={page.isPending}
        onRetry={refreshPage}
      />
      {page.isSuccess && rows.length === 0 && (
        <Typography size="text-sm">{t(emptyLabel)}</Typography>
      )}
      {rows.length > 0 && <MembershipRequestList requests={rows} />}
      <RequestPagination
        hasNext={Boolean(nextCursor)}
        pageIndex={cursors.length - 1}
        onNext={() => {
          if (nextCursor) {
            setCursors([...cursors, nextCursor]);
          }
        }}
        onPrevious={() => setCursors((pages) => pages.slice(0, -1))}
      />
      {hasPendingAdditions && (
        <div className="tw:mt-auto tw:border-t tw:border-secondary tw:py-3">
          <Typography color="tertiary" size="text-xs">
            {t('message.membership-pending-additions-note')}
          </Typography>
        </div>
      )}
    </>
  );
};

export const DataProductMembershipRequests = ({
  productId,
  productName,
}: {
  productId: string;
  productName: string;
}) => {
  const { t } = useTranslation();
  const [isOpen, setIsOpen] = useState(false);
  const pending = useMembershipPage(productId, 'open');
  const firstPageCount = pending.data?.data.length ?? 0;
  // A continuation means the first page is not an authoritative total.
  const count = pending.data?.after ? 0 : firstPageCount;
  const title = t('label.membership-requests');

  return (
    <>
      <Button
        aria-haspopup="dialog"
        color="secondary"
        data-testid="data-product-membership-requests"
        size="sm"
        onPress={() => {
          setIsOpen(true);
          void pending.refetch();
        }}>
        <span className="tw:flex tw:flex-wrap tw:items-center tw:gap-2">
          {title}
          {firstPageCount > 0 && (
            <Badge color="warning" size="sm">
              {count > 0
                ? t('label.membership-request-pending-count', { count })
                : t('label.pending')}
            </Badge>
          )}
        </span>
      </Button>
      {isOpen && (
        <SlideoutMenu
          isDismissable
          isOpen
          aria-label={title}
          dialogClassName="tw:gap-3"
          width={670}
          onOpenChange={setIsOpen}>
          <SlideoutMenu.Header onClose={() => setIsOpen(false)}>
            <Typography as="h2" size="text-md" weight="semibold">
              {title}
            </Typography>
            <div className="tw:mt-1 tw:wrap-anywhere">
              <Typography color="tertiary" size="text-sm">
                {productName}
              </Typography>
            </div>
          </SlideoutMenu.Header>
          <SlideoutMenu.Content role="group">
            <Tabs className="tw:min-h-full" defaultSelectedKey="pending">
              <Tabs.List aria-label={title} size="sm" type="underline">
                <Tabs.Item id="pending">
                  {t('label.pending')}
                  {count > 0 && (
                    <Badge color="blue" size="sm" type="pill-color">
                      {count}
                    </Badge>
                  )}
                </Tabs.Item>
                <Tabs.Item id="history" label={t('label.history')} />
              </Tabs.List>
              <Tabs.Panel
                className="tw:flex tw:flex-1 tw:flex-col tw:pt-3"
                id="pending">
                <MembershipRequestsPage
                  key={productId}
                  productId={productId}
                  statusGroup="open"
                />
              </Tabs.Panel>
              <Tabs.Panel className="tw:pt-3" id="history">
                <MembershipRequestsPage
                  key={productId}
                  productId={productId}
                  statusGroup="history"
                />
              </Tabs.Panel>
            </Tabs>
          </SlideoutMenu.Content>
        </SlideoutMenu>
      )}
    </>
  );
};
