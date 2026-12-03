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
import { Badge, Button, Typography } from '@openmetadata/ui-core-components';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { SearchIndex } from '../../../enums/search.enum';
import {
  ChangeRequestStatus,
  MembershipOperation,
} from '../../../generated/governance/changeRequest/changeRequest';
import { getDataProductMembershipRequests } from '../../../rest/changeRequestsAPI';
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

export const DataProductMembershipRequests = ({
  productId,
}: {
  productId: string;
}) => {
  const { t } = useTranslation();
  const {
    data = [],
    isPending,
    isError,
    isFetching,
    refetch,
  } = useQuery({
    queryKey: ['data-product-membership-requests', productId],
    queryFn: () => getDataProductMembershipRequests(productId),
  });
  const ids = [...new Set(data.map((request) => request.entityId))].sort();
  const { data: assetNames } = useQuery({
    queryKey: ['data-product-membership-asset-names', ids],
    queryFn: () => fetchAssetNames(ids),
    enabled: ids.length > 0,
    retry: false,
  });
  const pending = data.filter(
    (request) => request.status === ChangeRequestStatus.Pending
  );
  const hasPendingAdditions = pending.some(
    (request) => request.membershipOperation === MembershipOperation.Add
  );

  return (
    <section
      aria-label={t('label.membership-requests')}
      className="tw:mb-4 tw:rounded-lg tw:border tw:border-secondary"
      data-testid="data-product-membership-requests">
      <div className="tw:flex tw:flex-wrap tw:items-center tw:justify-between tw:gap-2 tw:px-4 tw:py-3">
        <div>
          <div className="tw:flex tw:flex-wrap tw:items-center tw:gap-2">
            <Typography as="h2" size="text-md" weight="semibold">
              {t('label.membership-requests')}
            </Typography>
            {pending.length > 0 && (
              <Badge color="warning" size="sm">
                {t('label.membership-request-pending-count', {
                  count: pending.length,
                })}
              </Badge>
            )}
          </div>
          {hasPendingAdditions && (
            <p className="tw:mt-1 tw:text-sm tw:text-tertiary">
              {t('message.membership-pending-additions-note')}
            </p>
          )}
        </div>
        <Button
          color="secondary"
          isDisabled={isFetching}
          size="sm"
          onPress={() => void refetch()}>
          {t('label.refresh')}
        </Button>
      </div>
      {isError && (
        <p className="tw:px-4 tw:pb-3" role="alert">
          {t('label.error')}
        </p>
      )}
      {!isPending && !isError && data.length === 0 && (
        <p className="tw:px-4 tw:pb-3 tw:text-sm tw:text-tertiary">
          {t('message.no-data-product-membership-requests')}
        </p>
      )}
      {data.length > 0 && (
        <ul className="tw:divide-y tw:divide-secondary tw:border-t tw:border-secondary">
          {data.map((request) => {
            const assetName =
              assetNames?.get(request.entityId) ||
              getNameFromFQN(request.entityFullyQualifiedName) ||
              request.entityFullyQualifiedName;

            const assetNameId = `membership-request-asset-${request.id}`;
            const assetPath = getAssetPath(
              request.entityType,
              request.entityFullyQualifiedName
            );
            const requesterPath = getRequesterPath(request.requestedBy);

            return (
              <li
                className="tw:flex tw:flex-col tw:gap-2 tw:px-4 tw:py-3 tw:sm:flex-row tw:sm:items-start tw:sm:gap-4"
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
                          MEMBERSHIP_OPERATION_LABELS[
                            request.membershipOperation
                          ]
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
      )}
    </section>
  );
};
