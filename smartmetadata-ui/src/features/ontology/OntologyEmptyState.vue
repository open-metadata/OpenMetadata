<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<!-- Vue port of official OntologyEmptyState.tsx. -->
<script setup lang="ts">
import { computed } from 'vue';
import { useI18n } from 'vue-i18n';
import { PlusOutlined, AppstoreOutlined, UploadOutlined } from '@ant-design/icons-vue';
import FeaturesPlaceholder from '@/components/shared/FeaturesPlaceholder.vue';
import type { EmptyPlaceholderFeature } from '@/utils/emptyPlaceholder';

const props = defineProps<{ canCreate: boolean }>();
const emit = defineEmits<{
  installFromLibrary: [];
  importFile: [];
  createFromScratch: [];
}>();
const { t } = useI18n();

function option(
  id: 'library' | 'import' | 'scratch',
  icon: EmptyPlaceholderFeature['icon'],
  title: string,
  description: string,
  onPress: () => void,
): EmptyPlaceholderFeature {
  return {
    key: id,
    icon,
    title,
    description,
    action: {
      onPress,
      disabled: !props.canCreate,
      testId: `ontology-empty-${id}`,
    },
  };
}

const features = computed(() => [
  option(
    'library',
    AppstoreOutlined,
    t('label.install-from-library'),
    t('message.ontology-first-run-library'),
    () => emit('installFromLibrary'),
  ),
  option(
    'import',
    UploadOutlined,
    t('label.import-a-file'),
    t('message.ontology-first-run-import'),
    () => emit('importFile'),
  ),
  option(
    'scratch',
    PlusOutlined,
    t('label.create-from-scratch'),
    t('message.ontology-first-run-scratch'),
    () => emit('createFromScratch'),
  ),
]);
</script>

<template>
  <div class="ontology-empty-state" data-testid="ontology-empty-state">
    <FeaturesPlaceholder
      class-name="ontology-empty-state__placeholder"
      :title="t('label.no-ontologies-yet')"
      :description="t('message.ontology-first-run-description')"
      :features="features"
    />
  </div>
</template>

<style scoped>
.ontology-empty-state {
  display: flex;
  flex: 1 1 auto;
  min-height: 0;
  flex-direction: column;
  overflow: auto;
  position: relative;
}
.ontology-empty-state :deep(.empty-placeholder) {
  position: static;
  height: auto;
  flex: 1 1 auto;
  padding: 32px;
}
</style>
