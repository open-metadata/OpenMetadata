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
import { Alert } from '@openmetadata/ui-core-components';
import { useTranslation } from 'react-i18next';
import { EntityType } from '../../../../enums/entity.enum';
import { useGlossaryTermPendingAssets } from '../../../../hooks/useGlossaryTermPendingAssets';
import { Task, TaskEntityType } from '../../../../rest/tasksAPI';
import { getEntityName } from '../../../../utils/EntityNameUtils';

export interface GlossaryTermApprovalPendingAssetsProps {
  task: Task;
}

/**
 * Tells the reviewer of a glossary term's approval task how many assets the
 * approval will tag: the assets the term is held on until it is approved.
 */
const GlossaryTermApprovalPendingAssets = ({
  task,
}: GlossaryTermApprovalPendingAssetsProps) => {
  const { t } = useTranslation();
  const isTermApproval =
    task.type === TaskEntityType.RequestApproval &&
    task.about?.type === EntityType.GLOSSARY_TERM;
  const { pendingAssets, hasMorePendingAssets } = useGlossaryTermPendingAssets(
    isTermApproval ? task.about?.id : undefined,
    false
  );

  return isTermApproval && pendingAssets.length > 0 ? (
    <Alert
      data-testid="glossary-term-approval-pending-assets"
      title={t('message.approving-term-applies-to-pending-assets', {
        term: task.about ? getEntityName(task.about) : '',
        count: pendingAssets.length,
        countLabel: hasMorePendingAssets
          ? `${pendingAssets.length}+`
          : `${pendingAssets.length}`,
      })}
      variant="brand"
    />
  ) : null;
};

export default GlossaryTermApprovalPendingAssets;
