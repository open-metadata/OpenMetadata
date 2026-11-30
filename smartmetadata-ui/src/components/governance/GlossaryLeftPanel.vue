<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official GlossaryLeftPanel (pages/Glossary/GlossaryLeftPanel): add
 * glossary button (Create permission), DomainFilterChip, and a nav list
 * of glossaries. Selection uses the first FQN segment so a term URL
 * (`/glossary/Business.Customer`) still highlights the parent glossary.
 */
import { computed, nextTick, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { useRoute, useRouter } from 'vue-router';
import { Button } from 'ant-design-vue';
import { PlusOutlined } from '@ant-design/icons-vue';
import DomainFilterChip from '@/components/ingestion/DomainFilterChip.vue';
import SmIcon from '@/components/shared/SmIcon.vue';
import { entityLabel } from '@/features/crud/paging';
import type { Glossary } from '@/types/governance';
import { selectedGlossaryKey } from '@/composables/glossaryTabs';

const props = defineProps<{
  glossaries: Glossary[];
  canCreate?: boolean;
  loading?: boolean;
}>();

const emit = defineEmits<{ addGlossary: [] }>();

const { t } = useI18n();
const route = useRoute();
const router = useRouter();

const fqn = computed(() => (typeof route.params.fqn === 'string' ? route.params.fqn : ''));
const selectedKey = computed(() => selectedGlossaryKey(fqn.value, props.glossaries));

function hrefFor(item: Glossary): string {
  const key = item.fullyQualifiedName || item.name;
  return `/glossary/${encodeURIComponent(key)}`;
}

function onSelect(item: Glossary): void {
  const key = item.fullyQualifiedName || item.name;
  if (!key || key === selectedKey.value) {
    return;
  }
  void router.push({ name: 'glossary-official', params: { fqn: key } });
}

watch(selectedKey, async () => {
  await nextTick();
  const active = document.querySelector<HTMLElement>('[data-testid="glossary-left-panel"] [aria-current="page"]');
  active?.scrollIntoView({ block: 'nearest' });
});
</script>

<template>
  <div class="glossary-left-panel" data-testid="glossary-left-panel" data-tour-step="glossary">
    <div v-if="canCreate" class="glossary-left-panel__add">
      <Button
        block
        data-testid="add-glossary"
        @click="emit('addGlossary')"
      >
        <template #icon><PlusOutlined /></template>
        {{ t('label.add-entity', { entity: t('label.glossary') }) }}
      </Button>
    </div>
    <DomainFilterChip class="glossary-left-panel__domain" />
    <nav :aria-label="t('nav.glossaries')">
      <ul class="glossary-left-panel__list" data-testid="glossary-left-panel-list">
        <li v-for="item in glossaries" :key="item.id || item.fullyQualifiedName">
          <a
            :href="hrefFor(item)"
            class="glossary-left-panel__item"
            :class="{ 'glossary-left-panel__item--active': (item.fullyQualifiedName || item.name) === selectedKey }"
            :aria-current="(item.fullyQualifiedName || item.name) === selectedKey ? 'page' : undefined"
            :data-testid="`glossary-row-${item.id || item.name}`"
            @click.prevent="onSelect(item)"
          >
            <SmIcon icon-key="action-book" />
            <span class="glossary-left-panel__label">{{ entityLabel(item) }}</span>
          </a>
        </li>
      </ul>
    </nav>
    <div data-testid="glossary-left-panel-scroller" class="glossary-left-panel__scroller" />
  </div>
</template>

<style scoped>
.glossary-left-panel {
  display: flex;
  flex-direction: column;
  gap: 16px;
  height: 100%;
}
.glossary-left-panel__add,
.glossary-left-panel__domain {
  padding: 0 4px;
}
.glossary-left-panel__list {
  list-style: none;
  margin: 0;
  padding: 0 4px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.glossary-left-panel__item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  border-radius: var(--sm-border-radius);
  color: var(--sm-text-primary);
  text-decoration: none;
}
.glossary-left-panel__item:hover,
.glossary-left-panel__item--active {
  background: var(--sm-color-primary-bg);
  box-shadow: inset 3px 0 0 var(--sm-color-primary);
  color: var(--sm-color-primary);
}
.glossary-left-panel__label {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.glossary-left-panel__scroller {
  width: 100%;
  height: 1px;
}
</style>
