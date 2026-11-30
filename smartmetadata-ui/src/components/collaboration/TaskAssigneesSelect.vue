<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official task-form Assignees: required multi-select of users and
 * teams, with remote search (official fetchOptions). Selected options
 * survive a later search replacing the option page.
 */
import { computed, ref } from 'vue';
import { useI18n } from 'vue-i18n';
import { Select } from 'ant-design-vue';
import { fetchAssigneeOptions } from '@/utils/taskAssignees';
import type { TaskAssigneeOption } from '@/utils/taskField';

const props = defineProps<{
  value: TaskAssigneeOption[];
  options: TaskAssigneeOption[];
  required?: boolean;
}>();

const emit = defineEmits<{
  change: [value: TaskAssigneeOption[]];
  search: [query: string];
}>();

const { t } = useI18n();
const loading = ref(false);
const searched = ref<TaskAssigneeOption[]>([]);

const available = computed(() => {
  const merged = [...props.options, ...searched.value, ...props.value];
  const seen = new Set<string>();
  return merged.filter((option) => {
    if (!option.value || seen.has(option.value)) {
      return false;
    }
    seen.add(option.value);
    return true;
  });
});

async function onSearch(query: string): Promise<void> {
  emit('search', query);
  loading.value = true;
  try {
    searched.value = await fetchAssigneeOptions(query);
  } catch {
    searched.value = [];
  } finally {
    loading.value = false;
  }
}

function onChange(values: string[]): void {
  const next = values
    .map((value) => available.value.find((option) => option.value === value))
    .filter((option): option is TaskAssigneeOption => Boolean(option));
  emit('change', next);
}
</script>

<template>
  <div data-testid="assignees">
    <Select
      mode="multiple"
      :value="value.map((option) => option.value)"
      :options="available.map((option) => ({ label: `${option.label}${option.type === 'team' ? ` (${t('label.team')})` : ''}`, value: option.value }))"
      :filter-option="false"
      :loading="loading"
      show-search
      allow-clear
      :placeholder="t('label.select-to-search')"
      data-testid="select-assignee"
      @search="onSearch"
      @change="(selected) => onChange((selected as string[]) ?? [])"
    />
  </div>
</template>
