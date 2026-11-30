<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official OntologyReleaseReviewers: approval rule, reviewer tags, assignees,
 * and the official User/Team search picker (`useUserTeamOptions` on official
 * USER `isBot=false` and TEAM `teamType=Group` search). Settings still write
 * through the official publication settings patch. Product `UserTeamPicker` is
 * a documented deviation and is not used here.
 */
import { computed, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { TeamOutlined } from '@ant-design/icons-vue';
import { Alert, Avatar, Button, Radio, Tag, Typography } from 'ant-design-vue';
import { AVATAR_SIZE_PX } from '@/components/shared/profilePictureUtils';
import type { EntityRef } from '@/types/api';
import { OntologyApprovalRule } from '@/types/ontologyPublication';
import type { ReviewSettings, SettingsOutcome } from './useOntologyPublication.types';
import type { ReleasePanelView } from './OntologyReleasePanel.types';
import { getEntityName } from './ontologyPublication';
import { useUserTeamOptions } from './useUserTeamOptions';
import { availableReviewerOptions, reviewerHasTeam } from './OntologyReleaseReviewers.utils';

type ReadyReviewerModel = Extract<ReleasePanelView, { kind: 'ready' }>['value'];

const props = defineProps<{
  settings: ReviewSettings;
  canEdit: boolean;
  assignees?: { assignee?: EntityRef; status?: string }[];
  excludedIds?: string[];
  excludedNames?: string[];
  lock?: ReadyReviewerModel['lock'];
  onChange?: (settings: ReviewSettings) => Promise<SettingsOutcome | void>;
  onRefresh?: () => Promise<void> | void;
}>();

const { t } = useI18n();
const search = useUserTeamOptions('ontology-reviewers');
const searchText = ref('');
const saving = ref(false);
const outcome = ref<SettingsOutcome>();
const focused = ref(false);

const reviewers = computed(() => props.settings.reviewers ?? []);
const rule = computed(() => props.settings.approvalRule ?? OntologyApprovalRule.AnyReviewer);
const hasTeam = computed(() => reviewerHasTeam(reviewers.value));
const editable = computed(() => props.canEdit && !saving.value);
const options = computed(() =>
  saving.value
    ? []
    : availableReviewerOptions(search.options, {
        reviewers: reviewers.value,
        excludedIds: props.excludedIds ?? [],
        excludedNames: props.excludedNames ?? [],
      }),
);
const searchUnavailable = computed(() =>
  [search.isFetching, search.isPlaceholderData, search.error].some(Boolean),
);

const lockHint = computed(() => {
  const lock = props.lock;
  if (!lock) {
    return undefined;
  }
  if (lock.kind !== 'ready') {
    return t('message.ontology-review-lock-unavailable');
  }
  if (!lock.value.inReview) {
    return undefined;
  }
  return t('message.ontology-review-settings-locked', {
    version:
      lock.value.inReview.semanticVersion ??
      t('label.ontology-release-revision', {
        revision: lock.value.inReview.releaseRevision,
      }),
  });
});

const searchEmptyState = computed(() => {
  if (search.error) {
    return t('message.ontology-reviewer-search-unavailable');
  }
  return t(searchUnavailable.value ? 'label.loading' : 'label.no-data-found');
});

watch(
  () => props.canEdit,
  (canEdit) => {
    if (!canEdit) {
      searchText.value = '';
      search.onSearchChange('');
      outcome.value = undefined;
      saving.value = false;
    }
  },
);

async function save(next: ReviewSettings): Promise<void> {
  if (!editable.value || !props.onChange) {
    return;
  }
  saving.value = true;
  outcome.value = undefined;
  try {
    const result = await props.onChange(next);
    if (result) {
      outcome.value = result;
    }
  } finally {
    saving.value = false;
  }
}

function onInput(event: Event): void {
  const value = (event.target as HTMLInputElement).value;
  searchText.value = value;
  search.onSearchChange(value);
}

function onFocus(): void {
  focused.value = true;
  search.onFocus();
}

async function pick(optionId: string): Promise<void> {
  if (!editable.value || searchUnavailable.value) {
    return;
  }
  const selected = options.value.find((option) => option.id === optionId);
  if (!selected) {
    return;
  }
  await save({
    approvalRule: rule.value,
    reviewers: [...reviewers.value, selected.value],
  });
  searchText.value = '';
  search.onSearchChange('');
}

function removeReviewer(id: string | undefined): void {
  if (!id) {
    return;
  }
  void save({
    approvalRule: rule.value,
    reviewers: reviewers.value.filter((item) => item.id !== id),
  });
}

function onRuleChange(event: { target: { value: string } }): void {
  void save({
    approvalRule: event.target.value as ReviewSettings['approvalRule'],
    reviewers: reviewers.value,
  });
}

const showOptions = computed(
  () =>
    focused.value &&
    !saving.value &&
    !hasTeam.value &&
    (searchText.value !== '' || search.isFetching || options.value.length > 0 || Boolean(search.error)),
);
</script>

<template>
  <section data-testid="ontology-release-reviewers" class="reviewers">
    <Typography.Title :level="5">{{ t('label.reviewers') }}</Typography.Title>
    <div v-if="reviewers.length" class="reviewer-tags">
      <Tag
        v-for="reviewer in reviewers"
        :key="reviewer.id"
        :closable="editable"
        :data-testid="`ontology-reviewer-tag-${reviewer.id}`"
        @close="removeReviewer(reviewer.id)"
      >
        {{ getEntityName(reviewer) }}
      </Tag>
    </div>
    <p v-else>{{ t('message.ontology-no-reviewers') }}</p>

    <label class="add-label">{{ t('label.add-reviewer') }}</label>
    <input
      data-testid="ontology-reviewer-search"
      :value="searchText"
      :disabled="(!editable && !saving) || hasTeam"
      :readonly="saving"
      :placeholder="t('label.add-reviewer')"
      :title="lockHint"
      @focus="onFocus"
      @input="onInput"
    />
    <Typography.Text v-if="hasTeam" type="secondary">{{ t('message.ontology-one-team-reviewer') }}</Typography.Text>
    <Typography.Text v-else-if="lockHint" type="secondary">{{ lockHint }}</Typography.Text>
    <ul
      v-if="showOptions"
      data-testid="ontology-reviewer-options"
      class="options"
    >
      <li v-if="!options.length" class="empty">{{ searchEmptyState }}</li>
      <li v-for="item in options" :key="item.id">
        <button
          type="button"
          :data-testid="`ontology-reviewer-option-${item.id}`"
          :disabled="searchUnavailable"
          @click="pick(item.id)"
        >
          <Avatar
            v-if="item.value.type === 'team'"
            class="option-avatar option-avatar--team"
            :size="AVATAR_SIZE_PX.xs"
            :data-testid="`ontology-reviewer-option-avatar-${item.id}`"
          >
            <template #icon><TeamOutlined /></template>
          </Avatar>
          <Avatar
            v-else
            class="option-avatar"
            :size="AVATAR_SIZE_PX.xs"
            :src="item.avatarSrc"
            :style="{
              color: item.avatarColor,
              backgroundColor: item.avatarBackgroundColor,
            }"
            :data-testid="`ontology-reviewer-option-avatar-${item.id}`"
          >
            {{ item.initials }}
          </Avatar>
          <span class="option-copy">
            <span>{{ item.label }}</span>
            <Typography.Text v-if="item.supportingText" type="secondary">{{ item.supportingText }}</Typography.Text>
          </span>
        </button>
      </li>
    </ul>
    <Typography.Text v-if="search.isFetching" role="status">{{ t('label.loading') }}</Typography.Text>
    <Alert v-if="search.error" type="error" show-icon>
      <template #message>
        {{ t('message.ontology-reviewer-search-unavailable') }}
        <Button size="small" data-testid="ontology-reviewer-search-retry" @click="search.refetch">
          {{ t('label.retry') }}
        </Button>
      </template>
    </Alert>
    <Button
      v-if="lock && lock.kind !== 'ready'"
      size="small"
      data-testid="ontology-review-lock-retry"
      @click="onRefresh"
    >
      {{ t('label.retry') }}
    </Button>

    <label class="add-label">{{ t('label.approval-rule') }}</label>
    <Radio.Group :value="rule" :disabled="!editable" @change="onRuleChange">
      <Radio value="AnyReviewer">{{ t('label.any-one') }}</Radio>
      <Radio value="AllReviewers">{{ t('label.all') }}</Radio>
    </Radio.Group>
    <Typography.Text v-if="hasTeam" type="secondary">{{ t('message.ontology-one-team-reviewer') }}</Typography.Text>

    <ul v-if="assignees && assignees.length" data-testid="ontology-reviewer-assignees">
      <li v-for="entry in assignees" :key="entry.assignee?.id ?? entry.assignee?.name">
        {{ getEntityName(entry.assignee ?? { name: '' }) }}
        <span v-if="entry.status">{{ t(`label.${String(entry.status).toLowerCase()}`) }}</span>
      </li>
    </ul>

    <Alert v-if="outcome?.kind === 'conflict'" type="warning" show-icon>
      {{ t('message.ontology-review-settings-conflict') }}
    </Alert>
    <Alert v-if="outcome?.kind === 'unavailable'" type="error" show-icon>
      <template #message>
        {{ t('message.ontology-review-settings-unavailable') }}
        <Button size="small" data-testid="ontology-review-settings-retry" @click="onRefresh">
          {{ t('label.retry') }}
        </Button>
      </template>
    </Alert>
  </section>
</template>

<style scoped>
.reviewers {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.reviewer-tags,
.options {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
}
.options {
  flex-direction: column;
}
.options button {
  display: flex;
  flex-direction: row;
  align-items: center;
  gap: 8px;
  background: transparent;
  border: 0;
  padding: 0;
  cursor: pointer;
  color: inherit;
  text-align: left;
}
.option-copy {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
}
.option-avatar--team {
  background-color: transparent;
  color: var(--sm-text-secondary);
}
.empty { margin: 0; }
.add-label {
  font-weight: 600;
}
</style>
