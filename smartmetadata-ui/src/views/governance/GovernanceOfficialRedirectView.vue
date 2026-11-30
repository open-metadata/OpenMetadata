<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Compatibility resolver for leftover product :id paths official no
 * longer has: `/governance/glossaries/:id`, `/governance/classifications/:id`,
 * `/governance/terms/:id`, `/governance/tags/:id`, and leftover
 * classification / tag version paths. Official go-forward is
 * `/glossary/:fqn`, `/tags/:fqn`, `/tag/:fqn`, and classification
 * versions at `/tags/:fqn/versions/:version`. Official TagPage has no
 * versions page, so leftover tag version paths replace onto `/tag/:fqn`.
 */
import { watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { useRoute, useRouter } from 'vue-router';
import { Spin } from 'ant-design-vue';
import {
  resolveLeftoverGovernanceLocation,
  resolveLeftoverGovernanceVersionLocation,
  type LeftoverGovernanceKind,
} from '@/views/governance/officialFqn';

const props = defineProps<{
  kind: LeftoverGovernanceKind;
  id?: string;
  version?: string;
}>();

const { t } = useI18n();
const route = useRoute();
const router = useRouter();

let generation = 0;

watch(
  () =>
    [
      props.kind,
      props.id ?? (typeof route.params.id === 'string' ? route.params.id : ''),
      props.version ?? (typeof route.params.version === 'string' ? route.params.version : ''),
    ] as const,
  async ([kind, id, version]) => {
    const current = ++generation;
    const target = version
      ? await resolveLeftoverGovernanceVersionLocation(kind, id, version)
      : await resolveLeftoverGovernanceLocation(kind, id);
    if (current !== generation) {
      return;
    }
    const currentRoute = router.currentRoute.value;
    if (
      currentRoute.name === target.name &&
      String(currentRoute.params.fqn ?? '') === String(target.params?.fqn ?? '') &&
      String(currentRoute.params.version ?? '') === String(target.params?.version ?? '')
    ) {
      return;
    }
    await router.replace(target);
  },
  { immediate: true },
);
</script>

<template>
  <div class="governance-official-redirect" data-testid="governance-official-redirect">
    <Spin data-testid="governance-official-redirect-loading" :tip="t('shared.loading')" />
  </div>
</template>

<style scoped>
.governance-official-redirect {
  display: flex;
  justify-content: center;
  padding: 48px 0;
}
</style>
