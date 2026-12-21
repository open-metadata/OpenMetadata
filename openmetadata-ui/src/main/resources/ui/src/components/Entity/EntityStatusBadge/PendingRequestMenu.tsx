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
import { Button } from '@openmetadata/ui-core-components';
import { Clock } from '@openmetadata/ui-core-components/icons';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { PLACEHOLDER_TASK_ID, ROUTES } from '../../../constants/constants';
import { EntityType } from '../../../enums/entity.enum';
import { EntityStatus } from '../../../generated/entity/data/glossaryTerm';
import { getEntityStatusClass } from '../../../utils/EntityStatusUtils';
import { getEntityTasksPath } from '../../../utils/TaskNavigationUtils';
import { INBOX_TASK_ID_PARAM } from '../../discovery/personal-space/personalSpace.constants';
import {
  STAGE_REQUESTED,
  STAGE_TRIGGER_CLASS,
} from './EntityStageBadge.constants';
import { StagePill } from './StagePill';

interface PendingRequestMenuProps {
  requestedStage: EntityStatus;
  entityType?: string;
  fqn?: string;
  requestTaskId?: string;
}

/** The pending request's badge, which opens its task; it is withdrawn from the asset's ⋮ menu. */
export const PendingRequestMenu = ({
  requestedStage,
  entityType,
  fqn,
  requestTaskId,
}: PendingRequestMenuProps) => {
  const { t } = useTranslation();
  const navigate = useNavigate();

  // The request opens where the asset's other tasks are, already selected there.
  const getRequestTaskPath = (taskId: string) =>
    entityType && fqn
      ? `${getEntityTasksPath(
          entityType as EntityType,
          fqn
        )}?${INBOX_TASK_ID_PARAM}=${encodeURIComponent(taskId)}`
      : ROUTES.TASK_DETAIL.replace(PLACEHOLDER_TASK_ID, taskId);

  const label = STAGE_REQUESTED[requestedStage]
    ? t(STAGE_REQUESTED[requestedStage])
    : t('label.stage-requested', { stage: requestedStage });
  // The target stage's own colour, with a clock for "not there yet".
  const pill = (
    <StagePill
      dataTestId="lifecycle-request-badge"
      icon={Clock}
      showChevron={false}
      status={getEntityStatusClass(requestedStage)}>
      {label}
    </StagePill>
  );

  return requestTaskId ? (
    <Button
      noTextPadding
      className={STAGE_TRIGGER_CLASS}
      color="tertiary"
      data-testid="lifecycle-request-trigger"
      size="sm"
      onPress={() => navigate(getRequestTaskPath(requestTaskId))}>
      {pill}
    </Button>
  ) : (
    pill
  );
};
