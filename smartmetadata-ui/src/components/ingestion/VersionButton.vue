<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { useI18n } from 'vue-i18n';
import type { EntityVersion } from '@/api/entities';
import UserPopOverCard from '@/components/shared/UserPopOverCard.vue';
import {
  getSummary,
  isMajorVersionForEntry,
  type TranslateFn,
} from '@/ingestion/versionDiff';
import { getUserPath } from '@/utils/fqnPaths';

/**
 * Port of official VersionButton (pin a3012259ca,
 * components/Entity/EntityVersionTimeLine/VersionButton.tsx:43-113):
 * one version entry — `vX.Y` text, Major badge, change summary,
 * user link with popover card, and timestamp. The version text
 * normalizes through `parseFloat(...).toFixed(1)`; selection is the
 * caller's string comparison.
 */
const props = defineProps<{
  entry: EntityVersion;
  selected: boolean;
}>();

const emit = defineEmits<{
  select: [version: string];
}>();

const { t } = useI18n();
const translate: TranslateFn = (key, params) => t(key, params ?? {});

const versionText = `v${Number.parseFloat(String(props.entry.version)).toFixed(1)}`;
const isMajor = isMajorVersionForEntry(
  props.entry.version,
  props.entry.changeDescription?.previousVersion,
);
const summary = getSummary({ changeDescription: props.entry.changeDescription, isGlossaryTerm: Boolean(props.entry.glossary) }, translate);

function onSelect(): void {
  emit('select', String(props.entry.version));
}
</script>

<template>
  <div
    role="button"
    tabindex="0"
    :aria-label="versionText"
    :data-testid="`version-entry-${versionText}`"
    :class="['version-button', 'timeline-content', { 'version-button--selected': props.selected }]"
    @click="onSelect"
    @keydown.enter="onSelect"
    @keydown.space.prevent="onSelect"
  >
    <div class="timeline-wrapper">
      <span
        :data-testid="`version-selector-${versionText}`"
        :class="[
          'version-button__rounder',
          'timeline-rounder',
          { 'version-button__rounder--major': isMajor, selected: props.selected, major: isMajor },
        ]"
      />
      <span class="timeline-line" />
    </div>
    <div>
      <div class="version-button__version" :class="{ 'version-button__version--selected': props.selected }">
        <span>{{ versionText }}</span>
        <span v-if="isMajor" class="version-button__major">
          {{ t('settings.services.version.major') }}
        </span>
      </div>
      <div
        data-testid="version-change-description"
        :class="{ 'diff-description': props.selected }"
      >
        <p v-for="(paragraph, index) in summary" :key="index">{{ paragraph }}</p>
      </div>
      <div class="version-button__meta">
        <UserPopOverCard
          :user-name="props.entry.updatedBy ?? ''"
          show-user-name
          :profile-width="16"
          :to="getUserPath(props.entry.updatedBy ?? '')"
        />
        <span class="version-button__timestamp">
          {{ props.entry.updatedAt ? new Date(props.entry.updatedAt).toLocaleString() : '' }}
        </span>
      </div>
    </div>
  </div>
</template>

<style scoped>
.version-button {
  display: flex;
  gap: 12px;
  padding-bottom: 16px;
  cursor: pointer;
}

.timeline-wrapper {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding-right: 16px;
  flex-shrink: 0;
}

.version-button__rounder,
.timeline-rounder {
  position: relative;
  display: block;
  width: 18px;
  height: 18px;
  flex-shrink: 0;
  box-sizing: border-box;
  border-radius: 50%;
  border: 3px solid var(--sm-color-primary-25);
  background: transparent;
  margin-top: 2px;
}

.version-button__rounder--major,
.timeline-rounder.major,
.timeline-rounder.major.selected {
  border-color: var(--sm-version-major);
}

.version-button--selected .version-button__rounder,
.timeline-rounder.selected {
  border: 3px solid var(--sm-color-primary);
}

.timeline-rounder.selected::after,
.version-button--selected .version-button__rounder::after {
  content: '';
  display: block;
  margin: 2px;
  width: 8px;
  height: 8px;
  border-radius: 50%;
  border: 2px solid var(--sm-color-primary);
  background-color: var(--sm-color-primary);
}

.timeline-rounder.major.selected::after,
.version-button--selected .version-button__rounder--major::after {
  border-color: var(--sm-version-major);
  background-color: var(--sm-version-major);
}

.timeline-line {
  display: block;
  width: 2px;
  flex: 1 1 auto;
  min-height: 16px;
  background-color: var(--sm-color-primary-25);
}

.version-button__version {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 500;
}

.version-button__version--selected {
  color: var(--sm-color-primary);
}

.version-button__major {
  font-size: 12px;
  font-weight: 500;
  padding: 0 4px;
  border-radius: 4px;
  background-color: var(--sm-version-major-bg);
}

.diff-description {
  color: var(--sm-color-success-text);
}

.version-button__meta {
  display: flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
}

.version-button__timestamp {
  font-style: italic;
  font-weight: 500;
}
</style>
