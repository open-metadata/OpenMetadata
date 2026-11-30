<!--
  Official OntologyAiAssistant: glossary-scoped Studio AI surface with
  relationship, mapping, query, and (when the user can create a Draft)
  domain-draft tabs. Nothing is applied until a Draft is created.
-->
<script setup lang="ts">
import { computed, ref } from 'vue';
import { Alert, Typography } from 'ant-design-vue';
import { useI18n } from 'vue-i18n';
import type { OntologyGraphData } from '@/features/ontology/ontologyGraph';
import OntologyAiDomainPanel from './OntologyAiDomainPanel.vue';
import OntologyAiMappingPanel from './OntologyAiMappingPanel.vue';
import OntologyAiQueryPanel from './OntologyAiQueryPanel.vue';
import OntologyAiRelationshipPanel from './OntologyAiRelationshipPanel.vue';
import type { OntologyAiGlossary, OntologyAiRelationshipType } from './ontologyAiAssistant';

type AssistantTab = 'relationships' | 'mappings' | 'query' | 'domain';

const props = defineProps<{
  canCreateDraft: boolean;
  glossary?: OntologyAiGlossary;
  graphData: OntologyGraphData | null;
  relationshipTypes: OntologyAiRelationshipType[];
}>();

const emit = defineEmits<{
  openQuery: [query: string];
}>();

const { t } = useI18n();
const activeKey = ref<AssistantTab>('relationships');
const tabs = computed(() => {
  const items: { id: AssistantTab; labelKey: string }[] = [
    { id: 'relationships', labelKey: 'label.relationship-plural' },
    { id: 'mappings', labelKey: 'label.mapping-plural' },
    { id: 'query', labelKey: 'label.query' },
  ];
  if (props.canCreateDraft) {
    items.push({ id: 'domain', labelKey: 'label.domain-draft' });
  }
  return items;
});
</script>

<template>
  <div class="ontology-ai-assistant" data-testid="ontology-ai-assistant">
    <div class="ontology-ai-assistant__inner">
      <div class="ontology-ai-assistant__header">
        <div class="ontology-ai-assistant__mark" aria-hidden="true">AI</div>
        <div>
          <Typography.Title :level="3">{{ t('label.ontology-ai-assistant') }}</Typography.Title>
          <Typography.Paragraph type="secondary">
            {{ t('message.ontology-ai-description') }}
          </Typography.Paragraph>
        </div>
      </div>

      <template v-if="props.glossary">
        <div class="ontology-ai-assistant__tabs" role="tablist" :aria-label="t('label.ontology-ai-assistant')">
          <button
            v-for="tab in tabs"
            :key="tab.id"
            type="button"
            class="ontology-ai-assistant__tab"
            :class="{ 'is-active': activeKey === tab.id }"
            role="tab"
            :aria-selected="activeKey === tab.id"
            :data-testid="`ontology-ai-tab-${tab.id}`"
            @click="activeKey = tab.id"
          >
            {{ t(tab.labelKey) }}
          </button>
        </div>
        <div class="ontology-ai-assistant__panel">
          <OntologyAiRelationshipPanel
            v-if="activeKey === 'relationships'"
            :can-create-draft="props.canCreateDraft"
            :glossary="props.glossary"
            :graph-data="props.graphData"
            :relationship-types="props.relationshipTypes"
          />
          <OntologyAiMappingPanel
            v-else-if="activeKey === 'mappings'"
            :can-create-draft="props.canCreateDraft"
            :glossary="props.glossary"
            :graph-data="props.graphData"
          />
          <OntologyAiQueryPanel
            v-else-if="activeKey === 'query'"
            :glossary="props.glossary"
            @open-query="emit('openQuery', $event)"
          />
          <OntologyAiDomainPanel v-else-if="activeKey === 'domain' && props.canCreateDraft" :glossary="props.glossary" />
        </div>
      </template>
      <Alert v-else type="warning" :message="t('message.ontology-ai-select-glossary')" />
    </div>
  </div>
</template>

<style scoped>
.ontology-ai-assistant {
  height: 100%;
  min-width: 0;
  flex: 1;
  overflow: auto;
  padding: 24px;
  background: var(--sm-content-bg);
}
.ontology-ai-assistant__inner {
  display: flex;
  max-width: 1280px;
  margin: 0 auto;
  flex-direction: column;
  gap: 24px;
}
.ontology-ai-assistant__header {
  display: flex;
  align-items: flex-start;
  gap: 16px;
}
.ontology-ai-assistant__mark {
  display: grid;
  width: 44px;
  height: 44px;
  flex-shrink: 0;
  place-items: center;
  border-radius: 12px;
  background: var(--sm-color-primary);
  color: var(--sm-text-on-primary);
  font-size: 12px;
  font-weight: 600;
}
.ontology-ai-assistant__tabs {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.ontology-ai-assistant__tab {
  min-height: 32px;
  padding: 4px 12px;
  border: 1px solid var(--sm-border-color);
  border-radius: var(--sm-border-radius);
  background: var(--sm-bg-container);
  color: var(--sm-text-secondary);
  cursor: pointer;
}
.ontology-ai-assistant__tab.is-active {
  background: var(--sm-color-primary);
  border-color: var(--sm-color-primary);
  color: var(--sm-text-on-primary);
}
.ontology-ai-assistant__panel {
  padding-top: 8px;
}
</style>
