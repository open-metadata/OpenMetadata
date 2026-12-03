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
import { Button, Typography } from '@openmetadata/ui-core-components';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { getDataProductMembershipRequests } from '../../../rest/changeRequestsAPI';
import { formatDateTime } from '../../../utils/date-time/DateTimeUtils';

export const DataProductMembershipRequests = ({
  productId,
}: {
  productId: string;
}) => {
  const { t } = useTranslation();
  const { data, isPending, isError, isFetching, refetch } = useQuery({
    queryKey: ['data-product-membership-requests', productId],
    queryFn: () => getDataProductMembershipRequests(productId),
  });

  return (
    <section
      aria-label={t('label.membership-approvals')}
      className="tw:mb-4 tw:rounded-lg tw:border tw:border-secondary tw:p-4"
      data-testid="data-product-membership-requests">
      <div className="tw:flex tw:items-center tw:justify-between">
        <Typography as="h2" size="text-md" weight="semibold">
          {t('label.membership-approvals')}
        </Typography>
        <Button
          color="secondary"
          isDisabled={isFetching}
          size="sm"
          onPress={() => void refetch()}>
          {t('label.refresh')}
        </Button>
      </div>
      {isError && <p role="alert">{t('label.error')}</p>}
      {!isPending && !isError && data?.length === 0 && (
        <p>{t('message.no-data-product-membership-requests')}</p>
      )}
      {data && data.length > 0 && (
        <ul className="tw:mt-3 tw:space-y-2">
          {data.map((request) => (
            <li
              className="tw:rounded-md tw:border tw:border-secondary tw:p-3"
              key={request.id}>
              <p className="tw:break-all tw:font-semibold">
                {request.entityFullyQualifiedName}
              </p>
              <p>
                {t('label.status')}: {request.status}
              </p>
              <p>
                {t('label.requested-by')}: {request.requestedBy}
              </p>
              <p>{formatDateTime(request.createdAt)}</p>
              {request.statusReason && <p>{request.statusReason}</p>}
              {request.taskId && (
                <Link to={`/tasks/${encodeURIComponent(request.taskId)}`}>
                  {t('label.task')}
                </Link>
              )}
            </li>
          ))}
        </ul>
      )}
    </section>
  );
};
