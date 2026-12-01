<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { Select, Typography } from 'ant-design-vue';
import type { DefaultOptionType, SelectValue } from 'ant-design-vue/es/select';
import { useI18n } from 'vue-i18n';
import { listTeams } from '@/api/teams';
import { listUsers, searchUsers } from '@/api/users';
import type { EntityRef } from '@/types/api';

/**
 * R-11: the product has no UserTeamSelectableList component. This picker
 * follows the product's own OwnerCellEditor idiom — antd Select multiple
 * with `user:${name}` / `team:${name}` option values, users + teams loaded
 * on mount — plus remote user search (official's picker searches; a plain
 * first-100 list would silently drop users in a large org). Teams have no
 * search endpoint in the product API layer, so teams are client-side
 * filtered only. Values are EntityRefs ({id, type, name,
 * fullyQualifiedName, displayName}); the approval/collect forms reduce
 * them to the AssigneeCandidate payload on save.
 *
 * G-14 (W2-2): single-select mode (`single`) for the incident assignee
 * filter and the row assignee editor — official's filter and inline
 * Owner are both single-select (multiple: {user: false, team: false}).
 * `candidates` seeds options that must resolve even when the mounted
 * first-100 lists do not contain them (the incident assignee aggregate
 * is page-independent); they merge into the same option set, never
 * replace it.
 * ADR:2026-11-08-incident-assignee-aggregate-candidates
 */
const props = withDefaults(
  defineProps<{
    modelValue: EntityRef[];
    disabled?: boolean;
    testId?: string;
    single?: boolean;
    candidates?: EntityRef[];
    /**
     * Official FieldTypes.USER_TEAM_SELECT + userOnlyOptions (experts).
     * Default false keeps users+teams for owners and existing callers.
     */
    usersOnly?: boolean;
    placeholder?: string;
  }>(),
  { disabled: false, testId: 'user-team-picker', single: false, candidates: undefined, usersOnly: false, placeholder: undefined },
);
const emit = defineEmits<{ 'update:modelValue': [value: EntityRef[]] }>();

const { t } = useI18n();

interface PickerOption {
  value: string;
  label: string;
  ref: EntityRef;
}

const options = ref<PickerOption[]>([]);
const loadFailed = ref(false);
const refByValue = new Map<string, EntityRef>();

function upsertOption(ref: EntityRef): void {
  if (!ref.name || !ref.type) {
    return;
  }
  const value = `${ref.type}:${ref.name}`;
  if (refByValue.has(value)) {
    return;
  }
  refByValue.set(value, ref);
  options.value = [
    ...options.value,
    { value, label: ref.displayName ?? ref.name, ref },
  ];
}

// Pre-saved candidates must resolve even before the first list loads.
for (const ref of props.modelValue) {
  upsertOption(ref);
}
for (const ref of props.candidates ?? []) {
  upsertOption(ref);
}

const selected = ref<string[]>(
  props.modelValue
    .filter((ref) => ref.name && ref.type)
    .map((ref) => `${ref.type}:${ref.name}`),
);

/** Single-select mode carries one value; multiple mode carries the array. */
const selectedSingle = computed<string | undefined>(() => selected.value[0]);

// Candidates arriving after mount (the incident aggregate resolves
// asynchronously) join the same option set.
watch(
  () => props.candidates,
  (candidates) => {
    for (const ref of candidates ?? []) {
      upsertOption(ref);
    }
  },
);

// The parent drives the value (the incident filter mirrors the URL),
// so an external reset — clear-all, back/forward — must re-sync the
// selection instead of leaving the last picked value on screen.
watch(
  () => props.modelValue,
  (refs) => {
    for (const ref of refs) {
      upsertOption(ref);
    }
    selected.value = refs
      .filter((ref) => ref.name && ref.type)
      .map((ref) => `${ref.type}:${ref.name}`);
  },
);

function filterOption(input: string, option?: DefaultOptionType): boolean {
  const haystack = `${String(option?.label ?? '')} ${String(option?.value ?? '')}`.toLowerCase();
  return haystack.includes(input.toLowerCase());
}

/**
 * antd Select emits SelectValue (RawValue | LabeledValue, single or array);
 * this multiple select only ever carries plain string values, so normalise
 * to string[] here and keep the rest of the handler in string terms.
 */
function onSelectChange(values: SelectValue): void {
  const selectedValues = (
    values === undefined ? [] : Array.isArray(values) ? values : [values]
  ).map((value) =>
    typeof value === 'object' && value !== null
      ? String(value.value)
      : String(value),
  );
  selected.value = selectedValues;
  emit(
    'update:modelValue',
    selectedValues.flatMap((value) => {
      const ref = refByValue.get(value);
      return ref ? [ref] : [];
    }),
  );
}

let searchTimer: ReturnType<typeof setTimeout> | undefined;
function onSearch(text: string): void {
  clearTimeout(searchTimer);
  searchTimer = setTimeout(() => {
    void searchUsers(text, 0, 25, 'isBot:false')
      .then((page) => {
        for (const user of page.data) {
          upsertOption({
            id: user.id,
            type: 'user',
            name: user.name,
            displayName: user.displayName,
            fullyQualifiedName: user.name,
          });
        }
      })
      .catch(() => {
        // A failed remote search leaves the mounted options in place.
      });
  }, 300);
}

onMounted(async () => {
  try {
    const users = await listUsers({ limit: 100 });
    for (const user of users.data) {
      upsertOption({
        id: user.id,
        type: 'user',
        name: user.name,
        displayName: user.displayName,
        fullyQualifiedName: user.name,
      });
    }
    if (!props.usersOnly) {
      const teams = await listTeams({ limit: 100 });
      for (const team of teams.data) {
        upsertOption({
          id: team.id,
          type: 'team',
          name: team.name,
          displayName: team.displayName,
          fullyQualifiedName: team.name,
        });
      }
    }
  } catch {
    loadFailed.value = true;
  }
});
</script>

<template>
  <div>
    <Select
      :value="single ? selectedSingle : selected"
      :mode="single ? undefined : 'multiple'"
      show-search
      :disabled="disabled"
      :placeholder="placeholder || t('workflows.builder.selectUsersAndTeams')"
      :options="options"
      :data-testid="testId"
      style="width: 100%"
      :filter-option="filterOption"
      @change="onSelectChange"
      @search="onSearch"
    />
    <Typography.Text v-if="loadFailed" type="danger">
      {{ t('workflows.builder.userTeamLoadFailed') }}
    </Typography.Text>
  </div>
</template>
