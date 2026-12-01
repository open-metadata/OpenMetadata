<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official GlossaryPage: one page for `/glossary` and `/glossary/:fqn`.
 * Left panel is official GlossaryLeftPanel inside ResizableLeftPanels
 * (collapse the left side, minWidth 280, flex 0.13). An empty
 * installation shows FeaturesPlaceholder onboarding and the add-glossary
 * drawer. A URL with no FQN replace-navigates to the first glossary.
 * Missing FQNs stay a real 404 on the right, not a silent first-item
 * fallback (GlossaryPage.component.tsx).
 */
import { computed, onMounted, onUnmounted, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { useRoute, useRouter } from 'vue-router';
import { Button, Spin } from 'ant-design-vue';
import { PlusOutlined } from '@ant-design/icons-vue';
import FeaturesPlaceholder from '@/components/shared/FeaturesPlaceholder.vue';
import PermissionPlaceholder from '@/components/shared/PermissionPlaceholder.vue';
import ResizablePanels from '@/components/shared/ResizablePanels.vue';
import GlossaryCreateDrawer from '@/components/governance/GlossaryCreateDrawer.vue';
import GlossaryLeftPanel from '@/components/governance/GlossaryLeftPanel.vue';
import OfficialFqnEntityView from '@/views/governance/OfficialFqnEntityView.vue';
import { splitFqn } from '@/catalog/fqn';
import { listGlossaries } from '@/api/glossaries';
import { PAGE_SIZE_LARGE } from '@/composables/glossaryTabs';
import { useDomainStore } from '@/stores/domain';
import { usePermissionStore } from '@/stores/permissions';
import type { Glossary } from '@/types/governance';

const { t } = useI18n();
const route = useRoute();
const router = useRouter();
const permissionStore = usePermissionStore();
const domainStore = useDomainStore();

const loading = ref(true);
const loadingMore = ref(false);
const glossaries = ref<Glossary[]>([]);
const after = ref<string | undefined>();
const createOpen = ref(false);
const resourceOps = ref<Record<string, boolean>>({});
const viewChecked = ref(false);
let scrollerObserver: IntersectionObserver | undefined;

const fqn = computed(() => (typeof route.params.fqn === 'string' ? route.params.fqn : ''));
/** Official isGlossaryActive: Fqn.split(glossaryFqn).length === 1, or no FQN. */
const isGlossaryActive = computed(() => (fqn.value ? splitFqn(fqn.value).length === 1 : true));
const canCreate = computed(() => permissionStore.isAdminUser || resourceOps.value.Create === true);
const canView = computed(
  () =>
    permissionStore.isAdminUser ||
    resourceOps.value.ViewBasic === true ||
    resourceOps.value.ViewAll === true,
);

const emptyFeatures = computed(() => [
  {
    key: 'create-glossary',
    title: t('label.create-a-glossary'),
    description: t('message.create-a-glossary-description'),
  },
  {
    key: 'add-terms',
    title: t('label.add-terms'),
    description: t('message.add-terms-description'),
  },
  {
    key: 'link-to-data',
    title: t('label.link-them-to-data'),
    description: t('message.link-them-to-data-description'),
  },
]);

async function checkPermission(): Promise<void> {
  try {
    resourceOps.value = await permissionStore.getResourcePermission('glossary');
  } catch {
    resourceOps.value = {};
  } finally {
    viewChecked.value = true;
  }
}

async function loadFirstPage(): Promise<void> {
  loading.value = true;
  try {
    const page = await listGlossaries({ limit: PAGE_SIZE_LARGE });
    glossaries.value = page.data;
    after.value = page.after;
  } catch {
    glossaries.value = [];
    after.value = undefined;
  } finally {
    loading.value = false;
  }
}

async function loadMore(): Promise<void> {
  if (!after.value || loadingMore.value || loading.value) {
    return;
  }
  loadingMore.value = true;
  try {
    const page = await listGlossaries({ limit: PAGE_SIZE_LARGE, after: after.value });
    glossaries.value = [...glossaries.value, ...page.data];
    after.value = page.after;
  } finally {
    loadingMore.value = false;
  }
}

function bindScroller(): void {
  scrollerObserver?.disconnect();
  const el = document.querySelector('[data-testid="glossary-left-panel-scroller"]');
  if (!el) {
    return;
  }
  scrollerObserver = new IntersectionObserver((entries) => {
    if (entries.some((entry) => entry.isIntersecting)) {
      void loadMore();
    }
  });
  scrollerObserver.observe(el);
}

function goToGlossary(targetFqn: string, replace = false): void {
  const dest = { name: 'glossary-official' as const, params: { fqn: targetFqn } };
  void (replace ? router.replace(dest) : router.push(dest));
}

function onCreated(newFqn: string): void {
  void loadFirstPage().then(() => {
    goToGlossary(newFqn);
  });
}

watch(
  () => domainStore.activeDomainId,
  () => {
    void loadFirstPage();
  },
);

watch(
  () => [loading.value, glossaries.value.length, fqn.value] as const,
  ([isLoading, count, currentFqn]) => {
    if (isLoading || currentFqn || count === 0) {
      return;
    }
    const first = glossaries.value[0]?.fullyQualifiedName || glossaries.value[0]?.name;
    if (first) {
      goToGlossary(first, true);
    }
  },
);

watch(
  () => [loading.value, glossaries.value.length] as const,
  async () => {
    await Promise.resolve();
    bindScroller();
  },
);

onMounted(() => {
  void checkPermission();
  void loadFirstPage();
});

onUnmounted(() => {
  scrollerObserver?.disconnect();
});
</script>

<template>
  <div class="glossary-page" data-testid="glossary-page">
    <div v-if="!viewChecked || (loading && !glossaries.length)" class="glossary-page__loading">
      <Spin data-testid="glossary-page-loading" :tip="t('shared.loading')" />
    </div>
    <div v-else-if="!canView" class="glossary-page__permission-host">
      <PermissionPlaceholder
        data-testid="permission-error-placeholder"
        :permission-value="t('label.view-entity', { entity: t('label.glossary') })"
      />
    </div>
    <div
      v-else-if="!fqn && !loading && !glossaries.length"
      class="content-height-with-resizable-panel glossary-page__empty-host"
    >
      <FeaturesPlaceholder
        test-id="glossary-empty-state"
        :title="t('message.build-your-business-dictionary')"
        :description="t('message.glossary-empty-description')"
        :features="emptyFeatures"
      >
        <template v-if="canCreate" #footer>
          <Button type="primary" data-testid="add-glossary" @click="createOpen = true">
            <template #icon><PlusOutlined /></template>
            {{ t('label.add-entity', { entity: t('label.glossary') }) }}
          </Button>
        </template>
      </FeaturesPlaceholder>
    </div>
    <div
      v-else-if="fqn && !isGlossaryActive"
      class="glossary-page__term"
      data-testid="glossary-term-host"
    >
      <OfficialFqnEntityView
        :fqn="fqn"
        official-kind="glossary-or-term"
        embedded
      />
    </div>
    <ResizablePanels
      v-else
      :first-panel="{
        minWidth: 280,
        flex: 0.13,
        className: 'content-resizable-panel-container',
        wrapInCard: true,
      }"
      :second-panel="{
        minWidth: 800,
        flex: 0.87,
        className: 'content-resizable-panel-container',
        wrapInCard: true,
      }"
      collapse-side="first"
      class-name="content-height-with-resizable-panel glossary-page__panels"
    >
      <template #first>
        <div class="glossary-page__panel-title">{{ t('label.glossary') }}</div>
        <GlossaryLeftPanel
          :glossaries="glossaries"
          :can-create="canCreate"
          :loading="loading || loadingMore"
          @add-glossary="createOpen = true"
        />
      </template>
      <template #second>
        <OfficialFqnEntityView
          v-if="fqn"
          :fqn="fqn"
          official-kind="glossary-or-term"
          embedded
        />
        <Spin v-else data-testid="glossary-page-loading" :tip="t('shared.loading')" />
      </template>
    </ResizablePanels>
    <GlossaryCreateDrawer v-model:open="createOpen" @created="onCreated" />
  </div>
</template>

<style scoped>
.glossary-page {
  height: 100%;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

/* Official .content-height-with-resizable-panel
   (resizable-panels-component.less): viewport minus shell chrome
   minus in-page offset. Scoped to this official host only. */
.content-height-with-resizable-panel,
:deep(.content-height-with-resizable-panel) {
  height: calc(
    100vh - var(--sm-header-height, 64px) - var(--content-panel-offset, 20px) -
      var(--page-alert-offset, 0px)
  );
  overflow-y: hidden;
}
.glossary-page__term {
  min-height: 0;
  height: calc(100vh - 176px - var(--sm-header-height, 64px));
  overflow: auto;
}
/* Official GlossaryPage wraps FeaturesPlaceholder / PermissionPlaceholder
   in a position:relative host so the absolute empty shell stays in the
   content pane and does not cover the app sider. */
.glossary-page__empty-host {
  position: relative;
  overflow: hidden;
  height: 100%;
  border-radius: 8px;
}
.glossary-page__permission-host {
  position: relative;
  width: 100%;
  height: 100%;
  min-height: 15rem;
  border-radius: 12px;
}
.glossary-page__loading {
  display: flex;
  justify-content: center;
  padding: 48px 0;
}
.glossary-page__panel-title {
  padding: 8px 8px 4px;
  color: var(--sm-text-primary);
  font-size: 14px;
  font-weight: 600;
}
.glossary-page__panels {
  height: 100%;
}
</style>
