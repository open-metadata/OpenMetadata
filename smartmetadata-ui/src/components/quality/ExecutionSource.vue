<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
  Official ExecutionSource (observability/profiler/ExecutionSource/ExecutionSource.tsx):
  the measured physical table behind a profile or a test run, with a
  copy button; renders nothing when there is no source and the table is
  not sharded, and the unavailable note when the table is sharded but
  the source is missing. Vue3 + ant-design-vue. No CCL React/CSS copy.
-->
<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Tooltip, Typography } from 'ant-design-vue';
import { CheckOutlined, CopyOutlined } from '@ant-design/icons-vue';
import type { ExecutionSource } from '@/types/quality';

const props = withDefaults(
  defineProps<{
    source?: ExecutionSource;
    isSharded?: boolean;
    testId?: string;
    copyable?: boolean;
  }>(),
  {
    source: undefined,
    isSharded: false,
    testId: undefined,
    copyable: true,
  },
);

const { t } = useI18n();

/**
 * Pin builds `${databaseName}.${schemaName}.${tableName}`; the product
 * type leaves each part optional, so only the parts the run actually
 * reported are joined. Empty when no part is present.
 */
const physicalName = computed(() => {
  const parts = [props.source?.databaseName, props.source?.schemaName, props.source?.tableName].filter(
    (part): part is string => Boolean(part),
  );
  return parts.length > 0 ? parts.join('.') : undefined;
});

const visible = computed(() => Boolean(props.source) || props.isSharded);

const hasCopied = ref(false);
let copyTimer: ReturnType<typeof setTimeout> | undefined;

onBeforeUnmount(() => {
  if (copyTimer !== undefined) {
    clearTimeout(copyTimer);
  }
});

async function onCopy(): Promise<void> {
  if (!physicalName.value) {
    return;
  }
  try {
    await navigator.clipboard.writeText(physicalName.value);
  } catch {
    // Clipboard may be unavailable; pin still exposes the control.
    return;
  }
  hasCopied.value = true;
  // Pin useClipboard reverts after its default 1500 ms timeout.
  if (copyTimer !== undefined) {
    clearTimeout(copyTimer);
  }
  copyTimer = setTimeout(() => {
    hasCopied.value = false;
  }, 1500);
}
</script>

<template>
  <div v-if="visible" class="execution-source" :data-testid="testId">
    <Typography.Text type="secondary" class="execution-source__label">
      {{ t('label.execution-source') }}
    </Typography.Text>
    <div class="execution-source__row">
      <Typography.Text class="execution-source__name">
        {{ physicalName ?? t('message.execution-source-unavailable') }}
      </Typography.Text>
      <Tooltip
        v-if="physicalName && copyable"
        :title="t(hasCopied ? 'message.copied-to-clipboard' : 'message.copy-to-clipboard')"
      >
        <Button
          type="text"
          size="small"
          data-testid="execution-source-copy-button"
          :aria-label="t('message.copy-to-clipboard')"
          @click="onCopy"
        >
          <template #icon><CheckOutlined v-if="hasCopied" /><CopyOutlined v-else /></template>
        </Button>
      </Tooltip>
    </div>
  </div>
</template>

<style scoped>
.execution-source {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.execution-source__label {
  font-size: 12px;
  font-weight: 500;
}
.execution-source__row {
  display: flex;
  align-items: center;
  gap: 8px;
}
.execution-source__name {
  font-size: 12px;
  word-break: break-all;
}
</style>
