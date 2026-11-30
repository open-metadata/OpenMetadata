<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { computed } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Typography } from 'ant-design-vue';
import type { OntologyReleaseValidation } from '@/types/ontologyPublication';

const props = defineProps<{
  report?: OntologyReleaseValidation;
  isRunning: boolean;
  disabled?: boolean;
}>();
const emit = defineEmits<{ run: [] }>();
const { t } = useI18n();

const status = computed(() => {
  if (!props.report?.shacl) {
    return '';
  }
  const count = props.report.shacl.violationCount ?? 0;
  return count
    ? t('message.shacl-violation-count', { count })
    : t('message.shacl-no-violations');
});
const findings = computed(() => props.report?.shacl?.findings ?? []);
</script>

<template>
  <div data-testid="ontology-export-shacl" class="export-shacl">
    <Button data-testid="ontology-run-export-shacl" size="small" :loading="isRunning" :disabled="disabled" @click="emit('run')">
      {{ t('label.run-shacl') }}
    </Button>
    <Typography.Text data-testid="ontology-export-shacl-status">{{ status }}</Typography.Text>
    <ul v-if="findings.length" data-testid="ontology-export-shacl-findings">
      <li v-for="(finding, index) in findings" :key="index">{{ finding.message }}</li>
    </ul>
    <Typography.Text v-if="report && report.valid === false" type="secondary">
      {{ t('message.ontology-structure-violations') }}
    </Typography.Text>
  </div>
</template>
