<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official TagSuggestion: classification-tag async multi-select.
 * Glossary terms are not offered here (official comment: those go
 * through GlossaryTermPicker).
 */
import { computed, ref } from 'vue';
import { useI18n } from 'vue-i18n';
import { Select } from 'ant-design-vue';
import { searchClassificationTags, type TagSuggestionOption } from '@/utils/taskTags';
import type { TaskTagLabel } from '@/utils/taskField';

const props = defineProps<{
  value?: TaskTagLabel[];
  placeholder?: string;
}>();

const emit = defineEmits<{
  change: [tags: TaskTagLabel[]];
}>();

const { t } = useI18n();
const options = ref<TagSuggestionOption[]>([]);
const loading = ref(false);

const selected = computed(() => props.value?.map((tag) => tag.tagFQN) ?? []);

async function onSearch(query: string): Promise<void> {
  loading.value = true;
  try {
    options.value = await searchClassificationTags(query);
  } catch {
    options.value = [];
  } finally {
    loading.value = false;
  }
}

void onSearch('');

function onChange(values: string[]): void {
  const current = props.value ?? [];
  const next = values.map((tagFQN) => {
    const existing = current.find((tag) => tag.tagFQN === tagFQN);
    if (existing) {
      return existing;
    }
    const option = options.value.find((item) => item.value === tagFQN);
    return option?.data ?? { tagFQN, source: 'Classification' };
  });
  emit('change', next);
}
</script>

<template>
  <Select
    mode="multiple"
    :value="selected"
    :options="options.map((option) => ({ label: option.label, value: option.value }))"
    :filter-option="false"
    :loading="loading"
    show-search
    allow-clear
    :placeholder="placeholder ?? t('label.select-field', { field: t('label.tag-plural') })"
    data-testid="tag-suggestion"
    @search="onSearch"
    @change="(value) => onChange((value as string[]) ?? [])"
  />
</template>
