<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official useDomainCreateDrawer: shared 670px create drawer used by the
 * domain list page and the Data Marketplace overview widget add.
 * Cover image is a file (createEntityWithCoverImage); experts are a
 * user-only UserTeamPicker (FieldTypes.USER_TEAM_SELECT + userOnlyOptions).
 * Owners use the official user/team select, not a catalog subset.
 */
import { onMounted, reactive, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Drawer, Form, Input, Select, message } from 'ant-design-vue';
import { createDomain, listDomains, patchDomain } from '@/api/domains';
import UserTeamPicker from '@/components/governance/workflowBuilder/forms/UserTeamPicker.vue';
import { requiredField } from '@/features/crud/formRules';
import { entityLabel } from '@/features/crud/paging';
import CoverImageFileField from '@/features/marketplace/CoverImageFileField.vue';
import type { EntityRef } from '@/types/api';
import { DOMAIN_TYPES, type Domain } from '@/types/governance';
import {
  createEntityWithCoverImage,
  type CoverImageFileValue,
} from '@/utils/coverImageUpload';

const props = defineProps<{
  open: boolean;
}>();
const emit = defineEmits<{
  'update:open': [value: boolean];
  created: [];
}>();

const { t } = useI18n();
const creating = ref(false);
const domainOptions = ref<Domain[]>([]);
const form = reactive({
  name: '',
  displayName: '',
  description: '',
  domainType: 'Source-aligned',
  parent: undefined as string | undefined,
  iconURL: '',
  color: '',
  owners: [] as EntityRef[],
  experts: [] as EntityRef[],
  coverImage: undefined as CoverImageFileValue | undefined,
});

function resetForm(): void {
  form.name = '';
  form.displayName = '';
  form.description = '';
  form.domainType = 'Source-aligned';
  form.parent = undefined;
  form.iconURL = '';
  form.color = '';
  form.owners = [];
  form.experts = [];
  form.coverImage = undefined;
}

watch(
  () => props.open,
  (open) => {
    if (open) {
      resetForm();
      void loadDomainOptions();
    }
  },
);

async function loadDomainOptions(): Promise<void> {
  try {
    const page = await listDomains({ limit: 100 });
    domainOptions.value = page.data;
  } catch {
    domainOptions.value = [];
  }
}

function close(): void {
  emit('update:open', false);
}

async function onSubmit(): Promise<void> {
  if (!form.name.trim() || !form.description.trim()) {
    message.error(t('marketplace.createRequired'));
    return;
  }
  creating.value = true;
  try {
    const result = await createEntityWithCoverImage({
      formData: {
        name: form.name.trim(),
        description: form.description.trim(),
        domainType: form.domainType,
        displayName: form.displayName.trim() || undefined,
        parent: form.parent,
        style: {
          iconURL: form.iconURL.trim() || undefined,
          color: form.color.trim() || undefined,
        },
        owners: form.owners,
        experts: form.experts.map((item) => item.name).filter((name): name is string => Boolean(name)),
        coverImage: form.coverImage,
      },
      entityType: 'domain',
      createEntity: (body) => createDomain(body),
      patchEntity: async (id, patch) => {
        const raw = await patchDomain(id, patch);
        return (raw && typeof raw === 'object' ? raw : { id }) as Domain;
      },
    });
    if (result.uploadFailed) {
      message.warning(t('message.entity-created-but-cover-image-failed', { entity: t('label.domain') }));
    } else {
      message.success(t('server.create-entity-success', { entity: t('label.domain') }));
    }
    close();
    resetForm();
    emit('created');
  } catch (error) {
    message.error(error instanceof Error ? error.message : t('crud.createFailed'));
  } finally {
    creating.value = false;
  }
}

onMounted(() => {
  if (props.open) {
    void loadDomainOptions();
  }
});
</script>

<template>
  <Drawer
    :open="open"
    :title="t('label.add-entity', { entity: t('label.domain') })"
    :width="670"
    :get-container="false"
    data-testid="domain-create-drawer"
    @close="close"
  >
    <Form layout="vertical">
      <Form.Item :label="t('crud.name')" :rules="requiredField(t, t('crud.name'))">
        <Input v-model:value="form.name" data-testid="create-domain-name" />
      </Form.Item>
      <Form.Item :label="t('crud.displayName')" :extra="t('crud.displayNameHelp')">
        <Input v-model:value="form.displayName" />
      </Form.Item>
      <Form.Item :label="t('label.icon-url')">
        <Input v-model:value="form.iconURL" data-testid="create-domain-icon" />
      </Form.Item>
      <Form.Item :label="t('marketplace.color')">
        <Input v-model:value="form.color" data-testid="create-domain-color" />
      </Form.Item>
      <Form.Item :label="t('label.domain-type')" required>
        <Select v-model:value="form.domainType">
          <Select.Option v-for="type in DOMAIN_TYPES" :key="type" :value="type">{{ type }}</Select.Option>
        </Select>
      </Form.Item>
      <Form.Item :label="t('governance.domains.parentDomain')" :extra="t('governance.domains.parentDomainHelp')">
        <Select v-model:value="form.parent" allow-clear>
          <Select.Option
            v-for="domain in domainOptions"
            :key="domain.id"
            :value="domain.fullyQualifiedName || domain.name"
          >
            {{ entityLabel(domain) }}
          </Select.Option>
        </Select>
      </Form.Item>
      <Form.Item :label="t('label.owner-plural')">
        <UserTeamPicker v-model="form.owners" test-id="create-domain-owners" />
      </Form.Item>
      <Form.Item :label="t('label.expert-plural')">
        <UserTeamPicker v-model="form.experts" users-only test-id="create-domain-experts" />
      </Form.Item>
      <Form.Item :label="t('crud.description')" required>
        <Input.TextArea v-model:value="form.description" :rows="3" data-testid="create-domain-description" />
      </Form.Item>
      <Form.Item :label="t('label.cover-image')">
        <CoverImageFileField v-model="form.coverImage" test-id="create-domain-cover-image" />
      </Form.Item>
    </Form>
    <template #footer>
      <Button @click="close">{{ t('crud.cancel') }}</Button>
      <Button type="primary" :loading="creating" data-testid="create-domain-submit" @click="onSubmit">
        {{ t('crud.create') }}
      </Button>
    </template>
  </Drawer>
</template>
