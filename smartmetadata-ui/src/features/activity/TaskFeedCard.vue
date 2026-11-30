<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { computed, ref } from 'vue';
import { useI18n } from 'vue-i18n';
import { RouterLink } from 'vue-router';
import { Button, Typography, message } from 'ant-design-vue';
import { resolveTask } from '@/api/tasks';
import type { CollaborationTask } from '@/types/collaboration';
import { getTaskDisplayId } from '@/quality/testCaseLastRunBanner.utils';
import { useAuthStore } from '@/stores/auth';
import { usePermissionStore } from '@/stores/permissions';
import { getRelativeTime } from '@/utils/relativeTime';
import {
  buildTaskFeedCardResolveBody,
  isTaskPendingFurtherApproval,
  shouldShowQuickResolveActions,
  type TaskFeedCardResolutionType,
} from './taskFeedCardResolve';

const props = defineProps<{
  task: CollaborationTask;
  isActive?: boolean;
}>();

const emit = defineEmits<{
  taskClick: [task: CollaborationTask];
  afterClose: [];
}>();

const { t } = useI18n();
const resolving = ref(false);

const displayId = computed(() => getTaskDisplayId(props.task.taskId) || props.task.id);

const entityName = computed(
  () =>
    props.task.about?.displayName ||
    props.task.about?.name ||
    props.task.about?.fullyQualifiedName ||
    '',
);

const entityType = computed(() => props.task.about?.type || '');

const createdByName = computed(
  () => props.task.createdBy?.displayName || props.task.createdBy?.name || '',
);

const commentCount = computed(() => props.task.comments?.length ?? 0);

const actor = computed(() => {
  const user = useAuthStore().user;
  if (!user) {
    return undefined;
  }
  return {
    id: user.id,
    name: user.name,
    isAdmin: usePermissionStore().isAdminUser,
    teams: user.teams,
  };
});

const showQuickResolve = computed(() => shouldShowQuickResolveActions(props.task, actor.value));

function onCardClick(): void {
  emit('taskClick', props.task);
}

function onCardKeydown(event: KeyboardEvent): void {
  if (event.key === 'Enter' || event.key === ' ') {
    event.preventDefault();
    onCardClick();
  }
}

async function onQuickResolve(resolutionType: TaskFeedCardResolutionType): Promise<void> {
  if (resolving.value || !props.task.id) {
    return;
  }
  const built = buildTaskFeedCardResolveBody(props.task, resolutionType);
  if (!built.ok) {
    message.error(
      t('message.field-text-is-required', {
        fieldText: t(`label.${built.missingField}`),
      }),
    );
    return;
  }
  resolving.value = true;
  try {
    const updated = await resolveTask(props.task.id, built.body);
    // Official TaskFeedCardFromTask hardcodes this pending-vote toast
    // ('Vote recorded.') rather than the glossary-specific catalog key
    // message.vote-recorded.
    message.success(
      isTaskPendingFurtherApproval(updated)
        ? 'Vote recorded.'
        : t('server.task-resolved-successfully'),
    );
    emit('afterClose');
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('server.unexpected-error'));
  } finally {
    resolving.value = false;
  }
}
</script>

<template>
  <div
    class="task-feed-card"
    :class="{ 'task-feed-card--active': isActive }"
    role="button"
    tabindex="0"
    data-testid="task-feed-card"
    :aria-label="`#${displayId} ${t('label.task')}`"
    @click="onCardClick"
    @keydown="onCardKeydown"
  >
    <div class="task-feed-card__row">
      <span
        class="task-feed-card__status"
        :data-testid="`task-status-icon-${(task.status || '').toLowerCase()}`"
      />
      <div class="task-feed-card__title">
        <RouterLink
          class="task-feed-card__id-link"
          data-testid="redirect-task-button-link"
          :to="{ name: 'task', params: { id: task.id } }"
          @click.stop
        >
          <Typography.Text class="task-details-id">#{{ displayId }}</Typography.Text>
        </RouterLink>
        <Typography.Text class="task-details-entity-link">
          {{ task.displayName || task.name || t('label.task') }}
        </Typography.Text>
        <Typography.Text v-if="entityName" data-testid="entity-link" class="header-link">
          {{ entityName }}
        </Typography.Text>
        <Typography.Text v-if="entityType" class="entity-type">({{ entityType }})</Typography.Text>
      </div>
    </div>
    <div class="task-feed-card__meta">
      <Typography.Text v-if="createdByName" data-testid="task-created-by">
        {{ createdByName }}
      </Typography.Text>
      <Typography.Text class="task-timestamp-text">
        {{ t('message.created-this-task-lowercase') }}
      </Typography.Text>
      <Typography.Text v-if="task.createdAt" data-testid="timestamp">
        {{ getRelativeTime(task.createdAt) }}
      </Typography.Text>
    </div>
    <div class="task-feed-card__footer">
      <div class="task-feed-card__footer-meta">
        <Typography.Text v-if="commentCount > 0" data-testid="replies-count">
          {{ commentCount }}
        </Typography.Text>
        <Typography.Text v-if="task.assignees.length" data-testid="task-assignees">
          {{ task.assignees.map((item) => item.displayName || item.name || item.id).join(', ') }}
        </Typography.Text>
      </div>
      <div v-if="showQuickResolve" class="task-feed-card__actions" @click.stop>
        <Button
          type="link"
          size="small"
          data-testid="approve-button"
          :disabled="resolving"
          @click="onQuickResolve('Approved')"
        >
          {{ t('label.approve') }}
        </Button>
        <Button
          type="link"
          size="small"
          danger
          data-testid="reject-button"
          :disabled="resolving"
          @click="onQuickResolve('Rejected')"
        >
          {{ t('label.reject') }}
        </Button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.task-feed-card {
  cursor: pointer;
  border: 1px solid var(--sm-border-secondary);
  border-radius: 8px;
  padding: 12px;
  margin-bottom: 8px;
}
.task-feed-card--active {
  border-color: var(--sm-border-secondary);
  box-shadow: inset 3px 0 0 var(--sm-border-secondary);
}
.task-feed-card__row,
.task-feed-card__title,
.task-feed-card__meta,
.task-feed-card__footer,
.task-feed-card__footer-meta,
.task-feed-card__actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}
.task-feed-card__footer {
  justify-content: space-between;
  margin-top: 6px;
}
.task-feed-card__status {
  width: 10px;
  height: 10px;
  border-radius: 50%;
  background: var(--sm-border-secondary);
  flex-shrink: 0;
}
.task-feed-card__meta {
  margin-top: 6px;
}
</style>
