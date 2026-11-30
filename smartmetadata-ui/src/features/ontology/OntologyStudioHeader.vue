<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts" generic="M extends string">
/**
 * Official OntologyStudioHeader (classic sidebar layout). Official
 * also has an AI-app-mode variant; this port keeps the go-forward
 * classic header: title, optional scope slot, official mode tabs
 * (`mode-tab-{id}`), and an actions slot. Mode is internal.
 */
import type { StudioModeTab } from '@/features/ontology/studioModes';

const props = defineProps<{
  modes: StudioModeTab[];
  mode: M;
}>();

const emit = defineEmits<{
  modeChange: [mode: M];
}>();

function onSelect(id: string): void {
  if (props.modes.some((tab) => tab.id === id)) {
    emit('modeChange', id as M);
  }
}
</script>

<template>
  <header class="ontology-studio-header" data-testid="ontology-studio-header" data-tour-step="ontology-studio">
    <div class="ontology-studio-header__row">
      <h1 class="ontology-studio-header__title">{{ $t('label.ontology-studio') }}</h1>
      <div class="ontology-studio-header__scope">
        <slot name="scopeMenu" />
      </div>
      <div
        v-if="modes.length"
        class="ontology-studio-header__modes"
        role="tablist"
        :aria-label="$t('label.mode')"
      >
        <button
          v-for="tab in modes"
          :key="tab.id"
          type="button"
          class="ontology-studio-header__tab"
          :class="{ 'is-active': mode === tab.id }"
          :data-testid="`mode-tab-${tab.id}`"
          :aria-selected="mode === tab.id"
          role="tab"
          @click="onSelect(tab.id)"
        >
          {{ $t(tab.labelKey) }}
        </button>
      </div>
      <span class="ontology-studio-header__spacer" />
      <div class="ontology-studio-header__actions">
        <slot name="actions" />
      </div>
    </div>
  </header>
</template>

<style scoped>
.ontology-studio-header {
  flex-shrink: 0;
  border-bottom: 1px solid var(--sm-border-secondary);
  background: var(--sm-bg-container);
}
.ontology-studio-header__row {
  display: flex;
  align-items: center;
  gap: 12px;
  min-height: 56px;
  min-width: 0;
  padding: 0 16px;
}
.ontology-studio-header__title {
  margin: 0;
  font-size: 14px;
  font-weight: 700;
  white-space: nowrap;
  color: var(--sm-text-primary, inherit);
}
.ontology-studio-header__scope {
  min-width: 72px;
  max-width: 260px;
  flex-shrink: 1;
}
.ontology-studio-header__modes {
  display: flex;
  flex-shrink: 0;
  gap: 4px;
}
.ontology-studio-header__tab {
  border: 1px solid var(--sm-border-color);
  background: transparent;
  border-radius: 6px;
  padding: 4px 10px;
  cursor: pointer;
  font-size: 13px;
}
.ontology-studio-header__tab.is-active {
  background: var(--sm-color-primary);
  border-color: var(--sm-color-primary);
  color: var(--sm-text-on-primary);
}
.ontology-studio-header__spacer {
  flex: 1 1 auto;
  min-width: 0;
}
.ontology-studio-header__actions {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  gap: 8px;
}
</style>
