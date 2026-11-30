<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { computed } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Divider, Tooltip } from 'ant-design-vue';
import { HistoryOutlined } from '@ant-design/icons-vue';
import type { TextDiffResult } from '@/ingestion/versionDiff';
import {
  hasTierDisplay,
  type DiffLabel,
  type DiffReference,
  type TierDisplay,
} from '@/ingestion/versionDiff';
import { getEntityName } from '@/components/shared/profilePictureUtils';
import SmBreadcrumb from '@/components/shared/SmBreadcrumb.vue';
import VersionDiffText from '@/components/ingestion/VersionDiffText.vue';
import ServiceLogo from '@/components/ingestion/ServiceLogo.vue';
import type { AssetDetail } from '@/types/api';

const props = defineProps<{
  breadcrumbLinks?: { name: string; path?: string }[];
  version: string;
  deleted?: boolean;
  displayName: TextDiffResult;
  currentVersionData: AssetDetail;
  ownerDisplayName?: Map<string, DiffLabel>;
  tierDisplayName?: TierDisplay;
  ownerRef?: DiffReference[];
  domainDisplayName?: DiffLabel[];
  domains?: DiffReference[];
  entityType: string;
  serviceName?: string;
}>();

const emit = defineEmits<{ versionClick: [] }>();
const { t } = useI18n();

const entityName = computed(() => getEntityName(props.currentVersionData) || props.currentVersionData.name);
const crumbs = computed(() =>
  (props.breadcrumbLinks ?? []).map((link) => ({ label: link.name, to: link.path })),
);

const logoSource = computed(() => {
  const serviceType = props.currentVersionData.serviceType;
  if (!serviceType) {
    return undefined;
  }
  return { serviceType };
});

const owners = computed(() => props.ownerRef ?? props.currentVersionData.owners ?? []);

function ownerLabel(owner: DiffReference): DiffLabel | string {
  const key = owner.id || owner.fullyQualifiedName || owner.name || '';
  return props.ownerDisplayName?.get(key) ?? getEntityName(owner) ?? owner.name ?? '';
}

function isDiffLabel(value: unknown): value is DiffLabel {
  return Boolean(value && typeof value === 'object' && 'text' in (value as object) && 'change' in (value as object));
}

function diffChangeClass(value: DiffLabel | string | undefined): string {
  if (isDiffLabel(value) && (value.change === 'added' || value.change === 'removed')) {
    return `is-${value.change}`;
  }
  return '';
}

function diffText(value: DiffLabel | string | undefined, fallback = ''): string {
  if (isDiffLabel(value)) {
    return value.text;
  }
  return typeof value === 'string' ? value : fallback;
}

const showTierDiff = computed(() => hasTierDisplay(props.tierDisplayName));
</script>

<template>
  <div class="data-assets-version-header" data-testid="data-assets-version-header">
    <div class="data-assets-version-header__main">
      <SmBreadcrumb v-if="crumbs.length" :items="crumbs" />
      <div class="data-assets-version-header__title">
        <ServiceLogo
          v-if="logoSource"
          class="data-assets-version-header__icon"
          :source="logoSource"
        />
        <div class="data-assets-version-header__title-text">
          <h1 data-testid="entity-header-name">
            <VersionDiffText :diff="displayName" />
          </h1>
          <span
            v-if="currentVersionData.name && currentVersionData.name !== entityName"
            class="data-assets-version-header__name"
          >
            {{ currentVersionData.name }}
          </span>
          <span v-if="deleted" class="data-assets-version-header__deleted" data-testid="deleted-badge">
            {{ t('label.deleted') }}
          </span>
        </div>
      </div>
      <div class="data-assets-version-header__meta" data-testid="entity-header-info">
        <template v-if="entityType !== 'metadataService'">
          <span class="data-assets-version-header__domains" data-testid="domain">
            <template v-if="domains?.length">
              <span
                v-for="(domain, index) in domains"
                :key="domain.id || domain.fullyQualifiedName || index"
                :class="diffChangeClass(domainDisplayName?.[index])"
              >
                {{
                  isDiffLabel(domainDisplayName?.[index])
                    ? domainDisplayName?.[index]?.text
                    : (getEntityName(domain) || domain.name)
                }}
              </span>
            </template>
            <span v-else>{{ t('label.no-entity', { entity: t('label.domain-plural') }) }}</span>
          </span>
          <Divider type="vertical" />
        </template>
        <span class="data-assets-version-header__owners" data-testid="owner-label">
          <template v-if="owners.length">
            <span
              v-for="owner in owners"
              :key="owner.id || owner.name"
              :class="diffChangeClass(ownerLabel(owner))"
            >
              {{ diffText(ownerLabel(owner), owner.name || '') }}
            </span>
          </template>
          <span v-else>{{ t('label.no-entity', { entity: t('label.owner-plural') }) }}</span>
        </span>
        <Divider type="vertical" />
        <span data-testid="Tier" class="data-assets-version-header__tier">
          <VersionDiffText v-if="showTierDiff && tierDisplayName" :diff="tierDisplayName" />
          <template v-else>{{ t('label.no-entity', { entity: t('label.tier') }) }}</template>
        </span>
      </div>
    </div>
    <div class="data-assets-version-header__actions">
      <Tooltip :title="t('label.exit-version-history')">
        <Button data-testid="version-button" @click="emit('versionClick')">
          <template #icon><HistoryOutlined /></template>
          {{ version }}
        </Button>
      </Tooltip>
    </div>
  </div>
</template>

<style scoped>
.data-assets-version-header {
  display: flex;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
  align-items: flex-start;
  padding: 8px 0 12px;
}
.data-assets-version-header__main {
  flex: 1 1 70%;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.data-assets-version-header__title {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.data-assets-version-header__icon {
  width: 36px;
  height: 36px;
  flex: 0 0 36px;
}
.data-assets-version-header__title-text {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
  min-width: 0;
}
.data-assets-version-header__title h1 {
  margin: 0;
  font-size: 20px;
  font-weight: 600;
  color: var(--sm-text-primary);
}
.data-assets-version-header__name,
.data-assets-version-header__meta {
  color: var(--sm-color-text-secondary, var(--sm-text-primary));
}
.data-assets-version-header__deleted {
  padding: 0 8px;
  border-radius: 4px;
  background: var(--sm-color-error-bg);
  color: var(--sm-color-error-text);
  font-size: 12px;
}
.data-assets-version-header__meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  font-weight: 500;
  white-space: nowrap;
}
.data-assets-version-header__domains,
.data-assets-version-header__owners,
.data-assets-version-header__tier {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.data-assets-version-header__meta .is-added {
  text-decoration: underline;
}
.data-assets-version-header__meta .is-removed {
  text-decoration: line-through;
  color: var(--sm-color-text-secondary, rgba(0, 0, 0, 0.45));
}
.data-assets-version-header__actions {
  flex: 0 0 auto;
}
</style>
