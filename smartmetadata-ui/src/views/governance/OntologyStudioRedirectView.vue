<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Leftover `/govern/ontology/studio` is not an official route.
 * Official Ontology Studio is a single shell at `/governance/ontology`
 * with internal modes. This resolver replace-navigates there, keeps
 * `?ontology=`, and requests edit mode via history state so a second
 * IA is not kept. Official does not put mode in the URL.
 */
import { watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { useRoute, useRouter } from 'vue-router';
import { Spin } from 'ant-design-vue';

const { t } = useI18n();
const route = useRoute();
const router = useRouter();

watch(
  () => [route.query.ontology, route.query.draft] as const,
  async () => {
    const query: Record<string, string> = {};
    if (typeof route.query.ontology === 'string' && route.query.ontology) {
      query.ontology = route.query.ontology;
    }
    if (typeof route.query.draft === 'string' && route.query.draft) {
      query.draft = route.query.draft;
    }
    await router.replace({
      name: 'ontology-explorer',
      query,
      state: { ontologyStudioMode: query.draft ? 'review' : 'edit' },
    });
  },
  { immediate: true },
);
</script>

<template>
  <div class="ontology-studio-redirect" data-testid="ontology-studio-redirect">
    <Spin data-testid="ontology-studio-redirect-loading" :tip="t('shared.loading')" />
  </div>
</template>

<style scoped>
.ontology-studio-redirect {
  display: flex;
  justify-content: center;
  padding: 48px 0;
}
</style>
