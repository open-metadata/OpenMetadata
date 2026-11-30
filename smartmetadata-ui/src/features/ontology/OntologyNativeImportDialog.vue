<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { ref } from 'vue';
import { useI18n } from 'vue-i18n';
import { Modal } from 'ant-design-vue';
import OntologyNativeImportPanel from './OntologyNativeImportPanel.vue';

defineEmits<{ close: [] }>();
const { t } = useI18n();
const isBusy = ref(false);
function handleClose(emitClose: () => void): void {
  if (!isBusy.value) {
    emitClose();
  }
}
</script>

<template>
  <Modal
    :open="true"
    :title="t('label.import-entity', { entity: t('label.ontology') })"
    :footer="null"
    width="820px"
    :mask-closable="!isBusy"
    @cancel="handleClose(() => $emit('close'))"
  >
    <OntologyNativeImportPanel
      :can-import="false"
      @applied="$emit('close')"
      @busy-change="(busy) => (isBusy = busy)"
    />
  </Modal>
</template>
