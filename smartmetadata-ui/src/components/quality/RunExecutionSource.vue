<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
  Official RunExecutionSource (DataQuality/IncidentManager/RunDetailsCard/RunDetailsCard.tsx:412-435):
  the execution source of the selected run. The table is only fetched
  when the run carries no execution source — only to learn whether the
  table is sharded, so a sharded table without a source still shows the
  unavailable note. Vue3. No CCL React/CSS copy.
-->
<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { getTableShardingByName } from '@/api/tables';
import { parseEntityLink } from '@/quality/entityLink';
import type { TestCase, TestCaseResult } from '@/types/quality';
import ExecutionSource from './ExecutionSource.vue';

const props = defineProps<{
  testCase: TestCase;
  result: TestCaseResult;
}>();

const tableFqn = computed(() => {
  const link = props.testCase.entityLink;
  if (!link) {
    return undefined;
  }
  return parseEntityLink(link)?.fqn;
});

const isSharded = ref(false);

async function loadTableType(fqn: string | undefined, hasSource: boolean): Promise<void> {
  if (!fqn || hasSource) {
    isSharded.value = false;
    return;
  }
  try {
    const table = await getTableShardingByName(fqn);
    isSharded.value = table.tableType === 'Sharded';
  } catch {
    isSharded.value = false;
  }
}

watch(
  () => [tableFqn.value, Boolean(props.result.evaluationScope?.executionSource)] as const,
  ([fqn, hasSource]) => {
    void loadTableType(fqn, hasSource);
  },
  { immediate: true },
);
</script>

<template>
  <ExecutionSource
    test-id="run-execution-source"
    :is-sharded="isSharded"
    :source="result.evaluationScope?.executionSource"
  />
</template>
