<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official OntologyImportExportMenu: header trigger that opens the official
 * glossary import/export modal, the native release export modal, the
 * all-ontologies target picker, or the empty-catalog native import dialog.
 */
import { computed, ref, watch } from 'vue';
import { useOntologyDraftGuard } from '@/features/ontology/useOntologyDraftGuard';
import { useI18n } from 'vue-i18n';
import { Button, Modal, Select } from 'ant-design-vue';
import { useEntityPermissions } from '@/composables/useEntityPermissions';
import type { Ontology } from '@/types/ontology';
import type { Glossary } from '@/types/glossary';
import { getEntityName } from './ontologyPublication';
import OntologyImportExportModal from './OntologyImportExportModal.vue';
import OntologyReleaseExportModal from './OntologyReleaseExportModal.vue';
import OntologyNativeImportDialog from './OntologyNativeImportDialog.vue';

type MenuProps =
  | {
      kind: 'glossary';
      glossary?: Glossary;
      glossaries: Glossary[];
      isAdminUser: boolean;
      relationCount: string;
      termCount: string;
    }
  | {
      kind: 'ontology';
      ontology: Ontology;
      canImport: boolean;
    }
  | {
      kind: 'allOntologies';
      isCatalogEmpty: boolean;
      ontologies: Ontology[];
    };

const props = defineProps<MenuProps>();
const emit = defineEmits<{
  applied: [];
  open: [];
}>();

const { t } = useI18n();
const guard = useOntologyDraftGuard();
const isOpen = ref(false);
const selectedOwner = ref<Ontology>();

watch(
  () => ('ontologies' in props ? props.ontologies : undefined),
  () => {
    selectedOwner.value = undefined;
  },
);

const pickerTarget = computed(() => selectedOwner.value);
const { canEditAll } = useEntityPermissions(
  'ontology',
  computed(() => pickerTarget.value?.id ?? ''),
);

const options = computed(() =>
  props.kind === 'allOntologies'
    ? props.ontologies.map((owner) => ({
        value: owner.id,
        label: getEntityName(owner),
        disabled: owner.deleted,
      }))
    : [],
);

function onTrigger(): void {
  if (props.kind === 'ontology') {
    emit('open');
  }
  guard(() => { isOpen.value = true; });
}

function close(): void {
  selectedOwner.value = undefined;
  isOpen.value = false;
}

function onApplied(): void {
  emit('applied');
  close();
}

function onPick(id: string): void {
  if (props.kind !== 'allOntologies') {
    return;
  }
  selectedOwner.value = props.ontologies.find((owner) => owner.id === id);
}
</script>

<template>
  <span class="ontology-import-export-menu">
    <Button
      data-testid="ontology-import-export-trigger"
      size="small"
      :aria-label="t('label.import-export')"
      :title="t('label.import-export')"
      @click="onTrigger"
    >
      {{ t('label.import-export') }}
    </Button>
    <OntologyNativeImportDialog
      v-if="isOpen && kind === 'allOntologies' && isCatalogEmpty"
      @close="close"
    />
    <OntologyReleaseExportModal
      v-else-if="isOpen && kind === 'allOntologies' && selectedOwner"
      :ontology="selectedOwner"
      :can-import="canEditAll"
      @applied="onApplied"
      @close="close"
    />
    <Modal
      v-else-if="isOpen && kind === 'allOntologies' && !selectedOwner"
      :open="true"
      :title="t('label.import-export')"
      :footer="null"
      @cancel="close"
    >
      <Select
        data-testid="ontology-import-target-picker"
        style="width: 100%"
        :placeholder="t('label.select-entity', { entity: t('label.ontology') })"
        :options="options"
        :value="null"
        @change="(value: string) => onPick(value)"
      />
    </Modal>
    <OntologyReleaseExportModal
      v-else-if="isOpen && kind === 'ontology'"
      :ontology="ontology"
      :can-import="canImport"
      @applied="onApplied"
      @close="close"
    />
    <OntologyImportExportModal
      v-else-if="isOpen && kind === 'glossary'"
      :glossary="glossary"
      :glossaries="glossaries"
      :is-admin-user="isAdminUser"
      :relation-count="relationCount"
      :term-count="termCount"
      @close="close"
    />
  </span>
</template>
