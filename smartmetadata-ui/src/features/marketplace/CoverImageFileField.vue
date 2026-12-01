<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official create-drawer cover image is a file (CoverImageFileValue), not a
 * URL input. This is the Vue file-picker for that official value.
 */
import { computed, ref } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Typography, Upload } from 'ant-design-vue';
import type { CoverImageFileValue } from '@/utils/coverImageUpload';

const props = defineProps<{
  modelValue?: CoverImageFileValue;
  testId?: string;
}>();
const emit = defineEmits<{ 'update:modelValue': [value: CoverImageFileValue | undefined] }>();
const { t } = useI18n();
const fileName = computed(() => props.modelValue?.file.name ?? '');
const inputKey = ref(0);

function onSelect(file: File): boolean {
  emit('update:modelValue', { file });
  return false;
}

function onClear(): void {
  emit('update:modelValue', undefined);
  inputKey.value += 1;
}
</script>

<template>
  <div class="cover-file" :data-testid="testId ?? 'cover-image-file'">
    <Upload
      :key="inputKey"
      :show-upload-list="false"
      :before-upload="onSelect"
      accept="image/*"
    >
      <Button data-testid="cover-image-upload">{{ t('label.upload') }}</Button>
    </Upload>
    <Typography.Text v-if="fileName" class="cover-file__name">{{ fileName }}</Typography.Text>
    <Button v-if="fileName" type="link" data-testid="cover-image-clear" @click="onClear">
      {{ t('crud.clear') }}
    </Button>
  </div>
</template>

<style scoped>
.cover-file {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.cover-file__name {
  max-width: 240px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
</style>
