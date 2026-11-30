<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<!-- Vue port of official OntologyEditLeaseStatus.tsx. -->
<script setup lang="ts">
import { computed } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button } from 'ant-design-vue';
import type { OntologyEditLock } from '@/types/ontologyEdit';
import type { OntologyEditLeaseState } from './useOntologyEditLease';

const props = defineProps<{
  hasResource: boolean;
  lock?: OntologyEditLock;
  state: OntologyEditLeaseState;
}>();
const emit = defineEmits<{ retry: [] }>();
const { t } = useI18n();

const isOwned = computed(() => props.state === 'owned');
const canRetry = computed(() => props.state === 'contended' || props.state === 'lost');
const holder = computed(() => props.lock?.holder.displayName ?? props.lock?.holder.name);

const statusLabel = computed(() => {
  if (!props.hasResource) {
    return `${t('label.select')} ${t('label.glossary')}`;
  }
  switch (props.state) {
    case 'owned':
      return `${t('label.edit')} · ${t('label.active')}`;
    case 'acquiring':
      return t('label.loading');
    case 'contended':
      return `${t('label.edit')}: ${holder.value ?? t('label.user')}`;
    case 'lost':
      return t('label.edit');
    case 'idle':
    default:
      return `${t('label.select')} ${t('label.glossary')}`;
  }
});
</script>

<template>
  <div
    class="ontology-edit-lease-status"
    :class="{ 'is-owned': isOwned }"
    data-testid="ontology-edit-lease-status"
  >
    <span class="ontology-edit-lease-status__dot" aria-hidden="true" />
    <span>{{ statusLabel }}</span>
    <Button v-if="canRetry" type="link" size="small" @click="emit('retry')">
      {{ t('label.retry') }}
    </Button>
  </div>
</template>

<style scoped>
.ontology-edit-lease-status {
  display: flex;
  align-items: center;
  gap: 8px;
  border-radius: 999px;
  border: 1px solid var(--sm-border-secondary);
  background: var(--sm-bg-container);
  color: var(--sm-text-secondary);
  padding: 4px 12px;
  font-size: 12px;
  font-weight: 500;
}
.ontology-edit-lease-status.is-owned {
  border-color: var(--sm-color-success);
  background: var(--sm-color-success-bg);
  color: var(--sm-color-success-text);
}
.ontology-edit-lease-status__dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--sm-color-warning);
}
.ontology-edit-lease-status.is-owned .ontology-edit-lease-status__dot {
  background: var(--sm-color-success);
}
</style>
