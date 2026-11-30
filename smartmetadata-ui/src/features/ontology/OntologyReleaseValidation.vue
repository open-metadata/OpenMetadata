<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Typography } from 'ant-design-vue';
import { getOntologyReleaseValidation } from '@/api/ontologyEdit';
import type { OntologyReleaseValidation } from '@/types/ontologyPublication';
import { getEntityName } from './ontologyPublication';

const props = defineProps<{ releaseId?: string }>();
const { t } = useI18n();
const report = ref<OntologyReleaseValidation>();
const isLoading = ref(false);
const isError = ref(false);

async function load(): Promise<void> {
  if (!props.releaseId) {
    report.value = undefined;
    return;
  }
  isLoading.value = true;
  isError.value = false;
  try {
    report.value = await getOntologyReleaseValidation(props.releaseId);
  } catch {
    isError.value = true;
    report.value = undefined;
  } finally {
    isLoading.value = false;
  }
}

watch(() => props.releaseId, () => { void load(); });
onMounted(() => { void load(); });

const shacl = computed(() => report.value?.shacl);
const structure = computed(() => report.value?.structure);
</script>

<template>
  <section data-testid="ontology-release-validation" class="validation">
    <Typography.Title :level="5">{{ t('label.validation') }}</Typography.Title>
    <div v-if="isLoading">{{ t('label.loading') }}</div>
    <div v-else-if="isError">
      {{ t('message.ontology-validation-unavailable') }}
      <Button size="small" @click="load">{{ t('label.retry') }}</Button>
    </div>
    <template v-else-if="report">
      <div>
        {{ t('label.shacl-validation') }}
        <span data-testid="ontology-shacl-counts">
          {{ t('label.violation-plural') }}: {{ shacl?.violationCount ?? 0 }},
          {{ t('label.warning-plural') }}: {{ shacl?.warningCount ?? 0 }}
        </span>
      </div>
      <div>
        {{ t('label.structural-validation') }}:
        {{ structure?.valid === false ? t('message.ontology-structure-violations') : t('label.none') }}
      </div>
      <div>{{ t('label.logical-consistency') }}: {{ report.logicalCheck ?? t('label.not-checked') }}</div>
      <div v-if="!report.deprecationImpacts.length">{{ t('message.ontology-no-deprecation-impact') }}</div>
      <ul v-else>
        <li v-for="impact in report.deprecationImpacts" :key="impact.definition?.id">
          <span :data-testid="'ontology-impact-count-' + (impact.definition?.id ?? '')">
            {{ impact.definition ? getEntityName(impact.definition) : '' }}
            {{ t('label.bound-assets') }}: {{ impact.boundAssetCount ?? impact.boundAssets.length }}
          </span>
        </li>
      </ul>
    </template>
  </section>
</template>
