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
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { EntityStatus } from '../../../generated/entity/data/glossaryTerm';
import ConfirmationModal from '../../Modals/ConfirmationModal/ConfirmationModal';

interface WithdrawRequestModalProps {
  visible: boolean;
  status: EntityStatus;
  requestedStage: EntityStatus;
  onClose: () => void;
  onWithdraw: () => void | Promise<void>;
}

export const WithdrawRequestModal = ({
  visible,
  status,
  requestedStage,
  onClose,
  onWithdraw,
}: WithdrawRequestModalProps) => {
  const { t } = useTranslation();
  const [isWithdrawing, setIsWithdrawing] = useState(false);

  const confirmWithdraw = async () => {
    setIsWithdrawing(true);
    try {
      await onWithdraw();
    } finally {
      setIsWithdrawing(false);
      onClose();
    }
  };

  return (
    <ConfirmationModal
      isDestructive
      bodyText={t('message.withdraw-stage-request-confirm', {
        stage: requestedStage,
        current: status,
      })}
      cancelText={t('label.cancel')}
      confirmText={t('label.withdraw-request')}
      header={t('label.withdraw-request-question')}
      isLoading={isWithdrawing}
      visible={visible}
      width={400}
      onCancel={onClose}
      onConfirm={confirmWithdraw}
    />
  );
};
