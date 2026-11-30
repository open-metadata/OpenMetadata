<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<!-- Vue port of official OntologyReviewBanner.tsx. -->
<script setup lang="ts">
import { computed } from 'vue';
import { useI18n } from 'vue-i18n';
import { Alert, Button, Typography } from 'ant-design-vue';
import { entityLabel } from '@/features/crud/paging';

const props = defineProps<{
  review: {
    status?: string;
    callerCanVote?: boolean;
    requester?: { id?: string; name?: string; displayName?: string };
    assignees?: { status?: string; assignee?: { name?: string; displayName?: string } }[];
    ontology?: { name?: string; displayName?: string };
    task?: { id?: string };
    taskId?: string;
    release?: { id?: string };
  };
  release?: {
    semanticVersion?: string;
    changeCount?: number;
  };
  viewerName: string;
  viewerId?: string;
}>();
const emit = defineEmits<{ openTask: [taskId: string] }>();
const { t } = useI18n();

const isRequester = computed(() => props.review.requester?.id === props.viewerId);
const visible = computed(
  () =>
    (props.review.status === 'InReview' || props.review.status === 'inReview') &&
    (props.review.callerCanVote || isRequester.value),
);
const pending = computed(() =>
  (props.review.assignees ?? [])
    .filter((entry) => entry.status === 'Pending' || entry.status === 'pending')
    .map((entry) => entityLabel(entry.assignee ?? {}))
    .join(', '),
);
const taskId = computed(() => props.review.task?.id ?? props.review.taskId ?? '');
</script>

<template>
  <Alert
    v-if="visible"
    class="ontology-review-banner"
    data-testid="ontology-review-banner"
    :type="review.callerCanVote ? 'warning' : 'info'"
    show-icon
  >
    <template #message>
      {{
        t(
          review.callerCanVote
            ? 'message.ontology-review-waiting-for-you'
            : 'message.ontology-review-waiting-on',
          { name: viewerName, names: pending },
        )
      }}
    </template>
    <template #description>
      <div class="ontology-review-banner__row">
        <Typography.Text>
          {{ entityLabel(review.ontology ?? {}) }}
          · {{ release?.semanticVersion ?? t('label.unavailable') }}
          · {{ release?.changeCount ?? t('label.unavailable') }}
          {{ t('label.change-plural') }}
          · {{ entityLabel(review.requester ?? {}) }}
          · {{ taskId }}
        </Typography.Text>
        <Button size="small" @click="emit('openTask', taskId)">
          {{ t(review.callerCanVote ? 'label.review-now' : 'label.view-task') }}
        </Button>
      </div>
    </template>
  </Alert>
</template>

<style scoped>
.ontology-review-banner__row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
</style>
