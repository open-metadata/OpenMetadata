<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official go-forward FQN routes share a page between list-style ids and
 * names. Product detail views still take an entity id, so this wrapper
 * resolves official `/glossary/:fqn`, `/tags/:fqn`, and `/tag/:fqn`
 * (plus tab/action segments, which are accepted and preserved) and
 * renders the existing real pages. It is not a stub.
 */
import { computed, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { useRoute } from 'vue-router';
import { Button, Result, Spin } from 'ant-design-vue';
import ClassificationDetailView from '@/views/governance/ClassificationDetailView.vue';
import GlossaryDetailView from '@/views/governance/GlossaryDetailView.vue';
import GlossaryTermDetailView from '@/views/governance/GlossaryTermDetailView.vue';
import TagDetailView from '@/views/governance/TagDetailView.vue';
import {
  resolveOfficialFqn,
  type OfficialFqnKind,
  type ResolvedOfficialFqn,
} from '@/views/governance/officialFqn';

const props = defineProps<{
  fqn: string;
  officialKind?: OfficialFqnKind;
  embedded?: boolean;
}>();

const { t } = useI18n();
const route = useRoute();

const kind = computed<OfficialFqnKind>(() => {
  const fromMeta = route.meta.officialFqnKind;
  if (
    fromMeta === 'glossary-or-term' ||
    fromMeta === 'classification' ||
    fromMeta === 'tag'
  ) {
    return fromMeta;
  }
  return props.officialKind ?? 'glossary-or-term';
});

const loading = ref(true);
const errorMessage = ref<string | null>(null);
const resolved = ref<ResolvedOfficialFqn | null>(null);

async function load(): Promise<void> {
  loading.value = true;
  errorMessage.value = null;
  resolved.value = null;
  try {
    resolved.value = await resolveOfficialFqn(kind.value, props.fqn);
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : t('shared.loading');
  } finally {
    loading.value = false;
  }
}

watch(
  () => [kind.value, props.fqn],
  () => {
    void load();
  },
  { immediate: true },
);
</script>

<template>
  <div data-testid="official-fqn-entity">
    <div v-if="loading" class="official-fqn-entity__loading">
      <Spin data-testid="official-fqn-entity-loading" :tip="t('shared.loading')" />
    </div>
    <Result
      v-else-if="errorMessage || !resolved"
      data-testid="official-fqn-entity-error"
      status="404"
      :title="errorMessage || t('errors.notFound')"
    >
      <template #extra>
        <Button data-testid="official-fqn-entity-retry" @click="load()">
          {{ t('shared.retry') }}
        </Button>
      </template>
    </Result>
    <GlossaryDetailView v-else-if="resolved.kind === 'glossary'" :id="resolved.id" :embedded="embedded" />
    <GlossaryTermDetailView v-else-if="resolved.kind === 'term'" :id="resolved.id" :embedded="embedded" />
    <ClassificationDetailView v-else-if="resolved.kind === 'classification'" :id="resolved.id" />
    <TagDetailView v-else-if="resolved.kind === 'tag'" :id="resolved.id" />
  </div>
</template>

<style scoped>
.official-fqn-entity__loading {
  display: flex;
  justify-content: center;
  padding: 48px 0;
}
</style>
