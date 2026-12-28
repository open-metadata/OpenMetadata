/*
 *  Copyright 2024 Collate.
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
  BadgeColors,
  Box,
  ButtonUtility,
  Typography,
} from '@openmetadata/ui-core-components';
import { XClose } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { FC } from 'react';
import { useTranslation } from 'react-i18next';
import { Task, TaskEntityStatus } from '../../../rest/tasksAPI';
import { getEntityName } from '../../../utils/EntityNameUtils';
import { getTaskDisplayId } from '../../../utils/TaskNavigationUtils';
import { getTaskTypeMessageKey } from '../../Entity/Task/MetadataCompletionTask/MetadataCompletionTask.utils';

interface TaskPanelHeaderProps {
  task: Task;
  className?: string;
  onCancel?: () => void;
}

const TaskPanelHeader: FC<TaskPanelHeaderProps> = ({
  task,
  className,
  onCancel,
}) => {
  const { t } = useTranslation();

  const taskTypeLabel = getTaskTypeMessageKey(task) ?? 'label.task';
  let statusColor: BadgeColors = 'success';
  if (task.status === TaskEntityStatus.Open) {
    statusColor = 'blue';
  } else if (task.status === TaskEntityStatus.Granted) {
    statusColor = 'blue-light';
  }

  return (
    <div
      className={classNames(
        'feed-panel-header tw:border-b tw:border-secondary tw:bg-secondary tw:p-4',
        className
      )}>
      <Box align="center" className="w-full" gap={2} justify="between">
        <Box direction="col">
          <Typography className="font-semibold text-md">
            {`#${getTaskDisplayId(task.taskId)} `}
            {t(taskTypeLabel)}
          </Typography>
          {task.about && (
            <Typography className="text-sm" color="secondary">
              {getEntityName(task.about)}
            </Typography>
          )}
        </Box>
        <Box align="center" gap={2}>
          <Badge
            className="task-status-badge"
            color={statusColor}
            size="sm"
            type="color">
            {task.status}
          </Badge>
          {onCancel && (
            <ButtonUtility
              data-testid="close-drawer-button"
              icon={XClose}
              size="lg"
              tooltip={t('label.close')}
              onClick={onCancel}
            />
          )}
        </Box>
      </Box>
    </div>
  );
};

export default TaskPanelHeader;
