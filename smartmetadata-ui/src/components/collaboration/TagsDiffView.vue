<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official TagsDiffView: added vs removed classification tags.
 * Implemented without the `diff` package by comparing tagFQN sets,
 * which is the official Current → New change the Diff tab shows.
 */
import type { TaskTagLabel } from '@/utils/taskField';

defineProps<{
  currentTags: TaskTagLabel[];
  suggestedTags: TaskTagLabel[];
}>();
</script>

<template>
  <div data-testid="tags-diff-view">
    <div class="tags-diff-view__row">
      <span
        v-for="tag in currentTags.filter((item) => !suggestedTags.some((next) => next.tagFQN === item.tagFQN))"
        :key="`removed-${tag.tagFQN}`"
        class="tags-diff-view__removed"
        data-testid="removed-tag"
      >
        {{ tag.tagFQN }}
      </span>
      <span
        v-for="tag in suggestedTags.filter((item) => !currentTags.some((prev) => prev.tagFQN === item.tagFQN))"
        :key="`added-${tag.tagFQN}`"
        class="tags-diff-view__added"
        data-testid="added-tag"
      >
        {{ tag.tagFQN }}
      </span>
    </div>
  </div>
</template>

<style scoped>
.tags-diff-view__row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.tags-diff-view__removed {
  text-decoration: line-through;
  color: var(--sm-color-error);
}
.tags-diff-view__added {
  color: var(--sm-color-success);
}
</style>
