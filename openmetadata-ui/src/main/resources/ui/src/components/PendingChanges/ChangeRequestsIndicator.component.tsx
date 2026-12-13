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
import { Badge, Button } from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ChangeRequest } from '../../generated/governance/changeRequest/changeRequest';
import { useApplicationStore } from '../../hooks/useApplicationStore';
import { useApprovalEnforcedEntityTypesStore } from '../../hooks/useApprovalEnforcedEntityTypesStore';
import { getChangeRequestsForEntity } from '../../rest/changeRequestsAPI';
import { PENDING_CHANGE_EVENT } from '../../rest/pendingChangeInterceptor';
import { showErrorToast } from '../../utils/ToastUtils';
import ReviewPendingChangesModal from './ReviewPendingChanges/ReviewPendingChangesModal.component';

interface ChangeRequestsIndicatorProps {
  entityId: string;
  entityType: string;
}

/**
 * Shows the change requests waiting for approval on an asset whose type an Enforce-mode workflow
 * gates. The asset itself keeps serving its published values; these are the proposals, opened for
 * review in the pending changes modal.
 */
const ChangeRequestsIndicator = ({
  entityId,
  entityType,
}: ChangeRequestsIndicatorProps) => {
  const { t } = useTranslation();
  const { currentUser } = useApplicationStore();
  const [requests, setRequests] = useState<ChangeRequest[]>([]);
  const [isOpen, setIsOpen] = useState(false);
  const { entityTypes, fetchEntityTypes } =
    useApprovalEnforcedEntityTypesStore();
  const isEnforced = entityTypes?.includes(entityType) ?? false;

  // Reads again once a workflow change invalidates the gated types.
  useEffect(() => {
    void fetchEntityTypes();
  }, [entityTypes, fetchEntityTypes]);

  const fetchRequests = useCallback(async () => {
    if (!entityId || !isEnforced) {
      return;
    }
    try {
      // Ask the server for the open group only. The server owns the open set (Pending/Approved)
      // and reads it whole, so closed history cannot crowd the open requests out of the page and
      // the badge cannot disagree with the server about what "open" means.
      const open = await getChangeRequestsForEntity(entityId, 'open');
      setRequests(open);
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  }, [entityId, isEnforced]);

  useEffect(() => {
    void fetchRequests();
    window.addEventListener(PENDING_CHANGE_EVENT, fetchRequests);

    return () =>
      window.removeEventListener(PENDING_CHANGE_EVENT, fetchRequests);
  }, [fetchRequests]);

  // Stable between reads, so the modal re-reads its tasks and votes only when the requests do.
  const ordered = useMemo(
    () =>
      [...requests].sort(
        (a, b) =>
          Number(b.requestedBy === currentUser?.name) -
          Number(a.requestedBy === currentUser?.name)
      ),
    [requests, currentUser?.name]
  );

  if (!isEnforced) {
    return null;
  }

  // Nothing to review leaves no button; an open modal stays while its last request is decided.
  return (
    <>
      {requests.length > 0 && (
        <Button
          className="tw:shrink-0 tw:whitespace-nowrap"
          color="secondary"
          data-testid="pending-change-requests"
          iconTrailing={
            <Badge color="brand" size="sm">
              {requests.length}
            </Badge>
          }
          size="sm"
          onClick={() => setIsOpen(true)}>
          {t('label.pending-changes')}
        </Button>
      )}
      {isOpen && (
        <ReviewPendingChangesModal
          requests={ordered}
          onChange={fetchRequests}
          onClose={() => setIsOpen(false)}
        />
      )}
    </>
  );
};

export default ChangeRequestsIndicator;
