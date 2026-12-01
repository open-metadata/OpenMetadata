<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official TagsPage: one page for `/tags` and `/tags/:fqn`.
 * Left panel is official tags-left-panel inside ResizableLeftPanels
 * (collapse the left side, minWidth 280, flex 0.13). An empty
 * installation shows FeaturesPlaceholder onboarding and the add
 * classification drawer. A URL with no FQN replace-navigates to the
 * first classification (TagsPage.tsx fetchClassifications(true)).
 * Official list fetch uses limit 1000 and does not paginate the left
 * panel. Missing FQNs stay a real 404 on the right, not a silent
 * first-item fallback.
 */
import { computed, onMounted, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { useRoute, useRouter } from 'vue-router';
import { Button, Spin } from 'ant-design-vue';
import { PlusOutlined } from '@ant-design/icons-vue';
import FeaturesPlaceholder from '@/components/shared/FeaturesPlaceholder.vue';
import PermissionPlaceholder from '@/components/shared/PermissionPlaceholder.vue';
import ResizablePanels from '@/components/shared/ResizablePanels.vue';
import ClassificationCreateDrawer from '@/components/governance/ClassificationCreateDrawer.vue';
import TagsLeftPanel from '@/components/governance/TagsLeftPanel.vue';
import OfficialFqnEntityView from '@/views/governance/OfficialFqnEntityView.vue';
import { listClassifications } from '@/api/classifications';
import { CLASSIFICATION_LIST_LIMIT, officialClassificationFqn } from '@/composables/classificationTabs';
import { useDomainStore } from '@/stores/domain';
import { usePermissionStore } from '@/stores/permissions';
import type { Classification } from '@/types/governance';

const { t } = useI18n();
const route = useRoute();
const router = useRouter();
const permissionStore = usePermissionStore();
const domainStore = useDomainStore();

const loading = ref(true);
const classifications = ref<Classification[]>([]);
const createOpen = ref(false);
const resourceOps = ref<Record<string, boolean>>({});
const viewChecked = ref(false);

const fqn = computed(() => (typeof route.params.fqn === 'string' ? route.params.fqn : ''));
const canCreate = computed(() => permissionStore.isAdminUser || resourceOps.value.Create === true);
const canView = computed(
  () =>
    permissionStore.isAdminUser ||
    resourceOps.value.ViewBasic === true ||
    resourceOps.value.ViewAll === true,
);

const emptyFeatures = computed(() => [
  {
    key: 'create',
    title: t('label.create-a-classification'),
    description: t('message.classification-create-description'),
  },
  {
    key: 'tags',
    title: t('label.add-tags-inside-it'),
    description: t('message.classification-add-tags-description'),
  },
  {
    key: 'assets',
    title: t('label.tag-your-assets'),
    description: t('message.classification-tag-assets-description'),
  },
]);

async function checkPermission(): Promise<void> {
  try {
    resourceOps.value = await permissionStore.getResourcePermission('classification');
  } catch {
    resourceOps.value = {};
  } finally {
    viewChecked.value = true;
  }
}

async function loadClassifications(): Promise<void> {
  loading.value = true;
  try {
    const page = await listClassifications({ limit: CLASSIFICATION_LIST_LIMIT });
    classifications.value = page.data;
  } catch {
    classifications.value = [];
  } finally {
    loading.value = false;
  }
}

function goToClassification(targetFqn: string, replace = false): void {
  const dest = { name: 'classification-official' as const, params: { fqn: targetFqn } };
  void (replace ? router.replace(dest) : router.push(dest));
}

function onCreated(newFqn: string): void {
  void loadClassifications().then(() => {
    goToClassification(newFqn);
  });
}

watch(
  () => domainStore.activeDomainId,
  () => {
    void loadClassifications();
  },
);

watch(
  () => [loading.value, classifications.value.length, fqn.value] as const,
  ([isLoading, count, currentFqn]) => {
    if (isLoading || currentFqn || count === 0) {
      return;
    }
    const first = classifications.value[0]?.fullyQualifiedName || classifications.value[0]?.name;
    if (first) {
      goToClassification(first, true);
    }
  },
);

onMounted(() => {
  void checkPermission();
  void loadClassifications();
});
</script>

<template>
  <div class="tags-page" data-testid="tags-page">
    <div v-if="!viewChecked || (loading && !classifications.length)" class="tags-page__loading">
      <Spin data-testid="tags-page-loading" :tip="t('shared.loading')" />
    </div>
    <div v-else-if="!canView" class="tags-page__permission-host">
      <PermissionPlaceholder
        data-testid="permission-error-placeholder"
        :permission-value="t('label.view-entity', { entity: t('label.classification-plural') })"
      />
    </div>
    <div
      v-else-if="!fqn && !loading && !classifications.length"
      class="content-height-with-resizable-panel tags-page__empty-host"
    >
      <FeaturesPlaceholder
        test-id="classification-empty-state"
        :title="t('message.classification-empty-state-title')"
        :description="t('message.classification-empty-state-description')"
        :features="emptyFeatures"
      >
        <template v-if="canCreate" #footer>
          <Button type="primary" data-testid="add-classification" @click="createOpen = true">
            <template #icon><PlusOutlined /></template>
            {{ t('label.new-classification') }}
          </Button>
        </template>
      </FeaturesPlaceholder>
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
      class-name="content-height-with-resizable-panel tags-page__panels"
    >
      <template #first>
        <div class="tags-page__panel-title">{{ t('label.classification-plural') }}</div>
        <TagsLeftPanel
          :classifications="classifications"
          :can-create="canCreate"
          :loading="loading"
          @add-classification="createOpen = true"
        />
      </template>
      <template #second>
        <OfficialFqnEntityView
          v-if="fqn"
          :fqn="officialClassificationFqn(fqn) || fqn"
          official-kind="classification"
          embedded
        />
        <Spin v-else data-testid="tags-page-loading" :tip="t('shared.loading')" />
      </template>
    </ResizablePanels>
    <ClassificationCreateDrawer v-model:open="createOpen" @created="onCreated" />
  </div>
</template>

<style scoped>
.tags-page {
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
/* Official TagsPage wraps FeaturesPlaceholder in a position:relative
   host so the absolute empty shell stays in the content pane. The same
   host is applied to the permission branch (official GlossaryPage
   shape), which also renders EmptyPlaceholder. */
.tags-page__empty-host {
  position: relative;
  overflow: hidden;
  height: 100%;
  border-radius: 10px;
}
.tags-page__permission-host {
  position: relative;
  width: 100%;
  height: 100%;
  min-height: 15rem;
  border-radius: 12px;
}
.tags-page__loading {
  display: flex;
  justify-content: center;
  padding: 48px 0;
}
.tags-page__panel-title {
  padding: 8px 8px 4px;
  color: var(--sm-text-primary);
  font-size: 14px;
  font-weight: 600;
}
.tags-page__panels {
  height: 100%;
}
</style>
