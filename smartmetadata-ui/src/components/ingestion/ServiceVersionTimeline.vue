<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { CloseOutlined } from '@ant-design/icons-vue';
import { Button, Tooltip } from 'ant-design-vue';
import type { EntityVersion } from '@/api/entities';
import { getLimitByResource } from '@/api/limits';
import VersionButton from '@/components/ingestion/VersionButton.vue';
import { partitionVersionTimeline } from '@/ingestion/versionDiff';

/**
 * Port of official EntityVersionTimeLine (pin a3012259ca,
 * components/Entity/EntityVersionTimeLine/EntityVersionTimeLine.tsx:
 * 40-120): the version-history aside. Truncation follows the pin's
 * `maxAllowed > 0` rule exactly (R-T3): -1 or 0 renders everything
 * with no upgrade prompt; a positive limit truncates only when the
 * list actually overflows, and the hidden entries still render
 * inside the `+N more versions` tooltip. The upgrade prompt keeps
 * the pin's two text lines but carries NO clickable CTA, no empty
 * button, and no dead link — there is no billing destination in
 * this build (T-3 narrow product exception).
 */
const props = defineProps<{
  versions: EntityVersion[];
  currentVersion: string | number;
  maxVersions?: number;
  /**
   * Official EntityVersionTimeLine entityType: used to fetch
   * getResourceLimit / configuredLimit.maxVersions. Official
   * GlossaryVersion always passes EntityType.GLOSSARY ('glossary').
   */
  entityType?: string;
}>();

const emit = defineEmits<{
  select: [version: string];
  close: [];
}>();

const { t } = useI18n();

// Official default when the limits store has no entry is maxVersions: -1
// (render everything). A failed fetch is fail-open, same as service
// version pages: leave the cap at -1 rather than inventing a lock-out.
const fetchedMaxVersions = ref(-1);

watch(
  () => props.entityType,
  async (entityType) => {
    if (!entityType) {
      fetchedMaxVersions.value = -1;
      return;
    }
    try {
      const limit = await getLimitByResource(entityType);
      fetchedMaxVersions.value =
        limit.featureLimitStatuses[0]?.configuredLimit.maxVersions ?? -1;
    } catch {
      fetchedMaxVersions.value = -1;
    }
  },
  { immediate: true },
);

const resolvedMaxVersions = computed(() =>
  props.maxVersions !== undefined ? props.maxVersions : fetchedMaxVersions.value,
);

const partition = computed(() => partitionVersionTimeline(props.versions, resolvedMaxVersions.value));

function isSelected(version: number | string | undefined): boolean {
  return String(version) === String(props.currentVersion);
}
</script>

<template>
  <aside
    role="dialog"
    class="versions-list-container"
    :aria-label="t('label.version-plural-history')"
    data-testid="versions-list-container"
  >
    <div class="versions-list-header service-version-timeline__header">
      <span class="service-version-timeline__title">
        {{ t('label.version-plural-history') }}
      </span>
      <Button type="text" size="small" data-testid="versions-list-close" @click="emit('close')">
        <CloseOutlined />
      </Button>
    </div>
    <div class="versions-list-body service-version-timeline__body">
      <VersionButton
        v-for="entry in partition.visible"
        :key="String(entry.version)"
        :entry="entry"
        :selected="isSelected(entry.version)"
        @select="emit('select', $event)"
      />
      <template v-if="partition.hidden.length > 0">
        <Tooltip
          :title="t('settings.services.version.moreVersions', { count: partition.hidden.length })"
        >
          <div class="service-version-timeline__hidden">
            <VersionButton
              v-for="entry in partition.hidden"
              :key="String(entry.version)"
              :entry="entry"
              :selected="isSelected(entry.version)"
              @select="emit('select', $event)"
            />
          </div>
        </Tooltip>
        <div class="service-version-timeline__upgrade">
          <h4>{{ t('settings.services.version.unlockAllHistory') }}</h4>
          <p>{{ t('settings.services.version.upgradeToPaidPlan') }}</p>
        </div>
      </template>
    </div>
  </aside>
</template>

<style scoped>
/* Official versions-list-container (entity-version-time-line.less):
   a 330px fixed drawer, not an in-flow 220px column. z-index is local
   to this aside (official uses the dropdown layer). */
.versions-list-container {
  position: fixed;
  top: 0;
  right: 0;
  bottom: 0;
  z-index: var(--sm-z-dropdown, 1000);
  display: flex;
  flex-direction: column;
  width: 330px;
  background: var(--sm-bg-container);
  border-left: 1px solid var(--sm-border-secondary, rgba(0, 0, 0, 0.08));
}

.versions-list-header,
.service-version-timeline__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 16px;
  font-size: 14px;
  border-bottom: 1px solid var(--sm-border-secondary, rgba(0, 0, 0, 0.08));
}

.service-version-timeline__title {
  font-weight: 500;
  color: var(--sm-color-primary);
}

.versions-list-body,
.service-version-timeline__body {
  flex: 1;
  min-height: 0;
  overflow: auto;
  padding: 16px;
}

.service-version-timeline__upgrade {
  margin-top: 8px;
}

.service-version-timeline__upgrade h4 {
  margin: 0 0 4px;
  font-weight: 500;
}

.service-version-timeline__upgrade p {
  margin: 0;
  color: var(--hatch-widget-muted, rgba(0, 0, 0, 0.45));
}
</style>
