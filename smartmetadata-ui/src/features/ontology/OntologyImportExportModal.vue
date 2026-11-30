<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official OntologyImportExportModal (glossary scope): export format cards,
 * all-glossaries merge, advisory SHACL for admins, and dry-run then import.
 */
import { computed, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Checkbox, Modal, Radio, Select, Typography, message } from 'ant-design-vue';
import { exportGlossaryInCSVFormat, importGlossaryOntology } from '@/api/glossaries';
import { exportGlossaryAsOntology, validateOntologyShapes } from '@/api/ontologyRdf';
import type { OntologyExportFormat } from '@/types/ontologyPublication';
import type { Glossary } from '@/types/glossary';
import {
  detectOntologyImportFormat,
  ONTOLOGY_IMPORT_FORMAT_LABEL,
  type OntologyImportFormat,
  type OntologyImportResult,
} from '@/utils/ontologyImport';
import { downloadFile, mergeOntologyExports } from './ontologyExport';

type TransferTab = 'export' | 'import';
type ExportFormatKey = OntologyExportFormat | 'csv';

const FORMAT_OPTIONS: readonly { key: ExportFormatKey; titleKey: string; extension: string; descriptionKey: string }[] = [
  { descriptionKey: 'message.ontology-format-owl-description', extension: '.owl', key: 'rdfxml', titleKey: 'label.owl' },
  { descriptionKey: 'message.ontology-format-skos-description', extension: '.ttl', key: 'turtle', titleKey: 'label.skos-skos-xl' },
  { descriptionKey: 'message.ontology-format-jsonld-description', extension: '.jsonld', key: 'jsonld', titleKey: 'label.json-ld' },
  { descriptionKey: 'message.ontology-format-csv-description', extension: '.csv', key: 'csv', titleKey: 'label.csv-template' },
];

const FORMAT_MEDIA_TYPE: Record<OntologyExportFormat, string> = {
  jsonld: 'application/ld+json',
  ntriples: 'application/n-triples',
  rdfxml: 'application/rdf+xml',
  turtle: 'text/turtle',
};

const PREVIEW_CHAR_LIMIT = 1800;
const ALL_GLOSSARIES = 'all';

const props = defineProps<{
  glossary?: Glossary;
  glossaries: Glossary[];
  isAdminUser: boolean;
  termCount: string;
  relationCount: string;
}>();

const emit = defineEmits<{ close: [] }>();
const { t } = useI18n();

const activeTab = ref<TransferTab>('export');
const format = ref<ExportFormatKey>('rdfxml');
const includeInverse = ref(true);
const validateShacl = ref(props.isAdminUser);
const includeAssets = ref(false);
const isExporting = ref(false);
const isValidating = ref(false);
const shaclResult = ref<{ conforms: boolean; report: string } | null>(null);
const preview = ref('');
const isPreviewLoading = ref(false);
const activeGlossaryId = ref(props.glossary?.id ?? ALL_GLOSSARIES);
const importFileName = ref('');
const importFileContent = ref('');
const importFileSize = ref(0);
const importFormat = ref<OntologyImportFormat>('turtle');
const importValidation = ref<OntologyImportResult>();
const isParsing = ref(false);
const isImporting = ref(false);
const importTargetId = ref(props.glossary?.id ?? props.glossaries[0]?.id ?? '');

const activeGlossary = computed(() => props.glossaries.find((item) => item.id === activeGlossaryId.value));
const glossaryItems = computed(() => [
  { value: ALL_GLOSSARIES, label: t('label.all-glossaries') },
  ...props.glossaries.map((item) => ({ value: item.id, label: item.displayName ?? item.name })),
]);
const targetGlossaries = computed(() => (activeGlossary.value ? [activeGlossary.value] : props.glossaries));
const importTarget = computed(
  () => activeGlossary.value ?? props.glossaries.find((item) => item.id === importTargetId.value),
);
const previewGlossary = computed(() => activeGlossary.value ?? props.glossaries[0]);
const isRdfFormat = computed(() => format.value !== 'csv');
const isPreviewReady = computed(() => Boolean(preview.value) && !isPreviewLoading.value);
const importTermTotal = computed(() => {
  const result = importValidation.value;
  return result ? result.termsCreated + result.termsUpdated : 0;
});
const hasImportedTerms = computed(() => importTermTotal.value > 0);
const importSkippedCount = computed(() => importValidation.value?.messages.length ?? 0);

watch(
  [activeTab, format, includeInverse, previewGlossary],
  async () => {
    if (activeTab.value !== 'export' || !isRdfFormat.value || !previewGlossary.value) {
      preview.value = '';
      return;
    }
    isPreviewLoading.value = true;
    try {
      const text = await exportGlossaryAsOntology({
        format: format.value as OntologyExportFormat,
        glossaryId: previewGlossary.value.id,
        includeRelations: includeInverse.value,
      });
      preview.value = text.slice(0, PREVIEW_CHAR_LIMIT);
    } catch {
      preview.value = '';
    } finally {
      isPreviewLoading.value = false;
    }
  },
  { immediate: true },
);

watch(
  () => importTarget.value?.id,
  () => {
    importValidation.value = undefined;
  },
);

async function exportCsv(): Promise<void> {
  if (!activeGlossary.value) {
    void message.warning(t('message.select-glossary-for-csv'));
    return;
  }
  await exportGlossaryInCSVFormat(activeGlossary.value.name);
  void message.success(t('message.csv-export-started'));
  emit('close');
}

async function exportOntology(): Promise<void> {
  const rdfFormat = format.value as OntologyExportFormat;
  const parts = await Promise.all(
    targetGlossaries.value.map((item) =>
      exportGlossaryAsOntology({
        format: rdfFormat,
        glossaryId: item.id,
        includeRelations: includeInverse.value,
      }),
    ),
  );
  const merged = mergeOntologyExports(parts, rdfFormat);
  const option = FORMAT_OPTIONS.find((entry) => entry.key === format.value);
  const safeName = (activeGlossary.value?.name ?? t('label.all-glossaries')).replaceAll(/[^a-zA-Z0-9-_]/g, '_');
  downloadFile(merged, `${safeName}_ontology${option?.extension ?? '.ttl'}`, FORMAT_MEDIA_TYPE[rdfFormat]);
  emit('close');
}

async function runExportValidation(): Promise<void> {
  try {
    const result = await validateOntologyShapes();
    shaclResult.value = result;
    if (!result.conforms) {
      void message.warning(t('message.export-shacl-warning'));
    }
  } catch {
    void message.warning(t('message.export-shacl-skipped'));
  }
}

async function handleExport(): Promise<void> {
  if (!targetGlossaries.value.length) {
    return;
  }
  isExporting.value = true;
  try {
    if (format.value === 'csv') {
      await exportCsv();
      return;
    }
    if (props.isAdminUser && validateShacl.value) {
      await runExportValidation();
    }
    await exportOntology();
  } catch (error) {
    void message.error(error instanceof Error ? error.message : t('server.unexpected-error'));
  } finally {
    isExporting.value = false;
  }
}

async function handleRunShacl(): Promise<void> {
  isValidating.value = true;
  try {
    const result = await validateOntologyShapes();
    shaclResult.value = result;
    if (result.conforms) {
      void message.success(t('message.shacl-no-violations'));
    } else {
      void message.warning(t('message.shacl-violations-found'));
      downloadFile(result.report, 'shacl-report.ttl', 'text/turtle');
    }
  } catch (error) {
    void message.error(error instanceof Error ? error.message : t('server.unexpected-error'));
  } finally {
    isValidating.value = false;
  }
}

function onImportFile(event: Event): void {
  const input = event.target as HTMLInputElement;
  const file = input.files?.[0];
  if (!file) {
    return;
  }
  const reader = new FileReader();
  reader.onload = () => {
    const content = String(reader.result ?? '');
    importFileName.value = file.name;
    importFileContent.value = content;
    importFileSize.value = file.size;
    importFormat.value = detectOntologyImportFormat(file.name, content);
    importValidation.value = undefined;
  };
  reader.onerror = () => {
    void message.error(t('server.unexpected-error'));
  };
  reader.readAsText(file);
}

async function handleParseDryRun(): Promise<void> {
  if (!importTarget.value || !importFileContent.value) {
    return;
  }
  isParsing.value = true;
  try {
    importValidation.value = await importGlossaryOntology({
      data: importFileContent.value,
      dryRun: true,
      format: importFormat.value,
      name: importTarget.value.name,
    });
  } catch (error) {
    importValidation.value = undefined;
    void message.error(error instanceof Error ? error.message : t('server.unexpected-error'));
  } finally {
    isParsing.value = false;
  }
}

async function handleConfirmImport(): Promise<void> {
  if (!importTarget.value || !importFileContent.value) {
    return;
  }
  isImporting.value = true;
  try {
    const result = await importGlossaryOntology({
      data: importFileContent.value,
      dryRun: false,
      format: importFormat.value,
      name: importTarget.value.name,
    });
    if (result.messages.length > 0) {
      importValidation.value = result;
    } else {
      void message.success(t('message.ontology-imported-successfully'));
      emit('close');
    }
  } catch (error) {
    void message.error(error instanceof Error ? error.message : t('server.unexpected-error'));
  } finally {
    isImporting.value = false;
  }
}
</script>

<template>
  <Modal
    :open="true"
    :title="t('label.import-export-ontology')"
    :footer="null"
    width="820px"
    data-testid="ontology-import-export-modal"
    @cancel="emit('close')"
  >
    <div class="transfer-tabs" role="tablist">
      <button
        type="button"
        data-testid="ontology-transfer-tab-export"
        :class="{ 'is-active': activeTab === 'export' }"
        @click="activeTab = 'export'"
      >
        {{ t('label.export') }}
      </button>
      <button
        type="button"
        data-testid="ontology-transfer-tab-import"
        :class="{ 'is-active': activeTab === 'import' }"
        @click="activeTab = 'import'"
      >
        {{ t('label.import') }}
      </button>
    </div>

    <div v-if="activeTab === 'export'">
      <Select
        data-testid="ontology-scope-select"
        style="width: 100%; margin-bottom: 12px"
        :value="activeGlossaryId"
        :options="glossaryItems"
        @change="(value: string) => (activeGlossaryId = value)"
      />
      <Radio.Group v-model:value="format">
        <div v-for="option in FORMAT_OPTIONS" :key="option.key" class="format-card">
          <Radio :value="option.key" :data-testid="`ontology-format-${option.key}`">
            {{ t(option.titleKey) }}
            <Typography.Paragraph type="secondary">{{ t(option.descriptionKey) }}</Typography.Paragraph>
          </Radio>
        </div>
      </Radio.Group>
      <Checkbox v-if="isRdfFormat" v-model:checked="includeInverse">
        {{ t('message.include-inverse-relationships') }}
      </Checkbox>
      <Checkbox v-if="isRdfFormat" v-model:checked="includeAssets">
        {{ t('message.include-bound-data-assets') }}
      </Checkbox>
      <Checkbox v-if="isAdminUser" v-model:checked="validateShacl">
        {{ t('message.validate-with-shacl-before-export') }}
      </Checkbox>
      <pre v-if="isRdfFormat" data-testid="ontology-export-preview" class="preview">{{
        isPreviewLoading ? t('label.loading') : preview
      }}</pre>
      <div data-testid="ontology-shacl-status" v-if="shaclResult">
        {{ shaclResult.conforms ? t('message.shacl-no-violations') : t('message.shacl-violations-found') }}
      </div>
      <div class="footer">
        <Button
          v-if="isAdminUser"
          data-testid="ontology-run-shacl"
          :loading="isValidating"
          @click="handleRunShacl"
        >
          {{ t('label.run-shacl-report') }}
        </Button>
        <Button type="primary" data-testid="ontology-run-export" :loading="isExporting" @click="handleExport">
          {{ t('label.export') }}
        </Button>
      </div>
    </div>

    <div v-else data-testid="ontology-import-panel">
      <Select
        v-if="!activeGlossary"
        data-testid="ontology-import-target-select"
        style="width: 100%; margin-bottom: 12px"
        :value="importTargetId"
        :options="glossaries.map((item) => ({ value: item.id, label: item.displayName ?? item.name }))"
        @change="(value: string) => (importTargetId = value)"
      />
      <p data-testid="ontology-import-note">{{ t('message.import-ontology-accepts') }}</p>
      <input data-testid="ontology-import-input" type="file" @change="onImportFile" />
      <div v-if="importFileName" data-testid="ontology-import-file">
        {{ importFileName }} ({{ t('label.format-auto-detected') }}: {{ ONTOLOGY_IMPORT_FORMAT_LABEL[importFormat] }})
      </div>
      <div v-if="importValidation" data-testid="ontology-import-summary">
        <span data-testid="ontology-import-stat-terms">{{ importTermTotal }}</span>
        {{ t('label.import-count-terms') }}
      </div>
      <div class="footer">
        <Button data-testid="ontology-parse-dry-run" :loading="isParsing" :disabled="!importFileContent" @click="handleParseDryRun">
          {{ t('label.parse-dry-run') }}
        </Button>
        <Button
          type="primary"
          data-testid="ontology-run-import"
          :loading="isImporting"
          :disabled="!importValidation"
          @click="handleConfirmImport"
        >
          {{ t('label.import') }}
        </Button>
      </div>
    </div>
  </Modal>
</template>

<style scoped>
.transfer-tabs {
  display: flex;
  gap: 8px;
  margin-bottom: 12px;
}
.transfer-tabs button {
  border: 1px solid var(--sm-border-color);
  background: transparent;
  border-radius: 6px;
  padding: 4px 10px;
  cursor: pointer;
}
.transfer-tabs button.is-active {
  background: var(--sm-color-primary);
  border-color: var(--sm-color-primary);
  color: var(--sm-text-on-primary);
}
.format-card {
  margin-bottom: 8px;
}
.preview {
  max-height: 200px;
  overflow: auto;
  background: var(--sm-bg-container);
  border: 1px solid var(--sm-border-color);
  padding: 8px;
  white-space: pre-wrap;
}
.footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 16px;
}
</style>
