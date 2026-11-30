<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.

  Official RequestDescriptionPage / UpdateDescriptionPage. One Vue page
  with a mode prop for:
  /request-description/:entityType/:fqn and
  /update-description/:entityType/:fqn.

  createTask(type=DescriptionUpdate, category=MetadataUpdate, priority=Medium).
-->
<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { useRoute, useRouter } from 'vue-router';
import { Form, Input, Spin, message } from 'ant-design-vue';
import { createTask } from '@/api/tasks';
import TaskAssigneesSelect from '@/components/collaboration/TaskAssigneesSelect.vue';
import TaskFormLayout from '@/components/collaboration/TaskFormLayout.vue';
import TaskPayloadSchemaFields from '@/components/collaboration/TaskPayloadSchemaFields.vue';
import { getDecodedFqn } from '@/utils/fqnPaths';
import { getEntityFeedLink } from '@/utils/entityLink';
import {
  applyTaskFormSchemaDefaults,
  getResolvedTaskFormSchema,
} from '@/utils/taskFormSchema';
import { fetchEntityDetail } from '@/utils/taskEntityFetch';
import { getEntityTasksPath } from '@/utils/taskNavigation';
import {
  getColumnObjectByPath,
  getDescriptionTaskFieldPath,
  getTaskAssignee,
  getTaskEntityFQN,
  getTaskFieldColumns,
  getTaskMessage,
  TASK_SANITIZE_VALUE_REGEX,
  type TaskAssigneeOption,
  type TaskEntityData,
} from '@/utils/taskField';
import type { TaskFormSchema } from '@/api/taskFormSchemas';

const props = defineProps<{
  mode: 'request' | 'update';
  entityType: string;
  fqn: string;
}>();

const { t } = useI18n();
const route = useRoute();
const router = useRouter();

const entityData = ref<TaskEntityData | null>(null);
const title = ref('');
const assignees = ref<TaskAssigneeOption[]>([]);
const assigneeOptions = ref<TaskAssigneeOption[]>([]);
const payload = ref<Record<string, unknown>>({});
const taskFormSchema = ref<TaskFormSchema>();
const isLoading = ref(false);
const isBootstrapping = ref(true);
const loadError = ref<string | null>(null);

const entityFQN = computed(() => getTaskEntityFQN(props.entityType, getDecodedFqn(props.fqn)));
const fieldParam = computed(() => {
  const value = route.query.field;
  return typeof value === 'string' ? value : null;
});
const valueParam = computed(() => {
  const value = route.query.value;
  return typeof value === 'string' ? value : null;
});

const taskMessage = computed(() =>
  getTaskMessage({
    value: valueParam.value,
    entityType: props.entityType,
    entityData: entityData.value ?? {},
    field: fieldParam.value,
    startMessage: props.mode === 'update' ? 'Update description' : 'Request description',
  }),
);

const submitLabel = computed(() =>
  payload.value.newDescription ? t('label.suggest') : t('label.save'),
);

function currentDescription(entity: TaskEntityData): string {
  if (props.mode !== 'update') {
    return '';
  }
  const sanitizeValue = valueParam.value?.replaceAll(TASK_SANITIZE_VALUE_REGEX, '') ?? '';
  const fieldPathSegments = sanitizeValue.split('.').filter(Boolean);
  const columnObject = getColumnObjectByPath(
    fieldPathSegments,
    getTaskFieldColumns(props.entityType, entity, fieldParam.value),
    props.entityType,
    entity.charts ?? [],
  );
  if (columnObject.description || fieldPathSegments.length > 0) {
    return columnObject.description ?? '';
  }
  return entity.description ?? '';
}

function seedPayload(entity: TaskEntityData): void {
  const description = currentDescription(entity);
  const next = applyTaskFormSchemaDefaults(
    {
      fieldPath: getDescriptionTaskFieldPath(fieldParam.value, valueParam.value),
      currentDescription: description,
      newDescription: description,
    },
    taskFormSchema.value?.formSchema,
  );
  payload.value = next;
}

watch(
  () => [props.entityType, entityFQN.value] as const,
  async ([entityType, fqn]) => {
    isBootstrapping.value = true;
    loadError.value = null;
    entityData.value = null;
    try {
      const [entity, schema] = await Promise.all([
        fetchEntityDetail(entityType, fqn),
        getResolvedTaskFormSchema('DescriptionUpdate', 'MetadataUpdate'),
      ]);
      entityData.value = entity;
      taskFormSchema.value = schema;
      const defaults = getTaskAssignee(entity);
      assignees.value = defaults;
      assigneeOptions.value = defaults;
      title.value = taskMessage.value.trimEnd();
      seedPayload(entity);
    } catch (error) {
      loadError.value = error instanceof Error ? error.message : t('shared.loading');
    } finally {
      isBootstrapping.value = false;
    }
  },
  { immediate: true },
);

watch(
  () => [entityData.value, fieldParam.value, valueParam.value, taskFormSchema.value?.formSchema] as const,
  ([entity]) => {
    if (entity) {
      title.value = taskMessage.value.trimEnd();
      seedPayload(entity);
    }
  },
);

async function onCreateTask(): Promise<void> {
  if (!assignees.value.length) {
    message.error(t('message.field-text-is-required', { fieldText: t('label.assignee-plural') }));
    return;
  }
  isLoading.value = true;
  try {
    await createTask({
      name: title.value || taskMessage.value,
      category: 'MetadataUpdate',
      type: 'DescriptionUpdate',
      priority: 'Medium',
      about: getEntityFeedLink(props.entityType, entityFQN.value),
      assignees: assignees.value.map((assignee) => assignee.name ?? ''),
      payload: applyTaskFormSchemaDefaults(payload.value, taskFormSchema.value?.formSchema),
    });
    message.success(t('server.create-entity-success', { entity: t('label.task') }));
    await router.push(getEntityTasksPath(props.entityType, entityFQN.value));
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('shared.loading'));
  } finally {
    isLoading.value = false;
  }
}
</script>

<template>
  <div class="description-update-task-page" data-testid="description-update-task-page">
    <div v-if="isBootstrapping" class="description-update-task-page__loading">
      <Spin data-testid="description-update-task-loading" :tip="t('shared.loading')" />
    </div>
    <div v-else-if="loadError || !entityData" data-testid="description-update-task-error">
      {{ loadError || t('errors.notFound') }}
    </div>
    <TaskFormLayout
      v-else
      :entity-data="entityData"
      :entity-type="entityType"
      :is-loading="isLoading"
      :submit-label="submitLabel"
      submit-test-id="submit-btn"
      @submit="onCreateTask"
    >
      <Form.Item :label="t('label.task-entity', { entity: t('label.title') })">
        <Input :value="title" disabled data-testid="title" />
      </Form.Item>
      <Form.Item :label="t('label.assignee-plural')" required>
        <TaskAssigneesSelect
          :value="assignees"
          :options="assigneeOptions"
          required
          @change="(value) => { assignees = value; }"
        />
      </Form.Item>
      <TaskPayloadSchemaFields
        :payload="payload"
        :schema="taskFormSchema?.formSchema"
        :ui-schema="taskFormSchema?.uiSchema"
        @change="(next) => { payload = next; }"
      />
    </TaskFormLayout>
  </div>
</template>

<style scoped>
.description-update-task-page__loading {
  display: flex;
  justify-content: center;
  padding: 48px 0;
}
</style>
