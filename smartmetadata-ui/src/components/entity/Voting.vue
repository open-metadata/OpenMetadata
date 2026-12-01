<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
  Official Voting (Entity/Voting/Voting.component.tsx): two StatItems
  for up/down votes. Vue + ant-design-vue; no CCL CSS.
-->
<script setup lang="ts">
import { computed, ref } from 'vue';
import { useI18n } from 'vue-i18n';
import { DislikeOutlined, LikeOutlined } from '@ant-design/icons-vue';
import type { EntityVotes } from '@/types/api';
import { getVoteStatus, type VoteType } from '@/api/votes';
import StatItem from '@/components/shared/StatItem.vue';

const props = defineProps<{
  votes?: EntityVotes;
  currentUserId?: string;
  disabled?: boolean;
}>();

const emit = defineEmits<{
  updateVote: [updatedVoteType: VoteType];
}>();

const { t } = useI18n();
const loading = ref<VoteType | null>(null);
const voteStatus = computed(() => getVoteStatus(props.currentUserId ?? '', props.votes));

async function handleVote(type: VoteType): Promise<void> {
  const updatedVoteType: VoteType = voteStatus.value === type ? 'unVoted' : type;
  loading.value = type;
  try {
    emit('updateVote', updatedVoteType);
  } finally {
    loading.value = null;
  }
}
</script>

<template>
  <span class="entity-voting" data-testid="entity-voting">
    <StatItem
      :icon="LikeOutlined"
      :count="votes?.upVotes ?? 0"
      :tooltip="t('label.up-vote')"
      test-id="up-vote-btn"
      count-test-id="up-vote-count"
      :loading="loading === 'votedUp'"
      :disabled="disabled"
      :is-active="voteStatus === 'votedUp'"
      @click="handleVote('votedUp')"
    />
    <StatItem
      :icon="DislikeOutlined"
      :count="votes?.downVotes ?? 0"
      :tooltip="t('label.down-vote')"
      test-id="down-vote-btn"
      count-test-id="down-vote-count"
      :loading="loading === 'votedDown'"
      :disabled="disabled"
      :is-active="voteStatus === 'votedDown'"
      @click="handleVote('votedDown')"
    />
  </span>
</template>

<style scoped>
.entity-voting {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
</style>
