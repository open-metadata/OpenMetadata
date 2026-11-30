<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { computed } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button } from 'ant-design-vue';
import type { OntologyPublicationStatus } from '@/types/ontology';
import { versionChipLabel } from './ontologyPublication';

const props = defineProps<{
  status?: OntologyPublicationStatus;
  disabled?: boolean;
}>();

const emit = defineEmits<{
  press: [];
}>();

const { t } = useI18n();
const label = computed(() => versionChipLabel(props.status, t));
</script>

<template>
  <Button
    data-testid="ontology-release-history-trigger"
    size="small"
    :disabled="disabled"
    :title="t('label.release-history')"
    @click="emit('press')"
  >
    {{ label }}
  </Button>
</template>
