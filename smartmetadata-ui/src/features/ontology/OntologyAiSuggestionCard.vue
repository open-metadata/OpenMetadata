<!--
  Official OntologyAiSuggestionCard: confidence, rationale, dismiss,
  and add-to-draft (hidden when the user cannot create a Draft).
-->
<script setup lang="ts">
import { Button, Card, Typography } from 'ant-design-vue';
import { useI18n } from 'vue-i18n';

const props = defineProps<{
  canAccept: boolean;
  confidence: number;
  isAccepting: boolean;
  rationale: string;
  subtitle: string;
  testId: string;
  title: string;
}>();

const emit = defineEmits<{
  accept: [];
  dismiss: [];
}>();

const { t } = useI18n();
</script>

<template>
  <Card size="small" :data-testid="props.testId">
    <div class="ontology-ai-suggestion">
      <div class="ontology-ai-suggestion__header">
        <div class="ontology-ai-suggestion__copy">
          <Typography.Text strong>{{ props.title }}</Typography.Text>
          <Typography.Text type="secondary" class="ontology-ai-suggestion__subtitle">
            {{ props.subtitle }}
          </Typography.Text>
        </div>
        <span class="ontology-ai-suggestion__confidence">
          {{ t('label.confidence') }}: {{ Math.round(props.confidence * 100) }}%
        </span>
      </div>
      <div>
        <Typography.Text type="secondary">{{ t('label.rationale') }}</Typography.Text>
        <Typography.Paragraph class="ontology-ai-suggestion__rationale">
          {{ props.rationale }}
        </Typography.Paragraph>
      </div>
      <div class="ontology-ai-suggestion__actions">
        <Button type="text" @click="emit('dismiss')">{{ t('label.dismiss') }}</Button>
        <Button
          v-if="props.canAccept"
          type="primary"
          :loading="props.isAccepting"
          @click="emit('accept')"
        >
          {{ t('label.add-to-draft') }}
        </Button>
      </div>
    </div>
  </Card>
</template>

<style scoped>
.ontology-ai-suggestion {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.ontology-ai-suggestion__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}
.ontology-ai-suggestion__copy {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 2px;
}
.ontology-ai-suggestion__subtitle {
  word-break: break-all;
}
.ontology-ai-suggestion__confidence {
  flex-shrink: 0;
  color: var(--sm-color-primary);
  font-size: 12px;
}
.ontology-ai-suggestion__rationale {
  margin: 4px 0 0;
}
.ontology-ai-suggestion__actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
}
</style>
