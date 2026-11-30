/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { ref, watch, type Ref } from 'vue';
import { useI18n } from 'vue-i18n';
import { message } from 'ant-design-vue';
import {
  getTaskCounts,
  listMyAssignedTasks,
  listMyCreatedTasks,
  listMyVisibleTasks,
  listTasks,
  type TaskCount,
} from '@/api/tasks';
import type { CollaborationTask } from '@/types/collaboration';
import {
  ENTITY_TYPE_USER,
  FeedFilter,
  getTaskCountParams,
  getTaskListRequest,
  isOwnProfile,
  type ActivityFeedCurrentUser,
} from './activityFeedScope';
import {
  TaskStatusGroup,
  closedTaskCount,
  getEntityTaskCountParams,
  openTaskCount,
} from './activityFeedTabs';

/**
 * Official ActivityFeedProvider.getTaskData / fetchTaskList.
 * Entity pages keep `listTasks({ aboutEntity: fqn, fields, statusGroup })`
 * plus official `getTaskCounts({ aboutEntity, view: 'entity' })`.
 * User pages use official listMy* on the viewer's own profile and official
 * listTasks assignee / createdBy / mentionedUser on another user's profile.
 */
export function useActivityFeedTasks(options: {
  fqn: Ref<string>;
  /** When false, skip official count/list fetches (force-rendered hidden pane). */
  active: Ref<boolean>;
  enabled: Ref<boolean>;
  taskFilter: Ref<TaskStatusGroup>;
  entityType?: Ref<string>;
  currentUser?: Ref<ActivityFeedCurrentUser | undefined>;
  feedFilter?: Ref<FeedFilter | undefined>;
}) {
  const { t } = useI18n();
  const tasks = ref<CollaborationTask[]>([]);
  const selectedTask = ref<CollaborationTask | undefined>();
  const loading = ref(false);
  const counts = ref<TaskCount | undefined>();
  const loadFailed = ref(false);

  function setActiveTask(task?: CollaborationTask): void {
    selectedTask.value = task;
  }

  function scopeEntityType(): string | undefined {
    return options.entityType?.value;
  }

  async function fetchCounts(fqn: string, active: { current: boolean }): Promise<void> {
    const entityType = scopeEntityType();
    const isUserEntity = entityType === ENTITY_TYPE_USER;
    const query = isUserEntity
      ? getTaskCountParams({
          isUserEntity: true,
          isCurrentUserProfile: isOwnProfile(entityType, fqn, options.currentUser?.value),
          fqn,
        })
      : getEntityTaskCountParams(fqn);
    try {
      const next = await getTaskCounts(query);
      if (active.current) {
        counts.value = next;
      }
    } catch (error) {
      if (active.current) {
        counts.value = undefined;
        message.error(error instanceof Error ? error.message : t('collaboration.tasks.loadFailed'));
      }
    }
  }

  async function fetchTasks(
    fqn: string,
    taskFilter: TaskStatusGroup,
    active: { current: boolean },
  ): Promise<void> {
    loading.value = true;
    loadFailed.value = false;
    const request = getTaskListRequest(
      {
        feedFilterType: options.feedFilter?.value ?? FeedFilter.ALL,
        entityType: scopeEntityType(),
        fqn,
        currentUser: options.currentUser?.value,
        taskStatusGroup: taskFilter,
      },
      { limit: 50 },
    );
    try {
      const page =
        request.kind === 'assigned'
          ? await listMyAssignedTasks(request.query)
          : request.kind === 'created'
            ? await listMyCreatedTasks(request.query)
            : request.kind === 'visible'
              ? await listMyVisibleTasks(request.query)
              : await listTasks(request.query);
      if (!active.current) {
        return;
      }
      tasks.value = page.data;
      if (!selectedTask.value || !page.data.some((task) => task.id === selectedTask.value?.id)) {
        selectedTask.value = undefined;
      }
    } catch (error) {
      if (!active.current) {
        return;
      }
      tasks.value = [];
      selectedTask.value = undefined;
      loadFailed.value = true;
      message.error(error instanceof Error ? error.message : t('collaboration.tasks.loadFailed'));
    } finally {
      if (active.current) {
        loading.value = false;
      }
    }
  }

  async function refresh(): Promise<void> {
    const fqn = options.fqn.value;
    if (!fqn || !options.active.value) {
      return;
    }
    const request = { current: true };
    await Promise.all([
      fetchCounts(fqn, request),
      options.enabled.value ? fetchTasks(fqn, options.taskFilter.value, request) : Promise.resolve(),
    ]);
  }

  watch(
    [
      () => options.fqn.value,
      () => options.active.value,
      () => options.enabled.value,
      () => options.taskFilter.value,
      () => options.entityType?.value,
      () => options.currentUser?.value?.name,
      () => options.currentUser?.value?.fullyQualifiedName,
      () => options.feedFilter?.value,
    ],
    ([fqn, surfaceActive, enabled], _prev, onCleanup) => {
      const request = { current: true };
      onCleanup(() => {
        request.current = false;
      });
      if (!fqn || !surfaceActive) {
        if (!surfaceActive) {
          loading.value = false;
          loadFailed.value = false;
        } else {
          tasks.value = [];
          selectedTask.value = undefined;
          counts.value = undefined;
          loading.value = false;
          loadFailed.value = false;
        }
        return;
      }
      void fetchCounts(String(fqn), request);
      if (enabled) {
        void fetchTasks(String(fqn), options.taskFilter.value, request);
      } else {
        loading.value = false;
        loadFailed.value = false;
      }
    },
    { immediate: true },
  );

  return {
    tasks,
    selectedTask,
    loading,
    loadFailed,
    counts,
    openCount: () => openTaskCount(counts.value),
    closedCount: () => closedTaskCount(counts.value),
    setActiveTask,
    refresh,
  };
}

