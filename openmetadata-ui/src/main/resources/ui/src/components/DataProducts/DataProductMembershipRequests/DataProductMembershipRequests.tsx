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
  Typography,
} from '@openmetadata/ui-core-components';
import { useQuery } from '@tanstack/react-query';
import { ReactNode, useId, useState } from 'react';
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
import { formatDateTime } from '../../../utils/date-time/DateTimeUtils';
import entityUtilClassBase from '../../../utils/EntityUtilClassBase';
import { getNameFromFQN } from '../../../utils/FqnUtils';
import { getUserPath } from '../../../utils/RouterPaths';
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

const PREVIEW_SIZE = 5;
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
    <ul className="tw:@container tw:divide-y tw:divide-secondary">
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
            className="tw:flex tw:flex-col tw:gap-2 tw:px-4 tw:py-3 tw:@lg:flex-row tw:@lg:items-start tw:@lg:gap-4"
            key={request.id}>
            <div className="tw:min-w-0 tw:flex-1">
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
                {request.membershipOperation && (
                  <span className="tw:text-sm tw:text-secondary">
                    {t(
                      MEMBERSHIP_OPERATION_LABELS[request.membershipOperation]
                    )}
                  </span>
                )}
                <Badge color={STATUS_COLORS[request.status]} size="sm">
                  {t(STATUS_LABELS[request.status])}
                </Badge>
              </div>
              {request.entityFullyQualifiedName !== assetName && (
                <p className="tw:wrap-anywhere tw:text-xs tw:text-tertiary">
                  {request.entityFullyQualifiedName}
                </p>
              )}
              {request.statusReason && (
                <p className="tw:mt-1 tw:wrap-anywhere tw:text-sm tw:text-secondary">
                  {request.statusReason}
                </p>
              )}
            </div>
            <div className="tw:flex tw:flex-wrap tw:items-start tw:gap-x-4 tw:gap-y-1">
              <div className="tw:wrap-anywhere tw:text-xs tw:text-tertiary">
                <p>
                  {t('label.requested-by')}:{' '}
                  {requesterPath ? (
                    <ContextNewTabLink
                      className={CONTEXT_LINK_CLASS}
                      to={requesterPath}>
                      {request.requestedBy}
                    </ContextNewTabLink>
                  ) : (
                    request.requestedBy
                  )}
                </p>
                <time dateTime={new Date(request.createdAt).toISOString()}>
                  {formatDateTime(request.createdAt)}
                </time>
              </div>
              {request.taskId && (
                <Link
                  aria-describedby={assetNameId}
                  className="tw:rounded-xs tw:text-sm tw:font-semibold tw:text-brand-secondary tw:hover:underline tw:focus-visible:outline-2 tw:focus-visible:outline-focus-ring"
                  to={`/tasks/${encodeURIComponent(request.taskId)}`}>
                  {t('label.view-membership-request')}
                </Link>
              )}
            </div>
          </li>
        );
      })}
    </ul>
  );
};

type RequestView = 'pending' | 'history';

const MembershipRequestsDrawer = ({
  children,
  hasNext,
  pageIndex,
  title,
  onClose,
  onNext,
  onPrevious,
}: {
  children: ReactNode;
  hasNext: boolean;
  pageIndex: number;
  title: string;
  onClose: () => void;
  onNext: () => void;
  onPrevious: () => void;
}) => {
  const { t } = useTranslation();

  return (
    <SlideoutMenu
      isDismissable
      isOpen
      aria-label={title}
      width={640}
      onOpenChange={(open) => !open && onClose()}>
      <SlideoutMenu.Header onClose={onClose}>
        <Typography as="h2" size="text-md" weight="semibold">
          {title}
        </Typography>
      </SlideoutMenu.Header>
      <SlideoutMenu.Content role="region">{children}</SlideoutMenu.Content>
      {(hasNext || pageIndex > 0) && (
        <SlideoutMenu.Footer>
          <div className="tw:flex tw:w-full tw:items-center tw:justify-between tw:gap-2">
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
        </SlideoutMenu.Footer>
      )}
    </SlideoutMenu>
  );
};

const PendingRequestsDrawer = ({
  requests,
  onClose,
}: {
  requests: ChangeRequest[];
  onClose: () => void;
}) => {
  const { t } = useTranslation();
  const [page, setPage] = useState(0);
  const lastPage = Math.max(0, Math.ceil(requests.length / PAGE_SIZE) - 1);
  const pageIndex = Math.min(page, lastPage);
  const rows = requests.slice(
    pageIndex * PAGE_SIZE,
    (pageIndex + 1) * PAGE_SIZE
  );

  return (
    <MembershipRequestsDrawer
      hasNext={pageIndex < lastPage}
      pageIndex={pageIndex}
      title={t('label.pending-membership-requests')}
      onClose={onClose}
      onNext={() => setPage(pageIndex + 1)}
      onPrevious={() => setPage(pageIndex - 1)}>
      {rows.length ? (
        <MembershipRequestList requests={rows} />
      ) : (
        <Typography size="text-sm">
          {t('message.no-pending-membership-requests')}
        </Typography>
      )}
    </MembershipRequestsDrawer>
  );
};

const MembershipHistoryDrawer = ({
  productId,
  onClose,
}: {
  productId: string;
  onClose: () => void;
}) => {
  const { t } = useTranslation();
  const [cursors, setCursors] = useState<(string | undefined)[]>([undefined]);
  const after = cursors[cursors.length - 1];
  const history = useQuery({
    queryKey: [...membershipRequestsQueryKey(productId), 'history', after],
    queryFn: () =>
      getDataProductMembershipRequests(productId, {
        statusGroup: 'history',
        limit: PAGE_SIZE,
        after,
      }),
  });
  const nextCursor = history.data?.after ?? undefined;
  const rows = history.data?.data ?? [];

  return (
    <MembershipRequestsDrawer
      hasNext={Boolean(nextCursor)}
      pageIndex={cursors.length - 1}
      title={t('label.membership-request-history')}
      onClose={onClose}
      onNext={() => setCursors((pages) => [...pages, nextCursor])}
      onPrevious={() => setCursors((pages) => pages.slice(0, -1))}>
      {history.isPending && (
        <Typography role="status">{t('label.loading')}</Typography>
      )}
      {history.isError && (
        <div className="tw:flex tw:flex-wrap tw:items-center tw:gap-2">
          <Typography role="alert">{t('label.error')}</Typography>
          <Button
            color="secondary"
            size="sm"
            onPress={() => void history.refetch()}>
            {t('label.refresh')}
          </Button>
        </div>
      )}
      {history.isSuccess && rows.length === 0 && (
        <Typography size="text-sm">
          {t('message.no-data-product-membership-requests')}
        </Typography>
      )}
      {rows.length > 0 && <MembershipRequestList requests={rows} />}
    </MembershipRequestsDrawer>
  );
};

const MembershipPreviewHeader = ({
  count,
  hasPendingAdditions,
  isEmpty,
  isFetching,
  showRefresh,
  onRefresh,
  onView,
}: {
  count: number;
  hasPendingAdditions: boolean;
  isEmpty: boolean;
  isFetching: boolean;
  showRefresh: boolean;
  onRefresh: () => void;
  onView: (view: RequestView) => void;
}) => {
  const { t } = useTranslation();

  return (
    <div className="tw:flex tw:flex-wrap tw:items-center tw:justify-between tw:gap-2 tw:px-4 tw:py-3">
      <div>
        <div className="tw:flex tw:flex-wrap tw:items-center tw:gap-2">
          <Typography as="h2" size="text-md" weight="semibold">
            {t('label.membership-requests')}
          </Typography>
          {count > 0 && (
            <Badge color="warning" size="sm">
              {t('label.membership-request-pending-count', { count })}
            </Badge>
          )}
          {isEmpty && (
            <Typography color="tertiary" size="text-sm">
              {t('message.no-pending-membership-requests')}
            </Typography>
          )}
        </div>
        {hasPendingAdditions && (
          <p className="tw:mt-1 tw:text-sm tw:text-tertiary">
            {t('message.membership-pending-additions-note')}
          </p>
        )}
      </div>
      <div className="tw:flex tw:flex-wrap tw:items-center tw:gap-2">
        {count > PREVIEW_SIZE && (
          <Button
            color="link-color"
            size="sm"
            onPress={() => onView('pending')}>
            {t('label.view-all-pending-membership-requests')}
          </Button>
        )}
        <Button color="link-color" size="sm" onPress={() => onView('history')}>
          {t('label.membership-request-history')}
        </Button>
        {showRefresh && (
          <Button
            color="secondary"
            isDisabled={isFetching}
            size="sm"
            onPress={onRefresh}>
            {t('label.refresh')}
          </Button>
        )}
      </div>
    </div>
  );
};

export const DataProductMembershipRequests = ({
  productId,
}: {
  productId: string;
}) => {
  const { t } = useTranslation();
  const [view, setView] = useState<RequestView>();
  const { data, isSuccess, isError, isFetching, refetch } = useQuery({
    queryKey: [...membershipRequestsQueryKey(productId), 'open'],
    queryFn: () =>
      getDataProductMembershipRequests(productId, { statusGroup: 'open' }),
  });
  const openRequests = data?.data ?? [];
  const count = openRequests.length;
  const hasPendingAdditions = openRequests.some(
    (request) => request.membershipOperation === MembershipOperation.Add
  );
  const closeDrawer = () => {
    setView(undefined);
    void refetch();
  };

  return (
    <section
      aria-label={t('label.membership-requests')}
      className="tw:rounded-lg tw:border tw:border-secondary"
      data-testid="data-product-membership-requests">
      <MembershipPreviewHeader
        count={count}
        hasPendingAdditions={hasPendingAdditions}
        isEmpty={isSuccess && count === 0}
        isFetching={isFetching}
        showRefresh={count > 0 || isError}
        onRefresh={() => void refetch()}
        onView={setView}
      />
      {isError && (
        <p className="tw:px-4 tw:pb-3" role="alert">
          {t('label.error')}
        </p>
      )}
      {count > 0 && (
        <div className="tw:border-t tw:border-secondary">
          <MembershipRequestList
            requests={openRequests.slice(0, PREVIEW_SIZE)}
          />
        </div>
      )}
      {view === 'pending' && (
        <PendingRequestsDrawer requests={openRequests} onClose={closeDrawer} />
      )}
      {view === 'history' && (
        <MembershipHistoryDrawer productId={productId} onClose={closeDrawer} />
      )}
    </section>
  );
};
