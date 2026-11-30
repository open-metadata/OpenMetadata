<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { computed } from 'vue';
import { useI18n } from 'vue-i18n';
import { useRouter } from 'vue-router';
import { Alert, Breadcrumb, Card, Empty, Space, Spin, Tag, Tabs, Typography, message } from 'ant-design-vue';
import PageHeader from '@/components/shared/PageHeader.vue';
import type { EntityBreadcrumb, EntityDetailTab } from './types';

const { t } = useI18n();
const router = useRouter();

const props = withDefaults(
  defineProps<{
    title: string;
    name?: string;
    fqn?: string;
    deleted?: boolean;
    lead?: string;
    loading?: boolean;
    error?: string;
    empty?: boolean;
    breadcrumbs?: EntityBreadcrumb[];
    tabs?: EntityDetailTab[];
    activeTab?: string;
    tabsTestId?: string;
    headerContainerTestId?: string;
    entityPageHeaderTestId?: string;
    isBeta?: boolean;
    learningPageId?: string;
    /**
     * When true (default), wrap the shell in a Card so existing entity
     * pages keep their current chrome. Official ServiceDetailsPage uses
     * PageLayoutV1 without a page-level card around header, tabs, and
     * columns; service detail opts out with framed=false.
     */
    framed?: boolean;
  }>(),
  {
    name: '',
    fqn: '',
    deleted: false,
    lead: '',
    loading: false,
    error: '',
    empty: false,
    breadcrumbs: () => [],
    tabs: () => [],
    activeTab: '',
    tabsTestId: 'entity-detail-tabs',
    headerContainerTestId: undefined,
    entityPageHeaderTestId: undefined,
    isBeta: false,
    learningPageId: undefined,
    framed: true,
  },
);

const emit = defineEmits<{
  'update:activeTab': [key: string];
}>();

const showName = computed(() => Boolean(props.name) && props.name !== props.title);

/** Subtitle text for PageHeader: name and FQN joined, empty when neither. */
const subtitleText = computed(() => {
  const parts: string[] = [];
  if (showName.value && props.name) {
    parts.push(props.name);
  }
  if (props.fqn) {
    parts.push(props.fqn);
  }
  return parts.join(' · ');
});
const currentTab = computed(() => {
  // B-1 clamp (official `getRenderedActiveTab`): the requested tab
  // only when it is in the rendered list, else the first rendered
  // tab. Views keep their initial `activeTab` while a customization
  // can remove that tab, so passing the request through unclamped
  // leaves antd with no selected tab and a blank content area. An
  // empty list keeps the `''` "no tab" value; the `v-if` below keeps
  // Tabs unmounted in that case.
  if (props.activeTab && props.tabs.some((tab) => tab.key === props.activeTab)) {
    return props.activeTab;
  }
  return props.tabs[0]?.key || '';
});
const emptyDescription = computed(() => t('crud.empty'));
const shellRoot = computed(() => (props.framed ? Card : 'div'));

function onBreadcrumb(item: EntityBreadcrumb): void {
  if (item.to) {
    // Fix1 nav contract: a failed navigation must surface, never vanish silently.
    // vue-router throws synchronously for an unresolvable name, so .catch
    // alone is not enough — the try/catch covers the synchronous throw.
    try {
      router.push(item.to).catch(() => {
        message.error(t('chrome.navFailed'));
      });
    } catch {
      message.error(t('chrome.navFailed'));
    }
  }
}
</script>

<template>
  <component
    :is="shellRoot"
    data-testid="entity-detail-shell"
    :class="{ 'entity-detail-shell--unframed': !framed }"
  >
    <Spin :spinning="loading">
      <Space direction="vertical" size="middle" style="width: 100%">
        <div
          :data-testid="headerContainerTestId || undefined"
          class="entity-detail__header-block"
        >
          <slot v-if="$slots.header" name="header" />
          <template v-else>
          <div
            v-if="breadcrumbs.length || $slots['header-toolbar']"
            class="entity-detail__crumb-row"
          >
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
            <div v-if="$slots['header-toolbar']" class="entity-detail__toolbar">
              <slot name="header-toolbar" />
            </div>
          </div>
          <div class="entity-detail__head" :data-testid="entityPageHeaderTestId || undefined">
          <div v-if="$slots['header-title']" class="entity-detail__head-custom">
            <slot name="header-title" />
            <div v-if="lead || $slots.meta" class="entity-detail__head-below">
              <Typography.Paragraph v-if="lead" type="secondary" data-testid="entity-detail-lead">
                {{ lead }}
              </Typography.Paragraph>
              <slot name="meta" />
            </div>
          </div>
          <PageHeader
            v-else
            :header="title"
            :sub-header="subtitleText || undefined"
            :is-beta="isBeta"
            :learning-page-id="learningPageId"
            test-id="entity-detail"
          >
            <template #badge>
              <Tag v-if="deleted" color="red" data-testid="entity-detail-deleted">{{ t('crud.deleted') }}</Tag>
            </template>
            <template #below>
              <Typography.Paragraph v-if="lead" type="secondary" data-testid="entity-detail-lead">
                {{ lead }}
              </Typography.Paragraph>
              <slot name="meta" />
            </template>
          </PageHeader>
          <Space class="entity-detail__actions" wrap>
            <slot name="actions" />
          </Space>
          </div>
          </template>
        </div>
        <Alert v-if="error" type="error" show-icon :message="error" data-testid="entity-detail-error" />
        <!-- Additive error-action slot (M-3): rendered only when an error
             is present and the consumer provides the slot, so consumers
             without it see no extra DOM. The shell owns error rendering
             and has no other slot adjacent to the error; a view that
             lost its retry action in the shell migration restores it
             here, next to the error it belongs to. -->
        <div v-if="error && $slots['error-action']" data-testid="entity-detail-error-action">
          <slot name="error-action" />
        </div>
        <Empty
          v-if="!loading && !error && empty"
          data-testid="entity-detail-empty"
        >
          <template #description>
            <div>{{ emptyDescription }}</div>
            <Typography.Text type="secondary">{{ t('crud.emptyHint') }}</Typography.Text>
          </template>
        </Empty>
        <template v-else-if="!empty">
          <div
            v-if="tabs.length"
            class="entity-detail__tab-bar"
            :class="{ 'entity-detail__tab-bar--with-extra': $slots['tab-bar-extra'] }"
          >
            <Tabs
              class="entity-detail-tabs"
              :data-testid="tabsTestId"
              :active-key="currentTab"
              @change="(key: string | number) => emit('update:activeTab', String(key))"
            >
            <template v-if="$slots['tab-bar-extra']" #rightExtra>
              <div class="entity-detail__tab-extra">
                <slot name="tab-bar-extra" />
              </div>
            </template>
            <Tabs.TabPane v-for="tab in tabs" :key="tab.key" force-render>
              <!-- Official Tabs.Item puts data-testid on the tab label
                   (TestCaseClassBase labelProps.id), not the panel. -->
              <template #tab>
                <span :data-testid="tab.testId" class="entity-detail-tab-label-anchor">
                  <template v-if="tab.count !== undefined">
                    <span class="entity-detail-tab-label">{{ tab.label }}</span>
                    <span
                      class="entity-detail-tab-count"
                      :data-testid="tab.testId ? `${tab.testId}-count` : undefined"
                    >
                      {{ tab.count }}
                    </span>
                  </template>
                  <template v-else>{{ tab.label }}</template>
                </span>
              </template>
              <slot :name="tab.key" />
            </Tabs.TabPane>
            </Tabs>
          </div>
          <slot v-else />
        </template>
      </Space>
    </Spin>
  </component>
</template>

<style scoped>
.entity-detail__crumb-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px 16px;
}

.entity-detail__toolbar {
  flex-shrink: 0;
  margin-left: auto;
}

.entity-detail__head {
  display: flex;
  justify-content: space-between;
  gap: 16px;
  align-items: flex-start;
}

.entity-detail__head-custom {
  flex: 1 1 auto;
  min-width: 0;
}

.entity-detail__head-below {
  margin-top: 8px;
}

.entity-detail__tab-bar {
  width: 100%;
  min-width: 0;
}

.entity-detail-tabs {
  width: 100%;
  flex: 1 1 auto;
  min-width: 0;
}

.entity-detail-shell--unframed {
  width: 100%;
  min-width: 0;
}

.entity-detail__tab-bar--with-extra {
  min-height: 42px;
}

.entity-detail__tab-extra {
  flex-shrink: 0;
  padding-bottom: 4px;
}

.entity-detail__actions {
  flex-shrink: 0;
}

.entity-detail-tab-count {
  display: inline-block;
  margin-left: 6px;
  padding: 0 6px;
  border-radius: var(--sm-border-radius);
  background: var(--sm-color-primary-bg);
  color: var(--sm-brand);
  font-size: 12px;
  line-height: 18px;
}
</style>
