<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official TagsTabs: Current / Diff / New. The New tab is the official
 * TagSuggestion picker; changing it updates the suggested tag set.
 */
import { ref } from 'vue';
import { Tag, Tabs } from 'ant-design-vue';
import TagSuggestion from './TagSuggestion.vue';
import TagsDiffView from './TagsDiffView.vue';
import type { TaskTagLabel } from '@/utils/taskField';

const props = defineProps<{
  tags: TaskTagLabel[];
  value?: TaskTagLabel[];
}>();

const emit = defineEmits<{
  change: [tags: TaskTagLabel[]];
}>();

const activeTab = ref('new');
</script>

<template>
  <Tabs v-model:activeKey="activeTab" size="small">
    <Tabs.TabPane key="current" data-testid="current-tab">
      <template #tab><span data-testid="current-tab">Current</span></template>
      <div class="tags-tabs__current" data-testid="tags">
        <Tag v-for="tag in tags" :key="tag.tagFQN" :title="tag.tagFQN">{{ tag.tagFQN }}</Tag>
      </div>
    </Tabs.TabPane>
    <Tabs.TabPane key="diff">
      <template #tab><span data-testid="diff-tab">Diff</span></template>
      <TagsDiffView :current-tags="tags" :suggested-tags="value ?? []" />
    </Tabs.TabPane>
    <Tabs.TabPane key="new">
      <template #tab><span data-testid="new-tab">New</span></template>
      <div class="tags-tabs__new">
        <TagSuggestion :value="value" @change="(tags) => emit('change', tags)" />
      </div>
    </Tabs.TabPane>
  </Tabs>
</template>

<style scoped>
.tags-tabs__current,
.tags-tabs__new {
  padding-top: 8px;
}
.tags-tabs__current {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
</style>
