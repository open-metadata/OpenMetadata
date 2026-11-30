<!--
  Official OntologyAiQueryPanel: natural-language question, generate
  SPARQL, always show the query, then hand it to the console.
-->
<script setup lang="ts">
import { computed, ref } from 'vue';
import { Button, Card, Input, Typography, message } from 'ant-design-vue';
import { useI18n } from 'vue-i18n';
import { generateOntologySparql } from '@/api/ontologyEdit';
import { glossaryFqn, type OntologyAiGlossary } from './ontologyAiAssistant';

const props = defineProps<{
  glossary: OntologyAiGlossary;
}>();

const emit = defineEmits<{
  openQuery: [query: string];
}>();

const { t } = useI18n();
const question = ref('');
const result = ref<{ query: string; explanation?: string } | undefined>();
const isGenerating = ref(false);
const canGenerate = computed(() => question.value.trim().length > 0);

async function handleGenerate(): Promise<void> {
  isGenerating.value = true;
  try {
    const generated = await generateOntologySparql({
      glossaries: [glossaryFqn(props.glossary)],
      question: question.value.trim(),
    });
    result.value = generated;
  } catch {
    message.error(t('server.unexpected-error'));
  } finally {
    isGenerating.value = false;
  }
}
</script>

<template>
  <div class="ontology-ai-panel">
    <div>
      <Typography.Title :level="4">{{ t('label.natural-language-query') }}</Typography.Title>
      <Typography.Paragraph type="secondary">
        {{ t('message.ontology-ai-query-description') }}
      </Typography.Paragraph>
    </div>
    <label class="ontology-ai-field">
      <span>{{ t('label.question') }}</span>
      <Input.TextArea
        v-model:value="question"
        :rows="4"
        :placeholder="t('message.ontology-ai-question-placeholder')"
        :aria-label="t('label.question')"
      />
    </label>
    <div>
      <Button
        type="primary"
        data-testid="generate-ontology-sparql"
        :disabled="!canGenerate"
        :loading="isGenerating"
        @click="handleGenerate"
      >
        {{ t('label.generate-sparql') }}
      </Button>
    </div>
    <Card v-if="result" data-testid="ontology-ai-generated-query" size="small">
      <template #title>{{ t('label.generated-sparql') }}</template>
      <template v-if="result.explanation" #extra>
        <Typography.Text type="secondary">{{ result.explanation }}</Typography.Text>
      </template>
      <pre class="ontology-ai-query-text" data-testid="ontology-ai-query-text">{{ result.query }}</pre>
      <div class="ontology-ai-panel__footer">
        <Button @click="emit('openQuery', result.query)">{{ t('label.open-in-query-console') }}</Button>
      </div>
    </Card>
  </div>
</template>

<style scoped>
.ontology-ai-panel {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.ontology-ai-field {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.ontology-ai-query-text {
  margin: 0;
  max-height: 24rem;
  overflow: auto;
  padding: 12px;
  white-space: pre-wrap;
  background: var(--sm-content-bg);
  color: var(--sm-text-primary);
  border-radius: var(--sm-border-radius);
  font-size: 13px;
}
.ontology-ai-panel__footer {
  display: flex;
  justify-content: flex-end;
  margin-top: 12px;
}
</style>
