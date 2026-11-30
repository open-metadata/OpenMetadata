<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0 (the "License");
  you may obtain a copy of the License at

      http://www.apache.org/licenses/LICENSE-2.0
-->
<script setup lang="ts">
import type { StudioTab } from './studioModes';

defineProps<{
  caption: string;
  surfaces: StudioTab[];
  surface?: string;
}>();

const emit = defineEmits<{
  'surface-change': [surface: string];
}>();
</script>

<template>
  <nav class="ontology-studio-subbar" data-testid="ontology-studio-subbar" :aria-label="caption">
    <span class="ontology-studio-subbar__caption">{{ caption }}</span>
    <div v-if="surfaces.length > 0" class="ontology-studio-subbar__tabs" role="tablist" :aria-label="caption">
      <button
        v-for="tab in surfaces"
        :key="tab.id"
        type="button"
        role="tab"
        :class="{ 'is-active': surface === tab.id }"
        :data-testid="`submode-tab-${tab.id}`"
        :aria-selected="surface === tab.id ? 'true' : 'false'"
        @click="emit('surface-change', tab.id)"
      >
        {{ tab.label }}
      </button>
    </div>
    <div class="ontology-studio-subbar__actions">
      <slot />
    </div>
    <span class="ontology-studio-subbar__spacer" />
    <div class="ontology-studio-subbar__trailing">
      <slot name="trailing" />
    </div>
  </nav>
</template>

<style scoped>
.ontology-studio-subbar {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  gap: 12px;
  height: 46px;
  padding: 0 18px;
  overflow-x: auto;
  border-bottom: 1px solid var(--sm-border-secondary);
  background: var(--sm-bg-container);
}

.ontology-studio-subbar__caption {
  flex-shrink: 0;
  color: var(--sm-text-secondary);
  font-size: 12px;
  font-weight: 600;
  letter-spacing: 0.06em;
  text-transform: uppercase;
}

.ontology-studio-subbar__tabs {
  display: flex;
  flex-shrink: 0;
  gap: 4px;
}

.ontology-studio-subbar__tabs button {
  border: 1px solid var(--sm-border-color);
  background: var(--sm-bg-container);
  color: var(--sm-text-primary);
  border-radius: var(--sm-border-radius);
  padding: 4px 10px;
  cursor: pointer;
}

.ontology-studio-subbar__tabs button.is-active {
  border-color: var(--sm-color-primary);
  color: var(--sm-color-primary);
}

.ontology-studio-subbar__actions,
.ontology-studio-subbar__trailing {
  display: flex;
  align-items: center;
  gap: 12px;
}

.ontology-studio-subbar__spacer {
  flex: 1;
}
</style>
