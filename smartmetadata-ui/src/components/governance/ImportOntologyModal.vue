<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<!--
  Official ImportOntologyModal: upload an RDF file, dry-run via
  importGlossaryOntology, then import (dryRun=false). Format comes from
  official detectOntologyImportFormat. JSON-LD is not accepted.
-->
<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Modal, Typography, Upload, message } from 'ant-design-vue';
import { importGlossaryOntology } from '@/api/glossaries';
import {
  detectOntologyImportFormat,
  ONTOLOGY_IMPORT_FORMAT_LABEL,
  type OntologyImportFormat,
  type OntologyImportResult,
} from '@/utils/ontologyImport';

const props = defineProps<{
  open: boolean;
  glossaryName: string;
}>();

const emit = defineEmits<{
  (event: 'update:open', open: boolean): void;
  (event: 'success'): void;
}>();

const { t } = useI18n();
const fileName = ref('');
const fileContent = ref('');
const format = ref<OntologyImportFormat>('turtle');
const validation = ref<OntologyImportResult>();
const isValidating = ref(false);
const isImporting = ref(false);

function resetState(): void {
  fileName.value = '';
  fileContent.value = '';
  format.value = 'turtle';
  validation.value = undefined;
  isValidating.value = false;
  isImporting.value = false;
}

watch(
  () => props.open,
  (open) => {
    if (!open) {
      resetState();
    }
  },
);

async function validate(content: string, ontologyFormat: OntologyImportFormat): Promise<void> {
  if (!props.glossaryName) {
    return;
  }
  isValidating.value = true;
  try {
    validation.value = await importGlossaryOntology({
      name: props.glossaryName,
      data: content,
      dryRun: true,
      format: ontologyFormat,
    });
  } catch (error) {
    validation.value = undefined;
    message.error(error instanceof Error ? error.message : t('crud.loadFailed'));
  } finally {
    isValidating.value = false;
  }
}

function onFile(file: File): boolean {
  const reader = new FileReader();
  reader.onload = () => {
    const content = typeof reader.result === 'string' ? reader.result : '';
    const ontologyFormat = detectOntologyImportFormat(file.name, content);
    fileName.value = file.name;
    fileContent.value = content;
    format.value = ontologyFormat;
    void validate(content, ontologyFormat);
  };
  reader.onerror = () => {
    message.error(t('message.invalid-file-format', { formats: '.ttl, .rdf, .owl, .nt, .xml' }));
  };
  reader.readAsText(file);
  return false;
}

function onCancel(): void {
  if (!isImporting.value) {
    emit('update:open', false);
  }
}

const hasMaterializedTerms = computed(
  () => validation.value !== undefined && validation.value.termsCreated + validation.value.termsUpdated > 0,
);

const canImport = computed(() => hasMaterializedTerms.value && !isImporting.value && !isValidating.value);

async function onImport(): Promise<void> {
  if (!canImport.value) {
    return;
  }
  isImporting.value = true;
  try {
    const result = await importGlossaryOntology({
      name: props.glossaryName,
      data: fileContent.value,
      dryRun: false,
      format: format.value,
    });
    emit('success');
    if (result.messages.length > 0) {
      validation.value = result;
    } else {
      message.success(t('message.ontology-imported-successfully'));
      emit('update:open', false);
    }
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.loadFailed'));
  } finally {
    isImporting.value = false;
  }
}
</script>

<template>
  <Modal
    :open="open"
    :title="t('label.import-ontology')"
    :confirm-loading="isImporting"
    :ok-button-props="{ disabled: !canImport, 'data-testid': 'import-ontology-submit' }"
    :ok-text="t('label.import')"
    data-testid="import-ontology-modal"
    @ok="onImport"
    @cancel="onCancel"
  >
    <Upload
      :before-upload="onFile"
      :show-upload-list="false"
      accept=".ttl,.rdf,.owl,.nt,.xml"
    >
      <Button data-testid="import-ontology-upload">
        {{ t('label.import') }}
      </Button>
    </Upload>
    <Typography.Paragraph v-if="fileName" style="margin-top: 12px">
      {{ fileName }} · {{ ONTOLOGY_IMPORT_FORMAT_LABEL[format] }}
    </Typography.Paragraph>
    <Typography.Paragraph v-if="isValidating">
      {{ t('label.validating') }}
    </Typography.Paragraph>
    <div v-if="validation" data-testid="import-ontology-preview">
      <Typography.Paragraph>
        {{ t('message.ontology-import-preview', {
          termsCreated: validation.termsCreated,
          termsUpdated: validation.termsUpdated,
          relationsAdded: validation.relationsAdded,
        }) }}
      </Typography.Paragraph>
      <ul v-if="validation.messages.length">
        <li v-for="item in validation.messages" :key="item">{{ item }}</li>
      </ul>
    </div>
  </Modal>
</template>
