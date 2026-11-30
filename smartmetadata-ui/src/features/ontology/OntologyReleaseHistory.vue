<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { useI18n } from 'vue-i18n';
import { Button, Typography } from 'ant-design-vue';
import type { OntologyRelease } from '@/types/ontology';
import { getEntityName } from './ontologyPublication';
import { releaseChangeCount } from './OntologyReleasePanel.utils';

const props = defineProps<{
  releases: OntologyRelease[];
  selectedId?: string;
  activeReleaseId?: string;
  isLoading?: boolean;
  isError?: boolean;
  hasMore?: boolean;
  loadingMore?: boolean;
}>();
const emit = defineEmits<{ select: [id: string]; retry: []; loadMore: [] }>();
const { t } = useI18n();
</script>

<template>
  <section data-testid="ontology-release-history" class="history">
    <div v-if="isLoading">{{ t('label.loading') }}</div>
    <div v-else-if="isError">
      {{ t('message.ontology-review-unavailable') }}
      <Button size="small" @click="emit('retry')">{{ t('label.retry') }}</Button>
    </div>
    <p v-else-if="!releases.length">{{ t('message.no-data-available') }}</p>
    <ul v-else>
      <li v-for="release in releases" :key="release.id">
        <button
          type="button"
          :data-testid="`ontology-release-select-${release.id}`"
          :class="{ 'is-active': selectedId === release.id }"
          @click="emit('select', release.id)"
        >
          {{ getEntityName(release) }}
          <span v-if="release.id === activeReleaseId">{{ t('label.active') }}</span>
          <span v-if="release.semanticVersion">{{ release.semanticVersion }}</span>
          <span
            v-if="releaseChangeCount(release) !== undefined"
            :data-testid="`ontology-release-count-${release.id}`"
          >
            {{ releaseChangeCount(release) }}
          </span>
        </button>
      </li>
    </ul>
    <Button
      v-if="hasMore"
      data-testid="ontology-release-load-more"
      size="small"
      :loading="loadingMore"
      @click="emit('loadMore')"
    >
      {{ t('label.load-more') }}
    </Button>
    <Typography.Text v-if="releases.length >= 40" type="secondary">
      {{ t('message.ontology-history-limit') }}
    </Typography.Text>
  </section>
</template>

<style scoped>
.history ul { list-style: none; padding: 0; margin: 0; }
.history button {
  width: 100%;
  text-align: left;
  border: 1px solid var(--sm-border-color);
  background: transparent;
  border-radius: 6px;
  padding: 6px 8px;
  margin-bottom: 6px;
  cursor: pointer;
}
.history button.is-active {
  border-color: var(--sm-color-primary);
}
</style>
