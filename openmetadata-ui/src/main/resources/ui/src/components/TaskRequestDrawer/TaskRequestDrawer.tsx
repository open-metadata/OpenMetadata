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
import { Box } from '@openmetadata/ui-core-components';
import { MessagePlusSquare } from '@openmetadata/ui-core-components/icons';
import { useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { isEmpty, noop } from 'lodash';
import { useEffect, useMemo, useRef, useState } from 'react';
import { useForm } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import { Chart } from '../../generated/entity/data/chart';
import { useApplicationStore } from '../../hooks/useApplicationStore';
import TaskPayloadSchemaFields from '../../pages/TasksPage/shared/TaskPayloadSchemaFields';
import { EntityData } from '../../pages/TasksPage/TasksPage.interface';
import { TaskFormSchema } from '../../rest/taskFormSchemasAPI';
import {
  createTask,
  TaskCategory,
  TaskEntityType,
  TaskPayload,
  TaskPriority,
} from '../../rest/tasksAPI';
import { getEntityName } from '../../utils/EntityNameUtils';
import { getEntityFeedLink } from '../../utils/EntityPureUtils';
import { getEntityTaskCountsQueryKey } from '../../utils/FeedUtilsPure';
import { submitAndClose } from '../../utils/FormDrawerUtils';
import { fetchEntityDetail } from '../../utils/TaskEntityFetchUtils';
import { getTaskEntityFQN, getTaskMessage } from '../../utils/TaskFieldUtils';
import {
  applyTaskFormSchemaDefaults,
  getResolvedTaskFormSchema,
} from '../../utils/TaskFormSchemaUtils';
import { showErrorToast, showSuccessToast } from '../../utils/ToastUtils';
import { useFormDrawerWithHook } from '../common/atoms/drawer/useFormDrawer';
import Loader from '../common/Loader/Loader';
import {
  TaskRequestDrawerProps,
  TaskRequestFormValues,
  TaskRequestKind,
  TaskRequestMode,
  TaskTargetValues,
} from './TaskRequestDrawer.interface';
import {
  buildTaskRequestPayload,
  getDefaultTaskAssignees,
  getInitialFormValues,
  getTargetValues,
  getTaskTargetSummary,
  hasVisiblePayloadFields,
  hideTaskPayloadFields,
  needsChartData,
} from './TaskRequestDrawer.utils';
import {
  AssigneesField,
  TARGET_FIELDS,
  TaskPreview,
  TaskTargetCard,
} from './TaskRequestDrawerFields';

interface TaskRequestModeCopy {
  namePrefix: string;
  title: string;
  subtitle: string;
}

const TASK_REQUEST_CONFIG: Record<
  TaskRequestKind,
  {
    taskType: TaskEntityType;
    copy: Record<TaskRequestMode, TaskRequestModeCopy>;
  }
> = {
  [TaskRequestKind.Description]: {
    taskType: TaskEntityType.DescriptionUpdate,
    copy: {
      [TaskRequestMode.Request]: {
        namePrefix: 'Request description',
        title: 'message.request-description',
        subtitle: 'message.task-request-description-subtitle',
      },
      [TaskRequestMode.Update]: {
        namePrefix: 'Update description',
        title: 'message.request-update-description',
        subtitle: 'message.task-update-description-subtitle',
      },
    },
  },
  [TaskRequestKind.Tags]: {
    taskType: TaskEntityType.TagUpdate,
    copy: {
      [TaskRequestMode.Request]: {
        namePrefix: 'Request tags',
        title: 'label.request-tag-plural',
        subtitle: 'message.task-request-tags-subtitle',
      },
      [TaskRequestMode.Update]: {
        namePrefix: 'Update tags',
        title: 'label.update-request-tag-plural',
        subtitle: 'message.task-update-tags-subtitle',
      },
    },
  },
};

const EMPTY_TARGET_VALUES: TaskTargetValues = { description: '', tags: [] };

const TaskRequestDrawer = ({
  target,
  open,
  onClose,
}: TaskRequestDrawerProps) => {
  const { t } = useTranslation();
  const { currentUser } = useApplicationStore();
  const queryClient = useQueryClient();
  const [entityData, setEntityData] = useState<EntityData>({} as EntityData);
  const [chartData, setChartData] = useState<Chart[]>();
  const [taskFormSchema, setTaskFormSchema] = useState<TaskFormSchema>();
  const [extraPayload, setExtraPayload] = useState<TaskPayload>({});
  const [isFormReady, setIsFormReady] = useState(false);
  const closeDrawerRef = useRef<() => void>(noop);
  const form = useForm<TaskRequestFormValues>({
    defaultValues: { assignees: [], newDescription: '', tags: [] },
  });

  const { kind, entityType, field, value, mode } = target;
  const { taskType, copy } = TASK_REQUEST_CONFIG[kind];
  const TargetFields = TARGET_FIELDS[kind];
  const entityFqn = useMemo(
    () => getTaskEntityFQN(entityType, target.entityFqn),
    [entityType, target.entityFqn]
  );
  const isEntityLoaded =
    !isEmpty(entityData) &&
    (!needsChartData(target) || chartData !== undefined);

  const current = useMemo(
    () =>
      isEntityLoaded
        ? getTargetValues(target, entityData, chartData)
        : EMPTY_TARGET_VALUES,
    [isEntityLoaded, target, entityData, chartData]
  );
  const draftTarget = useMemo(
    () => ({ entityType, entityFqn, fieldFqn: current.fieldFqn }),
    [entityType, entityFqn, current.fieldFqn]
  );
  const defaultAssignees = useMemo(
    () => getDefaultTaskAssignees(entityData, currentUser?.id),
    [entityData, currentUser?.id]
  );
  const summary = useMemo(
    () =>
      isEntityLoaded ? getTaskTargetSummary(target, entityData) : undefined,
    [isEntityLoaded, target, entityData]
  );
  const taskName = useMemo(
    () =>
      getTaskMessage({
        value: value ?? null,
        entityType,
        entityData,
        field: field ?? null,
        startMessage: copy[mode].namePrefix,
      }).trimEnd(),
    [value, entityType, entityData, field, copy, mode]
  );
  const extraUiSchema = useMemo(
    () => hideTaskPayloadFields(kind, taskFormSchema?.uiSchema),
    [kind, taskFormSchema?.uiSchema]
  );
  const showExtraFields = hasVisiblePayloadFields(
    taskFormSchema?.formSchema,
    extraUiSchema
  );

  useEffect(() => {
    fetchEntityDetail(entityType, entityFqn, setEntityData, setChartData);
  }, [entityType, entityFqn]);

  useEffect(() => {
    getResolvedTaskFormSchema(taskType, TaskCategory.MetadataUpdate).then(
      setTaskFormSchema
    );
  }, [taskType]);

  useEffect(() => {
    if (!isEntityLoaded || isFormReady) {
      return;
    }
    form.reset(getInitialFormValues(mode, current, defaultAssignees.assignees));
    setIsFormReady(true);
  }, [isEntityLoaded, isFormReady, form, defaultAssignees, mode, current]);

  const createRequestTask = async ({
    assignees,
    newDescription,
    tags,
  }: TaskRequestFormValues) => {
    try {
      await createTask({
        name: taskName,
        category: TaskCategory.MetadataUpdate,
        type: taskType,
        priority: TaskPriority.Medium,
        about: getEntityFeedLink(entityType, entityFqn),
        assignees: assignees.map((assignee) => assignee.name ?? ''),
        payload: applyTaskFormSchemaDefaults(
          {
            ...extraPayload,
            ...buildTaskRequestPayload({
              target,
              current,
              proposed: { newDescription, tags },
              uiSchema: taskFormSchema?.uiSchema,
            }),
          },
          taskFormSchema?.formSchema
        ),
      });
      void queryClient.invalidateQueries({
        queryKey: getEntityTaskCountsQueryKey(entityFqn),
      });
      showSuccessToast(
        t('server.create-entity-success', { entity: t('label.task') })
      );
    } catch (error) {
      showErrorToast(error as AxiosError);

      throw error;
    }
  };

  const formFields = summary && (
    <>
      <TaskTargetCard summary={summary} />
      <AssigneesField
        control={form.control}
        currentUserId={currentUser?.id}
        defaultSource={defaultAssignees.source}
        entityLabel={getEntityName(entityData)}
        initialOptions={defaultAssignees.assignees}
      />
      <TargetFields
        control={form.control}
        current={current}
        draftTarget={draftTarget}
        mode={mode}
      />
      {showExtraFields && (
        <TaskPayloadSchemaFields
          payload={extraPayload}
          schema={taskFormSchema?.formSchema}
          uiSchema={extraUiSchema}
          onChange={setExtraPayload}
        />
      )}
      <TaskPreview taskName={taskName} />
    </>
  );

  const formBody = isFormReady ? (
    formFields
  ) : (
    <Box className="tw:py-10" justify="center">
      <Loader />
    </Box>
  );

  const { formDrawer, closeDrawer } =
    useFormDrawerWithHook<TaskRequestFormValues>({
      ariaLabel: t(copy[mode].title),
      testId: 'task-request-drawer',
      title: t(copy[mode].title),
      header: {
        icon: MessagePlusSquare,
        subtitle: t(copy[mode].subtitle),
      },
      hookForm: form,
      formHint: { display: 'popover' },
      form: formBody,
      open,
      submitLabel: t('label.send-for-approval'),
      submitTestId: 'submit-task-request',
      cancelTestId: 'cancel-task-request',
      onClose,
      onSubmit: (values) =>
        submitAndClose(values, createRequestTask, () =>
          closeDrawerRef.current()
        ),
    });

  closeDrawerRef.current = closeDrawer;

  return formDrawer;
};

export default TaskRequestDrawer;
