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
import { RefreshCcw01, XCircle } from '@openmetadata/ui-core-components/icons';
import { ReactNode, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityStatus } from '../../../generated/entity/data/glossaryTerm';
import { LifecycleRequests } from '../../../hooks/useLifecycleRequests';
import { ManageMenuItem } from '../../common/EntityPageInfos/ManageButton/ManageMenu';
import { ManageButtonItemLabel } from '../../common/ManageButtonContentItem/ManageButtonContentItem.component';
import { StatusRequestModal } from './StatusRequestModal';
import { WithdrawRequestModal } from './WithdrawRequestModal';

/**
 * The asset's lifecycle moves as entries of its manage (⋮) menu: one "Change status" entry while
 * its lifecycle offers any stage on request, and withdrawing the pending request. `items` go in the
 * menu; `modals` render once beside it.
 */
export const useLifecycleManageMenu = (
  // An asset without a stage is treated as Approved, as its badge shows it.
  status: EntityStatus = EntityStatus.Approved,
  { stages, pending, request, withdraw }: LifecycleRequests,
  closeMenu: () => void,
  entityName?: string
): { items: ManageMenuItem[]; modals: ReactNode } => {
  const { t } = useTranslation();
  const [isRequesting, setIsRequesting] = useState(false);
  const [isConfirmingWithdraw, setIsConfirmingWithdraw] = useState(false);

  const changeStatusItems: ManageMenuItem[] = stages.length
    ? [
        {
          key: 'change-status-button',
          label: (
            <ManageButtonItemLabel
              description={t('message.change-status-description')}
              icon={RefreshCcw01}
              id="change-status-button"
              name={t('label.change-entity', { entity: t('label.status') })}
            />
          ),
          onClick: (e) => {
            e.domEvent.stopPropagation();
            setIsRequesting(true);
            closeMenu();
          },
        },
      ]
    : [];

  const withdrawItems: ManageMenuItem[] =
    pending && withdraw
      ? [
          {
            key: 'withdraw-lifecycle-request',
            label: (
              <ManageButtonItemLabel
                description={t('message.withdraw-stage-request-description', {
                  stage: pending.stage,
                })}
                icon={XCircle}
                id="withdraw-lifecycle-request"
                name={t('label.withdraw-request')}
              />
            ),
            onClick: (e) => {
              e.domEvent.stopPropagation();
              setIsConfirmingWithdraw(true);
              closeMenu();
            },
          },
        ]
      : [];

  const modals = (
    <>
      {isRequesting && (
        <StatusRequestModal
          currentStage={status}
          entityName={entityName}
          initialStage={stages[0]}
          stages={stages}
          onCancel={() => setIsRequesting(false)}
          onSubmit={request}
        />
      )}
      {pending && withdraw && (
        <WithdrawRequestModal
          requestedStage={pending.stage}
          status={status}
          visible={isConfirmingWithdraw}
          onClose={() => setIsConfirmingWithdraw(false)}
          onWithdraw={withdraw}
        />
      )}
    </>
  );

  return { items: [...changeStatusItems, ...withdrawItems], modals };
};
