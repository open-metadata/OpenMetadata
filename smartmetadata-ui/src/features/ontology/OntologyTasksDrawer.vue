<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<!-- Vue port of official OntologyTasksDrawer chrome: header tasks
     action, official review banner, and the review-queue drawer.
     Uses official GET /v1/ontologies/reviews. -->
<script setup lang="ts">
import { computed, h, onMounted, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Drawer, List, Radio, Typography } from 'ant-design-vue';
import { getOntologyReleaseReviews } from '@/api/ontology';
import { getOntologyRelease } from '@/api/ontologyRelease';
import { useAuthStore } from '@/stores/auth';
import { entityLabel } from '@/features/crud/paging';
import OntologyReviewBanner from './OntologyReviewBanner.vue';

const props = defineProps<{ taskId?: string }>();
const emit = defineEmits<{ 'update:taskId': [id: string | undefined] }>();
const { t } = useI18n();
const authStore = useAuthStore();
const listOpen = ref(false);
const view = ref<'assigned' | 'created'>('assigned');
const loading = ref(false);
const reviews = ref<Array<Record<string, unknown>>>([]);
const bannerReview = ref<Record<string, unknown> | null>(null);
const bannerRelease = ref<Record<string, unknown> | null>(null);

const isOpen = computed(() => Boolean(props.taskId) || listOpen.value);
const viewerId = computed(() => authStore.user?.id as string | undefined);
const viewerName = computed(
  () => (authStore.user?.displayName || authStore.user?.name || '') as string,
);

async function loadBanner(): Promise<void> {
  try {
    const [pending, created] = await Promise.all([
      getOntologyReleaseReviews({ view: 'pending', limit: 1 }),
      getOntologyReleaseReviews({ view: 'created', limit: 1 }),
    ]);
    bannerReview.value = pending.data[0] ?? created.data[0] ?? null;
    const releaseId = (bannerReview.value?.release as { id?: string } | undefined)?.id;
    if (releaseId) {
      bannerRelease.value = (await getOntologyRelease(releaseId)) as unknown as Record<string, unknown>;
    } else {
      bannerRelease.value = null;
    }
  } catch {
    bannerReview.value = null;
    bannerRelease.value = null;
  }
}

async function loadQueue(): Promise<void> {
  if (!isOpen.value) {
    return;
  }
  loading.value = true;
  try {
    const page = await getOntologyReleaseReviews({ view: view.value, limit: 15 });
    reviews.value = page.data;
  } catch {
    reviews.value = [];
  } finally {
    loading.value = false;
  }
}

function openTask(id: string): void {
  emit('update:taskId', id);
  listOpen.value = true;
}

function closeDrawer(): void {
  listOpen.value = false;
  emit('update:taskId', undefined);
}

function openList(): void {
  listOpen.value = true;
}

onMounted(() => {
  void loadBanner();
});

defineExpose({
  openList,
  openTask,
  bannerReview,
  bannerRelease,
  viewerName,
  viewerId,
});

watch(isOpen, (open) => {
  if (open) {
    void loadQueue();
  }
});
watch(view, () => {
  if (isOpen.value) {
    void loadQueue();
  }
});
</script>

<template>
  <div class="ontology-tasks-drawer">
    <slot
      :open-list="openList"
      :banner-review="bannerReview"
      :banner-release="bannerRelease"
      :viewer-name="viewerName"
      :viewer-id="viewerId"
      :open-task="openTask"
    />
    <Drawer
      :open="isOpen"
      :title="t('label.task-plural')"
      :width="420"
      data-testid="ontology-tasks-drawer"
      @close="closeDrawer"
    >
      <Radio.Group v-model:value="view" style="margin-bottom: 16px">
        <Radio.Button value="assigned">{{ t('label.assigned-to-me') }}</Radio.Button>
        <Radio.Button value="created">{{ t('label.created-by-me') }}</Radio.Button>
      </Radio.Group>
      <List :loading="loading" :data-source="reviews" item-layout="horizontal">
        <template #renderItem="{ item }">
          <List.Item
            :data-testid="`ontology-task-${(item.task && item.task.id) || item.taskId || item.id}`"
            @click="openTask((item.task && item.task.id) || item.taskId || item.id)"
          >
            <Typography.Text>
              {{ entityLabel(item.ontology || item) }}
            </Typography.Text>
          </List.Item>
        </template>
      </List>
    </Drawer>
  </div>
</template>

<style scoped>
.ontology-tasks-drawer {
  display: flex;
  flex: 1 1 auto;
  min-height: 0;
  flex-direction: column;
}
</style>
