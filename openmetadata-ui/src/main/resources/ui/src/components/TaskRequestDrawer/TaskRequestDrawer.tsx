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
import { isDescriptionContentEmpty } from '../../utils/BlockEditorPureUtils';
import { getEntityName } from '../../utils/EntityNameUtils';
import { getEntityFeedLink } from '../../utils/EntityPureUtils';
import { getEntityTaskCountsQueryKey } from '../../utils/FeedUtilsPure';
import { submitAndClose } from '../../utils/FormDrawerUtils';
import { fetchEntityDetail } from '../../utils/TaskEntityFetchUtils';
import { buildTaskFieldPath } from '../../utils/TaskFieldPathUtils';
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
  TaskRequestMode,
} from './TaskRequestDrawer.interface';
import {
  getDefaultTaskAssignees,
  getDescriptionPayloadFields,
  getTargetDescription,
  getTaskTargetSummary,
  hasVisiblePayloadFields,
  hideDescriptionPayloadFields,
} from './TaskRequestDrawer.utils';
import {
  AssigneesField,
  CurrentDescription,
  DescriptionField,
  TaskPreview,
  TaskTargetCard,
} from './TaskRequestDrawerFields';

const TASK_NAME_PREFIX: Record<TaskRequestMode, string> = {
  [TaskRequestMode.Request]: 'Request description',
  [TaskRequestMode.Update]: 'Update description',
};

const DRAWER_COPY: Record<
  TaskRequestMode,
  { title: string; subtitle: string }
> = {
  [TaskRequestMode.Request]: {
    title: 'message.request-description',
    subtitle: 'message.task-request-description-subtitle',
  },
  [TaskRequestMode.Update]: {
    title: 'message.request-update-description',
    subtitle: 'message.task-update-description-subtitle',
  },
};

const TaskRequestDrawer = ({
  target,
  open,
  onClose,
}: TaskRequestDrawerProps) => {
  const { t } = useTranslation();
  const { currentUser } = useApplicationStore();
  const queryClient = useQueryClient();
  const [entityData, setEntityData] = useState<EntityData>({} as EntityData);
  const [taskFormSchema, setTaskFormSchema] = useState<TaskFormSchema>();
  const [extraPayload, setExtraPayload] = useState<TaskPayload>({});
  const [isFormReady, setIsFormReady] = useState(false);
  const closeDrawerRef = useRef<() => void>(noop);
  const form = useForm<TaskRequestFormValues>({
    defaultValues: { assignees: [], newDescription: '' },
  });

  const { entityType, field, value, mode } = target;
  const isUpdate = mode === TaskRequestMode.Update;
  const entityFqn = useMemo(
    () => getTaskEntityFQN(entityType, target.entityFqn),
    [entityType, target.entityFqn]
  );
  const isEntityLoaded = !isEmpty(entityData);

  const currentDescription = useMemo(
    () => (isEntityLoaded ? getTargetDescription(target, entityData) : ''),
    [isEntityLoaded, target, entityData]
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
        startMessage: TASK_NAME_PREFIX[mode],
      }).trimEnd(),
    [value, entityType, entityData, field, mode]
  );
  const extraUiSchema = useMemo(
    () => hideDescriptionPayloadFields(taskFormSchema?.uiSchema),
    [taskFormSchema?.uiSchema]
  );
  const showExtraFields = hasVisiblePayloadFields(
    taskFormSchema?.formSchema,
    extraUiSchema
  );

  useEffect(() => {
    fetchEntityDetail(entityType, entityFqn, setEntityData);
  }, [entityType, entityFqn]);

  useEffect(() => {
    getResolvedTaskFormSchema(
      TaskEntityType.DescriptionUpdate,
      TaskCategory.MetadataUpdate
    ).then(setTaskFormSchema);
  }, []);

  useEffect(() => {
    if (!isEntityLoaded || isFormReady) {
      return;
    }
    form.reset({
      assignees: defaultAssignees.assignees,
      newDescription: isUpdate ? currentDescription : '',
    });
    setIsFormReady(true);
  }, [
    isEntityLoaded,
    isFormReady,
    form,
    defaultAssignees,
    isUpdate,
    currentDescription,
  ]);

  const createDescriptionTask = async ({
    assignees,
    newDescription,
  }: TaskRequestFormValues) => {
    const { fieldPathField, currentValueField, editedValueField } =
      getDescriptionPayloadFields(taskFormSchema?.uiSchema);

    try {
      await createTask({
        name: taskName,
        category: TaskCategory.MetadataUpdate,
        type: TaskEntityType.DescriptionUpdate,
        priority: TaskPriority.Medium,
        about: getEntityFeedLink(entityType, entityFqn),
        assignees: assignees.map((assignee) => assignee.name ?? ''),
        payload: applyTaskFormSchemaDefaults(
          {
            ...extraPayload,
            [fieldPathField]: buildTaskFieldPath(field, value, 'description'),
            [currentValueField]: currentDescription,
            [editedValueField]: isDescriptionContentEmpty(newDescription)
              ? ''
              : newDescription,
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
      {isUpdate && <CurrentDescription description={currentDescription} />}
      <DescriptionField
        control={form.control}
        currentDescription={currentDescription}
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
      ariaLabel: t(DRAWER_COPY[mode].title),
      testId: 'task-request-drawer',
      title: t(DRAWER_COPY[mode].title),
      header: {
        icon: MessagePlusSquare,
        subtitle: t(DRAWER_COPY[mode].subtitle),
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
        submitAndClose(values, createDescriptionTask, () =>
          closeDrawerRef.current()
        ),
    });

  closeDrawerRef.current = closeDrawer;

  return formDrawer;
};

export default TaskRequestDrawer;
