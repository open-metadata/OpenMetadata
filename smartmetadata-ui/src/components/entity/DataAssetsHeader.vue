<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.

  Official DataAssetsHeader two-row chrome: breadcrumbs + Follow / votes /
  open-task / Version StatItems; title + deleted + copy URL + LearningIcon
  + contract badge + source URL + Manage; metadata row with official
  Domain / Owner / Tier / Certification / Retention editors and extraInfo.
-->
<script setup lang="ts">
import { computed, ref } from 'vue';
import { useI18n } from 'vue-i18n';
import { useRouter } from 'vue-router';
import { Breadcrumb, Button, Input, Popover, Tag, Tooltip, Typography, message } from 'ant-design-vue';
import {
  CheckSquareOutlined,
  ClockCircleOutlined,
  CopyOutlined,
  DislikeOutlined,
  LikeOutlined,
  StarFilled,
  StarOutlined,
} from '@ant-design/icons-vue';
import LearningIcon from '@/components/shared/LearningIcon.vue';
import StatItem from '@/components/shared/StatItem.vue';
import WidgetCertificationCell from '@/components/shared/widgets/WidgetCertificationCell.vue';
import WidgetDomainCell from '@/components/shared/widgets/WidgetDomainCell.vue';
import WidgetOwnersCell from '@/components/shared/widgets/WidgetOwnersCell.vue';
import WidgetTierCell from '@/components/shared/widgets/WidgetTierCell.vue';
import AssetManageMenu from '@/components/entity/AssetManageMenu.vue';
import EntityAnnouncementDrawer from '@/components/entity/EntityAnnouncementDrawer.vue';
import type { AssetDetail } from '@/types/api';
import type { EntityBreadcrumb } from '@/features/crud/types';
import type { TagLabelInput } from '@/governance/assetPatch';
import type { GovernanceCatalog } from '@/governance/catalogOptions';
import { getEntityName } from '@/utils/dataContract';
import { getEntityTasksPath } from '@/utils/taskNavigation';
import { getSafeHttpUrl } from '@/catalog/safeHttpUrl';
import {
  getAssetHeaderExtraInfo,
  tableVersionLocation,
} from '@/catalog/tableDetails';

const props = withDefaults(
  defineProps<{
    entityType: string;
    asset: AssetDetail;
    breadcrumbs: EntityBreadcrumb[];
    isFollowing: boolean;
    followLoading?: boolean;
    followDisabled?: boolean;
    voteStatus?: 'votedUp' | 'votedDown' | 'unVoted' | '';
    voteLoading?: boolean;
    voteDisabled?: boolean;
    openTaskCount?: number;
    contractStatus?: string;
    canDelete: boolean;
    canRestore: boolean;
    canEditDisplayName: boolean;
    canEditAll: boolean;
    canViewAll: boolean;
    canEditOwners: boolean;
    canEditDomains: boolean;
    canEditTags: boolean;
    canEditCertification: boolean;
    catalog: GovernanceCatalog;
    onOwnersChange: (owners: Array<{ id: string; type: 'user' | 'team' }>) => Promise<unknown> | unknown;
    onDomainsChange: (domainIds: string[]) => Promise<unknown> | unknown;
    onTagsChange: (tags: TagLabelInput[]) => Promise<unknown> | unknown;
    onCertificationChange: (tagFqn?: string) => Promise<unknown> | unknown;
    onRetentionChange?: (value: string) => Promise<unknown> | unknown;
  }>(),
  {
    followLoading: false,
    followDisabled: false,
    voteStatus: 'unVoted',
    voteLoading: false,
    voteDisabled: false,
    openTaskCount: 0,
    contractStatus: undefined,
    onRetentionChange: undefined,
  },
);

const emit = defineEmits<{
  'toggle-follow': [];
  'toggle-vote': [direction: 'votedUp' | 'votedDown'];
  reloaded: [];
  'breadcrumb': [item: EntityBreadcrumb];
}>();

const { t } = useI18n();
const router = useRouter();

const entityName = computed(() => getEntityName(props.asset));
const hasDisplayName = computed(
  () => Boolean(props.asset.displayName && props.asset.displayName !== props.asset.name),
);
const extraInfo = computed(() =>
  getAssetHeaderExtraInfo(props.entityType, props.asset, (key, values) => t(key, values)),
);
const sourceUrl = computed(() => getSafeHttpUrl(props.asset.sourceUrl || props.asset.apiEndpointUrl || ''));
const announcementOpen = ref(false);
const hasCopied = ref(false);
const retentionOpen = ref(false);
const retentionValue = ref('');

function onBreadcrumb(item: EntityBreadcrumb): void {
  emit('breadcrumb', item);
  if (item.to) {
    void router.push(item.to).catch(() => {
      message.error(t('chrome.navFailed'));
    });
  }
}

function onVersion(): void {
  const path = tableVersionLocation(
    props.entityType,
    props.asset.fullyQualifiedName,
    props.asset.version,
  );
  if (!path) {
    return;
  }
  void router.push(path).catch((error: unknown) => {
    message.error(error instanceof Error ? error.message : t('chrome.navFailed'));
  });
}

function onOpenTasks(): void {
  void router.push(getEntityTasksPath(props.entityType, props.asset.fullyQualifiedName)).catch(() => {
    message.error(t('chrome.navFailed'));
  });
}

async function onCopyUrl(): Promise<void> {
  try {
    await navigator.clipboard.writeText(window.location.href);
    hasCopied.value = true;
    window.setTimeout(() => {
      hasCopied.value = false;
    }, 2000);
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('chrome.navFailed'));
  }
}

function openRetention(): void {
  retentionValue.value = props.asset.retentionPeriod || '';
  retentionOpen.value = true;
}

async function saveRetention(): Promise<void> {
  if (!props.onRetentionChange) {
    return;
  }
  await props.onRetentionChange(retentionValue.value.trim());
  retentionOpen.value = false;
}

</script>

<template>
  <div class="dah" data-testid="data-assets-header">
    <div class="dah__title-row">
      <Breadcrumb v-if="breadcrumbs.length" data-testid="entity-detail-breadcrumb">
        <Breadcrumb.Item v-for="(item, index) in breadcrumbs" :key="`${item.label}-${index}`">
          <a
            v-if="item.to"
            href="#"
            :data-testid="`entity-detail-crumb-${index}`"
            @click.prevent="onBreadcrumb(item)"
          >
            {{ item.label }}
          </a>
          <span v-else>{{ item.label }}</span>
        </Breadcrumb.Item>
      </Breadcrumb>
      <div class="dah__stats" data-testid="asset-header-stats">
        <StatItem
          :icon="isFollowing ? StarFilled : StarOutlined"
          :tooltip="isFollowing ? t('label.un-follow') : t('label.follow')"
          :sr-label="isFollowing ? t('label.un-follow') : t('label.follow')"
          test-id="asset-follow"
          :loading="followLoading"
          :disabled="followDisabled"
          :is-active="isFollowing"
          @click="emit('toggle-follow')"
        />
        <StatItem
          :icon="LikeOutlined"
          :count="asset.votes?.upVotes ?? 0"
          :tooltip="t('label.up-vote')"
          test-id="asset-vote-up"
          count-test-id="up-vote-count"
          :loading="voteLoading"
          :disabled="voteDisabled"
          :is-active="voteStatus === 'votedUp'"
          @click="emit('toggle-vote', 'votedUp')"
        />
        <StatItem
          :icon="DislikeOutlined"
          :count="asset.votes?.downVotes ?? 0"
          :tooltip="t('label.down-vote')"
          test-id="asset-vote-down"
          count-test-id="down-vote-count"
          :loading="voteLoading"
          :disabled="voteDisabled"
          :is-active="voteStatus === 'votedDown'"
          @click="emit('toggle-vote', 'votedDown')"
        />
        <StatItem
          v-if="(openTaskCount ?? 0) > 0"
          :icon="CheckSquareOutlined"
          :count="openTaskCount"
          :tooltip="t('label.open-task-plural')"
          test-id="open-task-stat"
          @click="onOpenTasks"
        />
        <StatItem
          :icon="ClockCircleOutlined"
          :count="asset.version ?? 0"
          :tooltip="t('label.version-plural-history')"
          test-id="asset-versions"
          @click="onVersion"
        />
      </div>
    </div>

    <div class="dah__entity-row">
      <div class="dah__title" data-testid="entity-header-title">
        <Typography.Title
          v-if="hasDisplayName"
          :level="2"
          class="dah__display-name"
          data-testid="entity-header-display-name"
        >
          {{ entityName }}
        </Typography.Title>
        <component
          :is="hasDisplayName ? 'p' : 'h2'"
          class="dah__name"
          :class="{ 'dah__name--primary': !hasDisplayName }"
          data-testid="entity-header-name"
        >
          {{ asset.name }}
        </component>
        <Tag v-if="asset.deleted" color="red" data-testid="deleted-badge">{{ t('label.deleted') }}</Tag>
        <Tooltip :title="hasCopied ? t('message.link-copy-to-clipboard') : t('label.copy-item', { item: t('label.url-uppercase') })">
          <Button type="text" data-testid="copy-url-button" class="dah__icon-btn" @click="onCopyUrl">
            <CopyOutlined />
          </Button>
        </Tooltip>
        <LearningIcon :page-id="entityType" :title="entityName" />
      </div>
      <div class="dah__trailing">
        <Tag v-if="contractStatus" data-testid="contract-result-badge">{{ contractStatus }}</Tag>
        <a
          v-if="sourceUrl"
          :href="sourceUrl"
          target="_blank"
          rel="noreferrer"
          data-testid="source-url-button"
        >
          {{ t('label.view-in-service-type', { serviceType: asset.serviceType || asset.service?.name || '' }) }}
        </a>
        <AssetManageMenu
          :entity-type="entityType"
          :asset="asset"
          :can-delete="canDelete"
          :can-restore="canRestore"
          :can-edit-display-name="canEditDisplayName"
          :can-edit-all="canEditAll"
          :can-view-all="canViewAll"
          @announcements="announcementOpen = true"
          @reloaded="emit('reloaded')"
        />
      </div>
    </div>

    <div class="dah__meta" data-testid="entity-header-extra-info">
      <div class="dah__meta-item">
        <span class="dah__meta-label">{{ t('label.domain') }}</span>
        <WidgetDomainCell
          :domains="asset.domains"
          :options="catalog.domains"
          :has-edit-access="canEditDomains"
          :on-change="onDomainsChange"
          test-id="header-domain"
        />
      </div>
      <div class="dah__meta-item">
        <span class="dah__meta-label">{{ t('label.owner-plural') }}</span>
        <WidgetOwnersCell
          :owners="asset.owners"
          :options="catalog.owners"
          :has-edit-access="canEditOwners"
          :on-change="onOwnersChange"
          test-id="header-owners"
        />
      </div>
      <div class="dah__meta-item">
        <span class="dah__meta-label">{{ t('label.tier') }}</span>
        <WidgetTierCell
          :tags="asset.tags"
          :options="catalog.tags"
          :has-edit-access="canEditTags"
          :on-tags-change="onTagsChange"
          test-id="header-tier"
        />
      </div>
      <div class="dah__meta-item">
        <span class="dah__meta-label">{{ t('label.certification') }}</span>
        <WidgetCertificationCell
          :certification-tag-fqn="asset.certification?.tagLabel?.tagFQN"
          :options="catalog.tags"
          :has-edit-access="canEditCertification"
          :on-change="onCertificationChange"
          test-id="header-certification"
        />
      </div>
      <div v-if="entityType === 'table'" class="dah__meta-item">
        <span class="dah__meta-label">{{ t('label.retention-period') }}</span>
        <span data-testid="header-retention">{{ asset.retentionPeriod || '—' }}</span>
        <Popover v-if="onRetentionChange && canEditAll" v-model:open="retentionOpen" trigger="click">
          <template #content>
            <Input v-model:value="retentionValue" data-testid="retention-input" @pressEnter="saveRetention" />
            <Button type="primary" size="small" data-testid="retention-save" @click="saveRetention">
              {{ t('label.save') }}
            </Button>
          </template>
          <Button type="link" size="small" data-testid="edit-retention" @click="openRetention">
            {{ t('label.edit-entity', { entity: t('label.retention-period') }) }}
          </Button>
        </Popover>
      </div>
      <div v-for="item in extraInfo" :key="item.label" class="dah__meta-item" :data-testid="item.testId">
        <span class="dah__meta-label">{{ item.label }}</span>
        <span>{{ item.value }}</span>
      </div>
    </div>

    <EntityAnnouncementDrawer
      v-model:open="announcementOpen"
      :entity-type="entityType"
      :fqn="asset.fullyQualifiedName"
    />
  </div>
</template>

<style scoped>
.dah {
  display: flex;
  flex-direction: column;
  gap: var(--sm-spacing-sm);
  letter-spacing: normal;
}
.dah__title-row,
.dah__entity-row {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--sm-spacing-md);
}
.dah__stats,
.dah__trailing,
.dah__title,
.dah__meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--sm-spacing-sm);
}
.dah__display-name,
.dah__name {
  margin: 0;
  letter-spacing: normal;
}
.dah__name {
  font-size: 14px;
  color: var(--sm-text-tertiary);
}
.dah__name--primary {
  font-size: 20px;
  font-weight: 600;
  color: var(--sm-text);
}
.dah__meta-item {
  display: inline-flex;
  align-items: center;
  gap: var(--sm-spacing-xs);
}
.dah__meta-label {
  color: var(--sm-text-tertiary);
  font-size: 12px;
}
.dah__icon-btn {
  letter-spacing: normal;
  padding: 0;
}
</style>
