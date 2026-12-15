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
import { TFunction } from 'i18next';
import { EntityStatus } from '../../../generated/entity/data/glossaryTerm';
import { STAGE_ACTION } from './EntityStageBadge.constants';

/** The menu and dialog label for requesting a stage: its own verb, or "Move to <stage>". */
export const getStageActionLabel = (t: TFunction, stage: EntityStatus) => {
  const action = STAGE_ACTION[stage];

  return action ? t(action) : t('label.move-to-stage', { stage });
};

const EXIT_DESCRIPTION: Partial<Record<EntityStatus, string>> = {
  [EntityStatus.Deprecated]: 'message.deprecate-entity-description',
  [EntityStatus.Archived]: 'message.archive-entity-description',
};

/** Name and description of the manage-menu entry that asks the lifecycle for `stage`. */
export const getLifecycleMenuEntry = (
  t: TFunction,
  status: EntityStatus,
  stage: EntityStatus
) => {
  const exitDescription = EXIT_DESCRIPTION[stage];
  // Leaving an exit back into the lifecycle reads as a restore.
  const isRestore = Boolean(EXIT_DESCRIPTION[status]);

  if (exitDescription) {
    return {
      name: getStageActionLabel(t, stage),
      description: t(exitDescription),
    };
  }

  return isRestore
    ? {
        name: t('label.restore-to-stage', { stage }),
        description: t('message.restore-to-stage-description', { stage }),
      }
    : {
        name: getStageActionLabel(t, stage),
        description: t('message.move-to-stage-description', { stage }),
      };
};
