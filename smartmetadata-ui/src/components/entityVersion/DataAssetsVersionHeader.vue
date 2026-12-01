<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { computed } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Divider, Tooltip } from 'ant-design-vue';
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
import { getDataAssetsVersionHeaderInfo } from '@/utils/dataAssetsVersionHeaderUtils';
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

const extraInfo = computed(() => getDataAssetsVersionHeaderInfo(props.entityType, props.currentVersionData));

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
        <template v-for="(item, index) in extraInfo" :key="index">
          <Divider type="vertical" />
          <span
            v-if="item.kind === 'label'"
            class="data-assets-version-header__extra-label"
            :data-testid="item.dataTestId || 'version-extra-info'"
          >
            <span v-if="item.label" class="data-assets-version-header__extra-key">{{ t(item.label) }}: </span>
            <VersionDiffText :diff="item.value" />
          </span>
          <span v-else class="data-assets-version-header__extra-link" data-testid="version-extra-info">
            <a v-if="item.href" :href="item.href" target="_blank" rel="noopener noreferrer">
              <VersionDiffText :diff="item.value" />
            </a>
            <VersionDiffText v-else :diff="item.value" />
          </span>
        </template>
      </div>
    </div>
    <div class="data-assets-version-header__actions">
      <Tooltip :title="t('label.exit-version-history')">
        <Button
          class="data-assets-version-header__exit"
          data-testid="version-button"
          size="small"
          @click="emit('versionClick')"
        >
          <template #icon>
            <svg
              class="data-assets-version-header__exit-icon"
              viewBox="0 0 14 16"
              fill="currentColor"
              aria-hidden="true"
            >
              <path
                fill-rule="evenodd"
                clip-rule="evenodd"
                d="M0.719971 8.87999C0.719971 5.41052 3.5305 2.59999 6.99997 2.59999C7.76125 2.59999 8.44961 2.72225 9.06981 2.90759C9.33439 2.98666 9.48477 3.26525 9.4057 3.52983C9.32663 3.79441 9.04805 3.94479 8.78347 3.86572C8.24366 3.7044 7.65202 3.59999 6.99997 3.59999C4.08278 3.59999 1.71997 5.9628 1.71997 8.87999C1.71997 11.8042 4.08316 14.1667 6.99997 14.1667C9.91716 14.1667 12.28 11.8038 12.28 8.88666C12.28 7.80241 11.9513 6.79168 11.3906 5.95067C11.2374 5.72091 11.2995 5.41048 11.5293 5.2573C11.7591 5.10412 12.0695 5.16621 12.2227 5.39597C12.8887 6.39497 13.28 7.59757 13.28 8.88666C13.28 12.3561 10.4694 15.1667 6.99997 15.1667C3.53012 15.1667 0.719971 12.3558 0.719971 8.87999Z"
              />
              <path
                fill-rule="evenodd"
                clip-rule="evenodd"
                d="M7.49838 0.956204C7.70667 0.774897 8.02249 0.796765 8.2038 1.00505L10.1305 3.21838C10.3118 3.42667 10.2899 3.74249 10.0816 3.9238C9.87334 4.10511 9.55751 4.08324 9.3762 3.87496L7.44954 1.66162C7.26823 1.45334 7.2901 1.13751 7.49838 0.956204Z"
              />
              <path
                fill-rule="evenodd"
                clip-rule="evenodd"
                d="M10.1571 3.25187C10.32 3.47491 10.2711 3.7877 10.0481 3.95051L7.80142 5.59051C7.57838 5.75333 7.26559 5.7045 7.10278 5.48146C6.93996 5.25842 6.98879 4.94563 7.21183 4.78282L9.45849 3.14282C9.68153 2.98 9.99433 3.02883 10.1571 3.25187Z"
              />
            </svg>
          </template>
          {{ version }}
        </Button>
      </Tooltip>
    </div>
  </div>
</template>

<style scoped>
.data-assets-version-header {
  /* Official version-header-container: 87.5/12.5 stay on one row.
     Official getLayoutGutter(8, 12) is negative marginInline + rowGap only —
     a CSS column gap would make 87.5% + 12.5% wrap under the title. */
  display: flex;
  justify-content: space-between;
  flex-wrap: wrap;
  align-items: flex-start;
  column-gap: 0;
  row-gap: 12px;
  padding: 8px 0 12px;
}
.data-assets-version-header__main {
  max-width: 87.5%;
  flex: 0 0 87.5%;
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
  color: var(--sm-color-success-text);
  text-decoration: none;
}
.data-assets-version-header__meta .is-removed {
  color: var(--sm-color-error-text);
  text-decoration: line-through;
  text-decoration-thickness: 1.5px;
}
.data-assets-version-header__actions {
  max-width: 12.5%;
  flex: 0 0 12.5%;
  display: flex;
  justify-content: flex-end;
}
.data-assets-version-header__exit {
  color: var(--sm-text-secondary, rgba(0, 0, 0, 0.65));
}
.data-assets-version-header__exit-icon {
  width: 14px;
  height: 16px;
  display: block;
}
.data-assets-version-header__extra-label,
.data-assets-version-header__extra-link {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
}
.data-assets-version-header__extra-key {
  color: var(--sm-color-text-secondary, inherit);
  font-weight: 400;
}
</style>
