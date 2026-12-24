/*
 *  Copyright 2023 Collate.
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

import { Box, ButtonUtility } from '@openmetadata/ui-core-components';
import { MessagePlusSquare } from '@openmetadata/ui-core-components/icons';
import { isEmpty } from 'lodash';
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import {
  TaskRequestKind,
  TaskRequestMode,
} from '../../../components/TaskRequestDrawer/TaskRequestDrawer.interface';
import { useTaskRequestDrawer } from '../../../components/TaskRequestDrawer/useTaskRequestDrawer';
import { ENTITY_TASKS_TOOLTIP } from '../../../constants/entity.constants';
import { EntityField } from '../../../constants/Feeds.constants';
import { TagSource } from '../../../generated/type/tagLabel';
import { getFieldThreadElement } from '../../../utils/FeedElementUtils';
import { getPartialNameFromTableFQN } from '../../../utils/FqnUtils';
import {
  getEntityTaskDetails,
  getEntityTaskTarget,
  quoteTaskFieldName,
} from '../../../utils/TaskFieldUtils';
import {
  getRequestTagsPath,
  getUpdateTagsPath,
} from '../../../utils/TaskNavigationUtils';
import { EntityTasksProps } from './EntityTasks.interface';

const EntityTasks = ({
  data,
  tagSource,
  entityFqn,
  entityType,
  entityTaskType,
  onThreadLinkSelect,
}: EntityTasksProps) => {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { openTaskRequest, taskRequestDrawer } = useTaskRequestDrawer();

  const { fqnPart, entityField } = useMemo(
    () => getEntityTaskDetails(entityType),
    [entityType]
  );

  const fieldName = useMemo(
    () => getPartialNameFromTableFQN(data.fqn ?? '', fqnPart),
    [data.fqn, fqnPart]
  );
  const columnName = quoteTaskFieldName(fieldName);
  const taskTarget = useMemo(
    () => getEntityTaskTarget(entityType, fieldName),
    [entityType, fieldName]
  );

  const handleTask = (hasData: boolean) => {
    if (entityTaskType === EntityField.DESCRIPTION) {
      openTaskRequest({
        kind: TaskRequestKind.Description,
        mode: hasData ? TaskRequestMode.Update : TaskRequestMode.Request,
        entityType,
        entityFqn,
        field: taskTarget.field,
        value: taskTarget.value,
      });
    } else {
      navigate(
        (hasData ? getUpdateTagsPath : getRequestTagsPath)(
          entityType,
          entityFqn,
          taskTarget.field,
          taskTarget.value
        )
      );
    }
  };

  const taskElement = useMemo(() => {
    const hasData = !isEmpty(data.field);

    return (
      <ButtonUtility
        className="hover-cell-icon"
        data-testid="task-element"
        icon={MessagePlusSquare}
        size="xs"
        tooltip={
          hasData
            ? t(ENTITY_TASKS_TOOLTIP[entityTaskType].update)
            : t(ENTITY_TASKS_TOOLTIP[entityTaskType].request)
        }
        onClick={() => handleTask(hasData)}
      />
    );
  }, [data.field]);

  return (
    <Box inline align="center" data-testid="entity-task" gap={2}>
      {/*  Request and Update Tasks */}
      {tagSource !== TagSource.Glossary && taskElement}

      {/*  List Conversation */}
      {getFieldThreadElement(
        onThreadLinkSelect,
        entityType,
        entityFqn,
        columnName,
        entityField,
        entityTaskType
      )}
      {taskRequestDrawer}
    </Box>
  );
};

export default EntityTasks;
