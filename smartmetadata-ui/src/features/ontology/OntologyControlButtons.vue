<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<!-- Vue port of official OntologyExplorer/OntologyControlButtons.tsx (classic). -->
<script setup lang="ts">
import { useI18n } from 'vue-i18n';
import { Button } from 'ant-design-vue';
import {
  FullscreenOutlined,
  ReloadOutlined,
  ZoomInOutlined,
  ZoomOutOutlined,
} from '@ant-design/icons-vue';

defineProps<{ isLoading?: boolean }>();
const emit = defineEmits<{
  zoomIn: [];
  zoomOut: [];
  fitToScreen: [];
  refresh: [];
}>();
const { t } = useI18n();
</script>

<template>
  <div class="ontology-control-buttons">
    <Button
      type="text"
      size="small"
      data-testid="fit-view"
      :title="t('label.fit-to-screen')"
      :aria-label="t('label.fit-to-screen')"
      @click="emit('fitToScreen')"
    >
      <FullscreenOutlined />
    </Button>
    <span class="ontology-control-buttons__rule" />
    <Button
      type="text"
      size="small"
      data-testid="zoom-in"
      :title="t('label.zoom-in')"
      :aria-label="t('label.zoom-in')"
      @click="emit('zoomIn')"
    >
      <ZoomInOutlined />
    </Button>
    <span class="ontology-control-buttons__rule" />
    <Button
      type="text"
      size="small"
      data-testid="zoom-out"
      :title="t('label.zoom-out')"
      :aria-label="t('label.zoom-out')"
      @click="emit('zoomOut')"
    >
      <ZoomOutOutlined />
    </Button>
    <span class="ontology-control-buttons__rule" />
    <Button
      type="text"
      size="small"
      data-testid="refresh"
      :title="t('label.refresh')"
      :aria-label="t('label.refresh')"
      :disabled="isLoading"
      @click="emit('refresh')"
    >
      <ReloadOutlined />
    </Button>
  </div>
</template>

<style scoped>
.ontology-control-buttons {
  display: flex;
  flex-shrink: 0;
  flex-wrap: nowrap;
  align-items: center;
  gap: 4px;
}
.ontology-control-buttons__rule {
  width: 1px;
  height: 24px;
  background: var(--sm-border-secondary);
}
</style>
