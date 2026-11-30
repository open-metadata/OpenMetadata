<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { computed } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Checkbox, Radio, Typography } from 'ant-design-vue';
import type { OntologyReleaseExportOptions } from '@/types/ontologyPublication';
import {
  ONTOLOGY_RELEASE_EXPORT_FORMATS,
  ONTOLOGY_RELEASE_PREVIEW_LIMIT,
  type OntologyReleaseExportCard,
  type OntologyReleaseExportContentState,
  type OntologyReleaseExportSelection,
} from './ontologyExport';
import OntologyReleaseExportShacl from './OntologyReleaseExportShacl.vue';
import type { OntologyReleaseValidation } from '@/types/ontologyPublication';

const props = defineProps<{
  selection: OntologyReleaseExportSelection;
  contentState: OntologyReleaseExportContentState;
  shaclReport?: OntologyReleaseValidation;
  shaclRunning: boolean;
  shaclGate: boolean;
}>();
const emit = defineEmits<{
  'update:selection': [OntologyReleaseExportSelection];
  'run-shacl': [];
}>();
const { t } = useI18n();

const preview = computed(() =>
  props.contentState.kind === 'ready' ? (props.contentState.content ?? '').slice(0, ONTOLOGY_RELEASE_PREVIEW_LIMIT) : '',
);

function patch(partial: Partial<OntologyReleaseExportSelection>): void {
  emit('update:selection', { ...props.selection, ...partial });
}

function patchOptions(partial: Partial<OntologyReleaseExportOptions>): void {
  patch({ options: { ...props.selection.options, ...partial } });
}
</script>

<template>
  <div class="export-content">
    <Radio.Group :value="selection.card" @change="(e: { target: { value: OntologyReleaseExportCard } }) => patch({ card: e.target.value })">
      <div v-for="option in ONTOLOGY_RELEASE_EXPORT_FORMATS" :key="option.format">
        <Radio :value="option.format" :data-testid="`ontology-release-format-${option.format}`">
          {{ t(option.labelKey) }}
          <Typography.Paragraph type="secondary">{{ t(option.descriptionKey) }}</Typography.Paragraph>
        </Radio>
      </div>
    </Radio.Group>
    <Checkbox
      data-testid="ontology-export-inverses"
      :checked="selection.options.includeInverses"
      @change="(e: { target: { checked: boolean } }) => patchOptions({ includeInverses: e.target.checked })"
    >
      {{ t('message.include-inverse-relationships') }}
    </Checkbox>
    <Checkbox
      data-testid="ontology-export-bound-assets"
      :checked="selection.options.includeBoundAssets"
      :disabled="selection.card === 'csv'"
      @change="(e: { target: { checked: boolean } }) => patchOptions({ includeBoundAssets: e.target.checked })"
    >
      {{ t('label.include-bound-assets') }}
    </Checkbox>
    <Checkbox
      v-if="selection.card === 'skos'"
      data-testid="ontology-export-skos-xl"
      :checked="selection.skosXl"
      @change="(e: { target: { checked: boolean } }) => patch({ skosXl: e.target.checked })"
    >
      {{ t('label.use-skos-xl-labels') }}
    </Checkbox>
    <Checkbox
      data-testid="ontology-export-shacl-gate"
      :checked="selection.options.shaclGate"
      @change="(e: { target: { checked: boolean } }) => patchOptions({ shaclGate: e.target.checked })"
    >
      {{ t('label.shacl-gate') }}
    </Checkbox>
    <OntologyReleaseExportShacl
      :report="shaclReport"
      :is-running="shaclRunning"
      @run="emit('run-shacl')"
    />
    <div v-if="contentState.kind === 'loading'">{{ t('label.loading') }}</div>
    <div v-else-if="contentState.kind === 'error'">
      <Typography.Text type="danger">{{ t('message.ontology-review-unavailable') }}</Typography.Text>
      <Button size="small" @click="contentState.onRetry">{{ t('label.retry') }}</Button>
    </div>
    <div v-else-if="contentState.kind === 'empty'">{{ t('message.no-active-ontology-release') }}</div>
    <pre v-else data-testid="ontology-release-export-preview" class="preview">{{
      contentState.isPreviewLoading ? t('label.loading') : preview
    }}</pre>
  </div>
</template>

<style scoped>
.export-content { display: flex; flex-direction: column; gap: 8px; }
.preview {
  max-height: 220px;
  overflow: auto;
  border: 1px solid var(--sm-border-color);
  background: var(--sm-bg-container);
  padding: 8px;
  white-space: pre-wrap;
}
</style>
