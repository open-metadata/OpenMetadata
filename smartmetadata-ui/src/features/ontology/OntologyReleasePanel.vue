<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official OntologyReleasePanel depth: publication stages hook, SHACL
 * validation, history, reviewers, version editor, and capture / request-review
 * / activate actions. Receipts and recovery follow official sessionStorage.
 */
import { computed, ref, toRef, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Typography, message } from 'ant-design-vue';
import type { Ontology } from '@/types/ontology';
import { VersionBump } from '@/types/ontologyPublication';
import type { PublicationTab } from './ontologyPublication';
import { stageLabelKey } from './ontologyPublication';
import { useOntologyPublication } from './useOntologyPublication';
import { deriveReleasePanelView } from './OntologyReleasePanel.utils';
import OntologyVersionEditor from './OntologyVersionEditor.vue';
import OntologyReleaseHistory from './OntologyReleaseHistory.vue';
import OntologyReleaseValidation from './OntologyReleaseValidation.vue';
import OntologyReleaseReviewers from './OntologyReleaseReviewers.vue';
import type { ReviewSettings, SettingsOutcome } from './useOntologyPublication.types';

const props = defineProps<{
  canEdit: boolean;
  ontology: Ontology;
  view: PublicationTab;
  userId?: string;
}>();

const emit = defineEmits<{
  openTask: [taskId: string];
  published: [];
}>();

const { t } = useI18n();
const ontologyId = computed(() => props.ontology.id);
const canEditRef = computed(() => props.canEdit);
const userId = computed(() => props.userId ?? '');
const publication = useOntologyPublication(ontologyId, canEditRef, userId, true);
const bump = ref<VersionBump>(VersionBump.Minor);
const notes = ref('');

const panelView = computed(() =>
  deriveReleasePanelView(publication.current.value, {
    canEdit: props.canEdit,
    canWrite: publication.canWrite.value,
    userId: props.userId,
  }),
);

const currentStage = computed(() => (panelView.value.kind === 'ready' ? panelView.value.value : undefined));
const stageText = computed(() => {
  const stage = currentStage.value?.stage;
  const key = stageLabelKey(stage);
  return key ? t(key) : (stage ?? '');
});

watch(
  () => publication.receipt.value,
  (receipt) => {
    if (receipt.kind === 'ready' && receipt.value?.phase === 'conflict') {
      void message.warning(t('message.ontology-publication-storage-unavailable'));
    }
  },
);

async function onCapture(): Promise<void> {
  try {
    await publication.capture({ versionBump: bump.value, releaseNotes: notes.value || undefined });
    emit('published');
  } catch (error) {
    void message.error(error instanceof Error ? error.message : t('server.unexpected-error'));
  }
}

async function onRequestReview(): Promise<void> {
  try {
    await publication.captureAndRequestApproval({
      versionBump: bump.value,
      releaseNotes: notes.value || undefined,
    });
    emit('published');
  } catch (error) {
    void message.error(error instanceof Error ? error.message : t('server.unexpected-error'));
  }
}

async function onPublish(): Promise<void> {
  try {
    await publication.activate();
    emit('published');
  } catch (error) {
    void message.error(error instanceof Error ? error.message : t('server.unexpected-error'));
  }
}

async function onSaveSettings(settings: ReviewSettings): Promise<SettingsOutcome> {
  return publication.updateReviewSettings(settings);
}

const selectedReleaseId = computed(() => publication.releaseId.value);
const showCapture = computed(() => !currentStage.value || currentStage.value.stage === 'Draft');
const showRequestReview = computed(() => currentStage.value?.canRequestReview === true);
const showPublish = computed(
  () => currentStage.value?.stage === 'Approved' || currentStage.value?.stage === 'InReview' || currentStage.value?.stage === 'Published',
);
</script>

<template>
  <section data-testid="ontology-release-panel" class="release-panel">
    <div v-if="publication.current.value.kind === 'loading'">{{ t('label.loading') }}</div>
    <div v-else-if="publication.current.value.kind === 'unavailable'">
      {{ t('message.ontology-review-unavailable') }}
      <Button size="small" @click="publication.refresh">{{ t('label.retry') }}</Button>
    </div>
    <template v-else>
      <div v-if="publication.receipt.value.kind === 'ready' && publication.receipt.value.value" class="recovery">
        <Button data-testid="ontology-recovery-action" size="small" @click="publication.retryRecovery">
          {{ t('label.retry') }}
        </Button>
      </div>
      <div v-if="currentStage" class="stage-row">
        <span data-testid="ontology-release-stage">{{ stageText }}</span>
        <span v-if="currentStage.unpublishedChanges">
          {{ t('label.unpublished-changes') }}: {{ currentStage.unpublishedChanges }}
        </span>
      </div>
      <p
        v-if="currentStage?.stage === 'ChangesRequested' && currentStage.rejection"
        data-testid="ontology-rejection-reason"
      >
        {{ currentStage.rejection.actor }}: {{ currentStage.rejection.reason }}
      </p>
      <Button
        v-if="currentStage && 'task' in currentStage && currentStage.task"
        data-testid="ontology-open-task"
        size="small"
        @click="emit('openTask', currentStage.task.label)"
      >
        {{ t('label.open-task') }}
      </Button>

      <template v-if="view === 'changes' || showCapture">
        <OntologyVersionEditor
          :base-version="publication.latestVersioned.value.data?.semanticVersion"
          :bump="bump"
          :notes="notes"
          :is-disabled="!canEdit || publication.isBusy.value"
          @update:bump="(value) => (bump = value)"
          @update:notes="(value) => (notes = value)"
        />
        <div class="actions">
          <Button
            data-testid="ontology-capture-release"
            :loading="publication.isBusy.value"
            :disabled="!canEdit"
            @click="onCapture"
          >
            {{ t('label.capture-release') }}
          </Button>
          <Button
            v-if="showRequestReview"
            data-testid="ontology-request-review"
            :disabled="!canEdit"
            @click="onRequestReview"
          >
            {{ t('label.publish') }}
          </Button>
          <Button
            v-if="showPublish"
            type="primary"
            data-testid="ontology-publish-release"
            :disabled="currentStage?.stage !== 'Approved' || !canEdit"
            @click="onPublish"
          >
            {{ t('label.publish') }}
          </Button>
        </div>
      </template>

      <OntologyReleaseReviewers
        v-if="currentStage"
        :settings="currentStage.settings"
        :can-edit="currentStage.canEditSettings"
        :assignees="currentStage.assignees"
        :excluded-ids="currentStage.excludedIds"
        :excluded-names="currentStage.excludedNames"
        :lock="currentStage.lock"
        :on-change="onSaveSettings"
        :on-refresh="publication.refresh"
      />
      <OntologyReleaseValidation :release-id="selectedReleaseId" />
      <OntologyReleaseHistory
        :releases="publication.history.value.data"
        :selected-id="selectedReleaseId"
        :active-release-id="publication.activeReleaseId.value"
        :is-loading="publication.history.value.isPending"
        :is-error="publication.history.value.isError"
        :has-more="Boolean(publication.history.value.after)"
        :loading-more="publication.history.value.isFetchingMore"
        @select="publication.setSelectedId"
        @retry="publication.refresh"
        @load-more="publication.loadMoreHistory"
      />
    </template>
  </section>
</template>

<style scoped>
.release-panel { display: flex; flex-direction: column; gap: 12px; }
.actions, .stage-row { display: flex; gap: 8px; align-items: center; flex-wrap: wrap; }
</style>
