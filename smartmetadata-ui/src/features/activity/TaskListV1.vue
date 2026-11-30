<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { watch } from 'vue';
import { Spin, Typography } from 'ant-design-vue';
import type { CollaborationTask } from '@/types/collaboration';
import TaskFeedCard from './TaskFeedCard.vue';

const props = withDefaults(
  defineProps<{
    taskList?: CollaborationTask[];
    isLoading?: boolean;
    selectedTask?: CollaborationTask;
    emptyPlaceholderText: string;
    emptyPlaceholderDescription?: string;
  }>(),
  {
    taskList: () => [],
    isLoading: false,
  },
);

const emit = defineEmits<{
  taskClick: [task: CollaborationTask];
  afterClose: [];
}>();

watch(
  () => [props.taskList, props.selectedTask] as const,
  ([taskList, selectedTask]) => {
    if (props.isLoading) {
      return;
    }
    const current = taskList.find((task) => task.id === selectedTask?.id);
    if ((!selectedTask || !current) && taskList.length > 0) {
      emit('taskClick', taskList[0]);
    }
  },
  { immediate: true },
);

function onTaskClick(task: CollaborationTask): void {
  emit('taskClick', task);
}
</script>

<template>
  <Spin v-if="isLoading" data-testid="task-list-loading" />
  <div
    v-else-if="!taskList.length"
    id="taskData"
    class="task-list__empty"
    data-testid="no-data-placeholder-container"
  >
    <div data-testid="no-data-placeholder">
      <Typography.Title :level="5">{{ emptyPlaceholderText }}</Typography.Title>
      <Typography.Paragraph v-if="emptyPlaceholderDescription" type="secondary">
        {{ emptyPlaceholderDescription }}
      </Typography.Paragraph>
    </div>
  </div>
  <div v-else id="taskData" class="task-list" data-testid="task-list">
    <TaskFeedCard
      v-for="task in taskList"
      :key="task.id"
      :task="task"
      :is-active="selectedTask?.id === task.id"
      @task-click="onTaskClick"
      @after-close="emit('afterClose')"
    />
  </div>
</template>

<style scoped>
.task-list,
.task-list__empty {
  padding: 16px;
  min-height: 240px;
}
</style>
