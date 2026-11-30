<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { RouterLink } from 'vue-router';
import { Alert, Button, Typography, message } from 'ant-design-vue';
import { getContextMemoryById } from '@/api/contextCenter';
import {
  applyOntologyChangeSet,
  discardOntologyChangeSet,
  submitOntologyChangeSet,
} from '@/api/ontologyEdit';
import { useEntityPermissions } from '@/composables/useEntityPermissions';
import type { OntologyChangeOperation, OntologyChangeSet } from '@/types/ontologyEdit';
import { useOntologyEditLease } from './useOntologyEditLease';
import {
  applyErrorMessage,
  changeSetName,
  isReviewable,
  loadMemoryDrafts,
  nativeDefinition,
  operationName,
  operationTypeLabelKey,
  reviewableDrafts,
  scopeName,
  selectedDraft,
  sourceMemoryIds,
  stateLabelKey,
} from './ontologyMemoryReview';

type DraftAction = 'submit' | 'apply' | 'discard';

const props = defineProps<{
  canApply: boolean;
  canDiscard: boolean;
  canSubmit: boolean;
  initialDraftId?: string;
  ontologyId?: string;
}>();

const emit = defineEmits<{
  applied: [];
}>();

const { t } = useI18n();
const changeSets = ref<OntologyChangeSet[]>([]);
const selectedId = ref<string | undefined>(props.initialDraftId);
const isLoading = ref(true);
const isLoadingMore = ref(false);
const isSaving = ref(false);
const nextCursor = ref<string>();
const sourceMemories = ref<{ id: string; name?: string; title?: string; hidden?: boolean }[]>([]);
const sourcesLoading = ref(false);

const selected = computed(() => selectedDraft(changeSets.value, selectedId.value));
const ontologyIdForPermissions = computed(() => selected.value?.ontology?.id ?? '');
const { canEditAll } = useEntityPermissions(
  'ontology',
  computed(() => ({ id: ontologyIdForPermissions.value })),
  { enabled: computed(() => Boolean(selected.value?.ontology)) },
);

const permissions = computed(() => {
  if (selected.value?.ontology) {
    return {
      canApply: canEditAll.value,
      canSubmit: canEditAll.value,
      canDiscard: canEditAll.value,
    };
  }
  return {
    canApply: props.canApply,
    canSubmit: props.canSubmit,
    canDiscard: props.canDiscard,
  };
});

const leaseActive = computed(
  () =>
    Boolean(selected.value)
    && (permissions.value.canSubmit || permissions.value.canApply || permissions.value.canDiscard),
);
const leaseResourceId = computed(() => selected.value?.id);
const lease = useOntologyEditLease({
  isActive: leaseActive,
  resourceId: leaseResourceId,
  resourceType: 'ontologyChangeSet',
});

const showSubmit = computed(
  () => selected.value?.state === 'DRAFT' && permissions.value.canSubmit,
);
const showApply = computed(
  () =>
    permissions.value.canApply
    && (selected.value?.state === 'SUBMITTED' || selected.value?.state === 'APPLY_FAILED'),
);
const isActionDisabled = computed(() => !lease.isOwned.value || isSaving.value);
const applyError = computed(() => (selected.value ? applyErrorMessage(selected.value) : ''));
const memoryIds = computed(() => (selected.value ? sourceMemoryIds(selected.value) : []));
const visibleMemories = computed(() => sourceMemories.value.filter((item) => !item.hidden));
const hiddenMemoryCount = computed(() => sourceMemories.value.filter((item) => item.hidden).length);

function translateOperation(operation: OntologyChangeOperation): string {
  const label = operationTypeLabelKey(operation);
  if (label.rawType) {
    return label.rawType;
  }
  return t(label.key, { entity: label.entityKey ? t(label.entityKey) : '' });
}

function stateText(state: OntologyChangeSet['state']): string {
  const key = stateLabelKey(state);
  return key ? t(key) : (state ?? '');
}

function operationDescription(operation: OntologyChangeOperation): string {
  const definition = nativeDefinition(operation);
  const fromDefinition = definition && typeof definition.description === 'string' ? definition.description : '';
  const fromTerm = typeof operation.term?.description === 'string' ? operation.term.description : '';
  const fromGlossary = typeof operation.glossary?.description === 'string' ? operation.glossary.description : '';
  return fromDefinition || fromTerm || fromGlossary;
}

async function loadChangeSets(): Promise<void> {
  isLoading.value = true;
  try {
    const page = await loadMemoryDrafts(props.initialDraftId, undefined, props.ontologyId);
    changeSets.value = page.drafts;
    nextCursor.value = page.after;
    selectedId.value = page.drafts.some((proposal) => proposal.id === selectedId.value)
      ? selectedId.value
      : page.drafts[0]?.id;
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('server.unexpected-error'));
  } finally {
    isLoading.value = false;
  }
}

async function loadMore(): Promise<void> {
  if (!nextCursor.value || isLoadingMore.value) {
    return;
  }
  isLoadingMore.value = true;
  try {
    const page = await loadMemoryDrafts(undefined, nextCursor.value, props.ontologyId);
    changeSets.value = reviewableDrafts([...changeSets.value, ...page.drafts]);
    nextCursor.value = page.after;
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('server.unexpected-error'));
  } finally {
    isLoadingMore.value = false;
  }
}

function runAction(action: DraftAction, changeSetId: string, leasePayload: { sessionId: string; version: number }) {
  if (action === 'submit') {
    return submitOntologyChangeSet(changeSetId, leasePayload);
  }
  if (action === 'discard') {
    return discardOntologyChangeSet(changeSetId, leasePayload);
  }
  return applyOntologyChangeSet(changeSetId, leasePayload);
}

function showOutcome(action: DraftAction, updated: OntologyChangeSet): void {
  if (updated.state === 'APPLY_FAILED') {
    message.error(applyErrorMessage(updated) || t('server.unexpected-error'));
  } else if (action === 'apply') {
    message.success(t('label.ontology-applied'));
  } else if (action === 'discard') {
    message.success(t('message.draft-discarded'));
  } else {
    message.success(t('server.entity-updated-success', { entity: changeSetName(updated) }));
  }
}

async function handleAction(action: DraftAction): Promise<void> {
  const current = selected.value;
  const lock = lease.lock.value;
  if (!current || !lease.isOwned.value || !lock?.sessionId || lock.version === undefined) {
    return;
  }
  isSaving.value = true;
  try {
    const updated = await runAction(action, current.id, {
      sessionId: lock.sessionId,
      version: lock.version,
    });
    const closed = !isReviewable(updated);
    changeSets.value = closed
      ? changeSets.value.filter((changeSet) => changeSet.id !== current.id)
      : changeSets.value.map((changeSet) => (changeSet.id === current.id ? updated : changeSet));
    if (closed) {
      selectedId.value = undefined;
    }
    if (updated.state === 'APPLIED') {
      emit('applied');
    }
    showOutcome(action, updated);
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('server.unexpected-error'));
  } finally {
    isSaving.value = false;
  }
}

async function loadSourceMemories(ids: string[]): Promise<void> {
  if (ids.length === 0) {
    sourceMemories.value = [];
    return;
  }
  sourcesLoading.value = true;
  try {
    const results = await Promise.all(
      ids.map(async (id) => {
        try {
          const memory = await getContextMemoryById(id);
          if (memory) {
            return { id: memory.id ?? id, name: memory.name, title: memory.title };
          }
          return { id, hidden: true };
        } catch {
          return { id, hidden: true };
        }
      }),
    );
    sourceMemories.value = results;
  } finally {
    sourcesLoading.value = false;
  }
}

function memoryHref(name: string): string {
  return `/context-center/memories?memory=${encodeURIComponent(name)}`;
}

function memoryLabel(memory: { title?: string; name?: string }): string {
  return memory.title || memory.name || '';
}

onMounted(() => {
  void loadChangeSets();
});

watch(
  () => [props.initialDraftId, props.ontologyId] as const,
  () => {
    void loadChangeSets();
  },
);

watch(
  memoryIds,
  (ids) => {
    void loadSourceMemories(ids);
  },
  { immediate: true },
);
</script>

<template>
  <div class="ontology-memory-review" data-testid="ontology-memory-review-panel">
    <div class="ontology-memory-review__inner">
      <div class="ontology-memory-review__header">
        <div>
          <Typography.Title :level="3">{{ t('label.needs-review') }}</Typography.Title>
          <Typography.Paragraph type="secondary">
            {{ t('message.ontology-ai-proposal-draft-description') }}
          </Typography.Paragraph>
        </div>
        <Button :loading="isLoading" @click="loadChangeSets">{{ t('label.refresh') }}</Button>
      </div>

      <Alert
        v-if="!isLoading && changeSets.length === 0"
        :message="t('label.no-data')"
        type="info"
      />

      <div v-if="changeSets.length > 0" class="ontology-memory-review__grid">
        <ul class="ontology-memory-review__list">
          <li v-for="changeSet in changeSets" :key="changeSet.id">
            <button
              type="button"
              class="ontology-memory-review__draft"
              :class="{ 'is-selected': selectedId === changeSet.id }"
              :aria-pressed="selectedId === changeSet.id ? 'true' : 'false'"
              :data-testid="`ontology-memory-draft-${changeSet.id}`"
              @click="selectedId = changeSet.id"
            >
              <span class="ontology-memory-review__draft-name">{{ changeSetName(changeSet) }}</span>
              <span class="ontology-memory-review__draft-meta">
                {{ scopeName(changeSet) }}
                ·
                {{ stateText(changeSet.state) }}
              </span>
            </button>
          </li>
        </ul>

        <section v-if="selected" class="ontology-memory-review__detail">
          <div class="ontology-memory-review__detail-header">
            <div>
              <Typography.Title :level="4">{{ changeSetName(selected) }}</Typography.Title>
              <Typography.Paragraph type="secondary">{{ selected.description }}</Typography.Paragraph>
            </div>
            <span class="ontology-memory-review__state">{{ stateText(selected.state) }}</span>
          </div>

          <div>
            <Typography.Text strong>
              {{ t(selected.ontology ? 'label.ontology' : 'label.glossary') }}
            </Typography.Text>
            <Typography.Paragraph>{{ scopeName(selected) }}</Typography.Paragraph>
          </div>

          <p
            v-if="memoryIds.length > 0 && !sourcesLoading"
            data-testid="ontology-memory-sources"
          >
            {{ t('label.derived-from') }}:
            <template v-for="(memory, index) in visibleMemories" :key="memory.id">
              <span v-if="index > 0">, </span>
              <RouterLink
                v-if="memory.name"
                :to="memoryHref(memory.name)"
              >
                {{ memoryLabel(memory) }}
              </RouterLink>
            </template>
            <template v-if="hiddenMemoryCount > 0"> +{{ hiddenMemoryCount }}</template>
          </p>

          <ul class="ontology-memory-review__operations">
            <li
              v-for="operation in selected.operations"
              :key="operation.id"
              class="ontology-memory-review__operation"
            >
              <Typography.Title :level="5">{{ operationName(operation) }}</Typography.Title>
              <Typography.Paragraph type="secondary">{{ translateOperation(operation) }}</Typography.Paragraph>
              <Typography.Paragraph v-if="operationDescription(operation)">
                {{ operationDescription(operation) }}
              </Typography.Paragraph>
              <pre
                v-if="nativeDefinition(operation)"
                class="ontology-memory-review__definition"
                data-testid="ontology-memory-definition"
              >{{ JSON.stringify(nativeDefinition(operation), null, 2) }}</pre>
              <Typography.Paragraph v-if="operation.rationale">{{ operation.rationale }}</Typography.Paragraph>
              <Typography.Paragraph v-if="operation.confidence !== undefined">
                {{ t('label.confidence') }}: {{ Math.round(operation.confidence * 100) }}%
              </Typography.Paragraph>
            </li>
          </ul>

          <Alert v-if="applyError" :message="applyError" type="error" />

          <div class="ontology-memory-review__actions">
            <Button
              v-if="permissions.canDiscard"
              danger
              data-testid="ontology-memory-discard"
              :disabled="isActionDisabled"
              @click="handleAction('discard')"
            >
              {{ t('label.discard') }}
            </Button>
            <Button
              v-if="showSubmit"
              data-testid="ontology-memory-submit"
              :disabled="isActionDisabled"
              :loading="isSaving"
              @click="handleAction('submit')"
            >
              {{ t('label.submit') }}
            </Button>
            <Button
              v-if="showApply"
              type="primary"
              data-testid="ontology-memory-apply"
              :disabled="isActionDisabled"
              :loading="isSaving"
              @click="handleAction('apply')"
            >
              {{ t('label.apply') }}
            </Button>
          </div>
        </section>
      </div>

      <Button
        v-if="nextCursor"
        data-testid="ontology-memory-load-more"
        :disabled="isLoading || isLoadingMore"
        :loading="isLoadingMore"
        @click="loadMore"
      >
        {{ t('label.load-more') }}
      </Button>
    </div>
  </div>
</template>

<style scoped>
.ontology-memory-review {
  min-width: 0;
  flex: 1;
  overflow: auto;
  padding: 24px;
  background: var(--sm-content-bg);
}

.ontology-memory-review__inner {
  display: flex;
  flex-direction: column;
  gap: 24px;
  max-width: 1440px;
  margin: 0 auto;
}

.ontology-memory-review__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
}

.ontology-memory-review__header :deep(.ant-typography) {
  margin-bottom: 4px;
}

.ontology-memory-review__grid {
  display: grid;
  gap: 16px;
  grid-template-columns: minmax(240px, 1fr) minmax(0, 2fr);
}

.ontology-memory-review__list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.ontology-memory-review__draft {
  display: flex;
  flex-direction: column;
  gap: 4px;
  width: 100%;
  padding: 12px;
  text-align: left;
  border: 1px solid var(--sm-border-secondary);
  border-radius: var(--sm-border-radius);
  background: var(--sm-bg-container);
  color: var(--sm-text-primary);
  cursor: pointer;
}

.ontology-memory-review__draft.is-selected {
  border-color: var(--sm-color-primary);
  background: var(--sm-row-hover-bg);
}

.ontology-memory-review__draft-name {
  font-weight: 600;
}

.ontology-memory-review__draft-meta {
  font-size: 12px;
  color: var(--sm-text-secondary);
}

.ontology-memory-review__detail {
  display: flex;
  flex-direction: column;
  gap: 16px;
  padding: 20px;
  border: 1px solid var(--sm-border-secondary);
  border-radius: var(--sm-border-radius);
  background: var(--sm-bg-container);
}

.ontology-memory-review__detail-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
}

.ontology-memory-review__state {
  font-size: 14px;
  font-weight: 600;
  color: var(--sm-color-primary);
}

.ontology-memory-review__operations {
  display: flex;
  flex-direction: column;
  gap: 12px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.ontology-memory-review__operation {
  padding: 16px;
  border: 1px solid var(--sm-border-secondary);
  border-radius: var(--sm-border-radius);
}

.ontology-memory-review__definition {
  overflow: auto;
  margin: 8px 0 0;
  font-size: 12px;
  background: var(--sm-content-bg);
}

.ontology-memory-review__actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
</style>
