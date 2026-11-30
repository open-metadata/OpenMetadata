<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { computed, ref } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Modal } from 'ant-design-vue';
import type { Ontology } from '@/types/ontology';
import { getEntityName } from './ontologyPublication';
import {
  NATIVE_EXPORT_EXTENSIONS,
  NATIVE_EXPORT_MEDIA_TYPES,
  ONTOLOGY_RELEASE_EXPORT_DEFAULTS,
  downloadFile,
  resolveContentOptions,
  resolveContentState,
  resolveExportFormat,
  resolvePreviewFormat,
  type OntologyReleaseExportSelection,
} from './ontologyExport';
import { useOntologyReleaseExport } from './useOntologyReleaseExport';
import { useOntologyReleaseShacl } from './useOntologyReleaseShacl';
import OntologyReleaseExportContent from './OntologyReleaseExportContent.vue';
import OntologyNativeImportPanel from './OntologyNativeImportPanel.vue';

const props = defineProps<{
  ontology: Ontology;
  canImport?: boolean;
}>();
const emit = defineEmits<{ close: []; applied: [] }>();
const { t } = useI18n();

const isImportBusy = ref(false);
const activeTab = ref<'export' | 'import'>('export');
const selection = ref<OntologyReleaseExportSelection>({
  card: 'rdfxml',
  options: { ...ONTOLOGY_RELEASE_EXPORT_DEFAULTS },
  skosXl: false,
});

const format = computed(() => resolveExportFormat(selection.value.card, selection.value.skosXl));
const contentOptions = computed(() => resolveContentOptions(selection.value));
const ontologyId = computed(() => props.ontology.id);
const previewFormat = computed(() => resolvePreviewFormat(format.value));
const exported = useOntologyReleaseExport(ontologyId, previewFormat, contentOptions);
const releaseId = computed(() => exported.release.value?.id);
const shacl = useOntologyReleaseShacl(releaseId);
const isGateBlocking = computed(
  () => selection.value.options.shaclGate && shacl.report.value?.valid === false,
);
const contentState = computed(() =>
  resolveContentState({
    content: exported.content.value,
    isActiveReleaseLoading: exported.isActiveReleaseLoading.value,
    isError: exported.isError.value,
    isPreviewLoading: exported.isPreviewLoading.value,
    release: exported.release.value,
    retry: exported.retry,
  }),
);

function handleClose(): void {
  if (!isImportBusy.value) {
    emit('close');
  }
}

async function handleExport(): Promise<void> {
  if (isImportBusy.value || !exported.release.value || isGateBlocking.value) {
    return;
  }
  const safeName = props.ontology.name.replaceAll(/[^a-zA-Z0-9-_]/g, '_');
  await shacl.download(
    {
      format: format.value,
      options: { ...contentOptions.value, shaclGate: selection.value.options.shaclGate },
    },
    {
      onSuccess: (file) => {
        downloadFile(file, `${safeName}.${NATIVE_EXPORT_EXTENSIONS[format.value]}`, NATIVE_EXPORT_MEDIA_TYPES[format.value]);
        emit('close');
      },
    },
  );
}
</script>

<template>
  <Modal
    :open="true"
    :title="t('label.import-export-ontology')"
    :footer="null"
    width="820px"
    :mask-closable="!isImportBusy"
    @cancel="handleClose"
  >
    <div v-if="canImport" class="tabs" role="tablist">
      <button type="button" data-testid="ontology-native-export-tab" :class="{ 'is-active': activeTab === 'export' }" @click="activeTab = 'export'">
        {{ t('label.export') }}
      </button>
      <button type="button" data-testid="ontology-native-import-tab" :class="{ 'is-active': activeTab === 'import' }" @click="activeTab = 'import'">
        {{ t('label.import') }}
      </button>
    </div>
    <OntologyReleaseExportContent
      v-if="activeTab === 'export'"
      :selection="selection"
      :content-state="contentState"
      :shacl-report="shacl.report.value"
      :shacl-running="shacl.isRunning.value"
      :shacl-gate="selection.options.shaclGate"
      @update:selection="(value) => (selection = value)"
      @run-shacl="shacl.run"
    />
    <OntologyNativeImportPanel
      v-else
      :can-import="Boolean(canImport)"
      :ontology="ontology"
      @applied="emit('applied')"
      @busy-change="(busy) => (isImportBusy = busy)"
    />
    <div class="footer">
      <Button data-testid="ontology-release-export-cancel" :disabled="isImportBusy" @click="handleClose">
        {{ t('label.cancel') }}
      </Button>
      <Button
        v-if="activeTab === 'export'"
        type="primary"
        data-testid="ontology-run-release-export"
        :loading="shacl.isDownloading.value"
        :disabled="isGateBlocking || contentState.kind !== 'ready'"
        @click="handleExport"
      >
        {{ t('label.export') }}
      </Button>
    </div>
  </Modal>
</template>

<style scoped>
.tabs { display: flex; gap: 8px; margin-bottom: 12px; }
.tabs button {
  border: 1px solid var(--sm-border-color);
  background: transparent;
  border-radius: 6px;
  padding: 4px 10px;
  cursor: pointer;
}
.tabs button.is-active {
  background: var(--sm-color-primary);
  color: var(--sm-text-on-primary);
  border-color: var(--sm-color-primary);
}
.footer { display: flex; justify-content: flex-end; gap: 8px; margin-top: 16px; }
</style>
