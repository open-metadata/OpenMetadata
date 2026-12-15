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
  Archive,
  FlipBackward,
  SlashCircle01,
  XCircle,
} from '@openmetadata/ui-core-components/icons';
import { ReactNode, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityStatus } from '../../../generated/entity/data/glossaryTerm';
import { LifecycleRequests } from '../../../hooks/useLifecycleRequests';
import { stageKey } from '../../../utils/governance/lifecycle/LifecycleRequest.utils';
import { ManageMenuItem } from '../../common/EntityPageInfos/ManageButton/ManageMenu';
import { ManageButtonItemLabel } from '../../common/ManageButtonContentItem/ManageButtonContentItem.component';
import { getLifecycleMenuEntry } from './EntityStageBadge.utils';
import { StatusRequestModal } from './StatusRequestModal';
import { WithdrawRequestModal } from './WithdrawRequestModal';

const STAGE_ICON = {
  [EntityStatus.Deprecated]: SlashCircle01,
  [EntityStatus.Archived]: Archive,
} as Partial<Record<EntityStatus, typeof Archive>>;

/**
 * The asset's lifecycle moves as entries of its manage (⋮) menu: one per stage its lifecycle
 * offers on request, or withdrawing the pending request. `items` go in the menu; `modals` render
 * once beside it.
 */
export const useLifecycleManageMenu = (
  // An asset without a stage is treated as Approved, as its badge shows it.
  status: EntityStatus = EntityStatus.Approved,
  { stages, pending, request, withdraw }: LifecycleRequests,
  closeMenu: () => void
): { items: ManageMenuItem[]; modals: ReactNode } => {
  const { t } = useTranslation();
  const [requesting, setRequesting] = useState<EntityStatus>();
  const [isConfirmingWithdraw, setIsConfirmingWithdraw] = useState(false);

  const stageItems: ManageMenuItem[] = stages.map((stage) => {
    const { name, description } = getLifecycleMenuEntry(t, status, stage);
    const id = `request-${stageKey(stage)}-button`;

    return {
      key: id,
      label: (
        <ManageButtonItemLabel
          description={description}
          icon={STAGE_ICON[stage] ?? FlipBackward}
          id={id}
          name={name}
        />
      ),
      onClick: (e) => {
        e.domEvent.stopPropagation();
        setRequesting(stage);
        closeMenu();
      },
    };
  });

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
      {requesting && (
        <StatusRequestModal
          initialStage={requesting}
          stages={stages}
          onCancel={() => setRequesting(undefined)}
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

  return { items: [...stageItems, ...withdrawItems], modals };
};
