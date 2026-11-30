<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official ClassificationVersionPage at TAG_VERSION
 * `/tags/:fqn/versions/:version`. Resolves the classification by FQN,
 * loads the version list and snapshot by id, and renders
 * ClassificationDetails in isVersionView next to EntityVersionTimeLine
 * (product ServiceVersionTimeline). Back and the header version button
 * exit to official `/tags/:fqn`. This is not a generic
 * GovernanceVersionView and not a per-tag version page.
 */
import { computed, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { useRouter } from 'vue-router';
import { message, Spin } from 'ant-design-vue';
import { getClassificationByName } from '@/api/classifications';
import { getGovernanceVersion, listGovernanceVersions } from '@/api/governanceVersions';
import { getClassificationVersionPath } from '@/catalog/versionPaths';
import ServiceVersionTimeline from '@/components/ingestion/ServiceVersionTimeline.vue';
import PermissionPlaceholder from '@/components/shared/PermissionPlaceholder.vue';
import PageLayout from '@/components/shared/PageLayout.vue';
import { getEntityName } from '@/components/shared/profilePictureUtils';
import { useEntityPermissions } from '@/composables/useEntityPermissions';
import type { Classification } from '@/types/governance';
import { getDecodedFqn } from '@/utils/fqnPaths';
import ClassificationDetailView from '@/views/governance/ClassificationDetailView.vue';

const props = defineProps<{
  fqn: string;
  version: string;
}>();

const { t } = useI18n();
const router = useRouter();

const classificationName = computed(() => getDecodedFqn(props.fqn));

const {
  isLoading: isPermissionsLoading,
  error: permissionsError,
  hasViewAccess: viewVersionPermission,
} = useEntityPermissions('classification', classificationName, {
  enabled: () => Boolean(classificationName.value),
});

watch(permissionsError, (error) => {
  if (error) {
    message.error(error instanceof Error ? error.message : String(error));
  }
});

const classificationId = ref('');
const currentVersionData = ref<Classification | null>(null);
const versionList = ref<import('@/api/entities').EntityVersion[]>([]);
const isVersionsListLoading = ref(false);
const isVersionDataLoading = ref(true);

const isLoading = computed(
  () => isPermissionsLoading.value || (viewVersionPermission.value && isVersionsListLoading.value),
);

function asClassification(raw: Record<string, unknown>): Classification {
  return {
    id: typeof raw.id === 'string' ? raw.id : String(raw.id ?? ''),
    name: typeof raw.name === 'string' ? raw.name : '',
    displayName: typeof raw.displayName === 'string' ? raw.displayName : undefined,
    description: typeof raw.description === 'string' ? raw.description : undefined,
    fullyQualifiedName: typeof raw.fullyQualifiedName === 'string' ? raw.fullyQualifiedName : undefined,
    mutuallyExclusive: raw.mutuallyExclusive === true,
    disabled: raw.disabled === true,
    owners: Array.isArray(raw.owners) ? (raw.owners as Classification['owners']) : [],
    domains: Array.isArray(raw.domains) ? (raw.domains as Classification['domains']) : undefined,
    provider: typeof raw.provider === 'string' ? (raw.provider as Classification['provider']) : undefined,
    version: typeof raw.version === 'number' || typeof raw.version === 'string' ? raw.version : undefined,
  };
}

async function fetchVersionsList(): Promise<void> {
  isVersionsListLoading.value = true;
  try {
    const current = await getClassificationByName(classificationName.value);
    classificationId.value = current.id ?? '';
    versionList.value = classificationId.value
      ? await listGovernanceVersions('classification', classificationId.value)
      : [];
  } finally {
    isVersionsListLoading.value = false;
  }
}

async function fetchCurrentVersionData(id: string): Promise<void> {
  try {
    isVersionDataLoading.value = true;
    if (viewVersionPermission.value) {
      const raw = await getGovernanceVersion('classification', id, props.version);
      currentVersionData.value = asClassification(raw);
    }
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('asset.versionsFailed'));
  } finally {
    isVersionDataLoading.value = false;
  }
}

function versionHandler(newVersion = props.version): void {
  void router.push(getClassificationVersionPath(classificationName.value, String(newVersion)));
}

function backHandler(): void {
  void router.push({ name: 'classification-official', params: { fqn: classificationName.value } });
}

watch(
  [classificationName, viewVersionPermission],
  ([, allowed]) => {
    if (allowed) {
      void fetchVersionsList();
    }
  },
  { immediate: true },
);

watch(
  () => [props.version, classificationId.value] as const,
  ([, id]) => {
    if (id) {
      void fetchCurrentVersionData(id);
    }
  },
);

const pageTitle = computed(() =>
  t('label.entity-version-detail-plural', {
    entity: getEntityName(currentVersionData.value ?? {}) || t('label.classification'),
  }),
);

</script>

<template>
  <PageLayout class="version-page-container" :document-title="pageTitle">
    <Spin v-if="isLoading" data-testid="loader" />
    <PermissionPlaceholder
      v-else-if="!viewVersionPermission"
      data-testid="permission-error-placeholder"
      :permission-value="t('label.view-entity', { entity: t('label.classification-plural') })"
    />
    <div v-else class="classification-version-page">
      <div class="version-data" data-testid="version-data">
        <Spin v-if="isVersionDataLoading" data-testid="loader" />
        <ClassificationDetailView
          v-else-if="classificationId && currentVersionData"
          :id="classificationId"
          :is-version-view="true"
          :current-classification="currentVersionData"
        />
      </div>
      <ServiceVersionTimeline
        :versions="versionList"
        :current-version="version"
        entity-type="classification"
        @select="versionHandler"
        @close="backHandler"
      />
    </div>
  </PageLayout>
</template>

<style scoped>
.classification-version-page {
  display: flex;
  align-items: flex-start;
  gap: 16px;
  min-height: 100%;
}
.version-data {
  flex: 1 1 auto;
  min-width: 0;
}
</style>
