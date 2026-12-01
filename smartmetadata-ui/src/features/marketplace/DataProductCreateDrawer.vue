<!--
  Copyright 2026 SmartMetadata authors.
  Licensed under the Apache License, Version 2.0.
-->
<script setup lang="ts">
/**
 * Official useDataProductCreateDrawer: shared 670px create drawer used by
 * the data-product list page and the Data Marketplace overview widget add.
 * Cover image is a file; experts are a user-only picker.
 */
import { onMounted, reactive, ref, watch } from 'vue';
import { useI18n } from 'vue-i18n';
import { Button, Drawer, Form, Input, Select, message } from 'ant-design-vue';
import { createDataProduct, patchDataProduct } from '@/api/dataProducts';
import { listDomains } from '@/api/domains';
import UserTeamPicker from '@/components/governance/workflowBuilder/forms/UserTeamPicker.vue';
import { requiredField } from '@/features/crud/formRules';
import { entityLabel } from '@/features/crud/paging';
import CoverImageFileField from '@/features/marketplace/CoverImageFileField.vue';
import type { EntityRef } from '@/types/api';
import type { DataProduct, Domain } from '@/types/governance';
import {
  createEntityWithCoverImage,
  type CoverImageFileValue,
} from '@/utils/coverImageUpload';

const DATA_PRODUCT_TYPES = [
  'RawData', 'DerivedData', 'Dataset', 'Reports', 'AnalyticView', 'Visualisation3D',
  'Algorithm', 'DecisionSupport', 'AutomatedDecisionMaking', 'DataEnhancedProduct',
  'DataDrivenService', 'DataEnabledPerformance', 'BIDirectional',
] as const;
const VISIBILITY_OPTIONS = ['Private', 'Invitation', 'Organisation', 'Dataspace', 'Public'] as const;
const PORTFOLIO_PRIORITIES = ['Critical', 'High', 'Medium', 'Low'] as const;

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
  domainFqns: [] as string[],
  iconURL: '',
  color: '',
  owners: [] as EntityRef[],
  experts: [] as EntityRef[],
  dataProductType: '',
  visibility: '',
  portfolioPriority: '',
  coverImage: undefined as CoverImageFileValue | undefined,
});

function resetForm(): void {
  form.name = '';
  form.displayName = '';
  form.description = '';
  form.domainFqns = [];
  form.iconURL = '';
  form.color = '';
  form.owners = [];
  form.experts = [];
  form.dataProductType = '';
  form.visibility = '';
  form.portfolioPriority = '';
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
        displayName: form.displayName.trim() || undefined,
        domains: form.domainFqns,
        style: {
          iconURL: form.iconURL.trim() || undefined,
          color: form.color.trim() || undefined,
        },
        owners: form.owners,
        experts: form.experts.map((item) => item.name).filter((name): name is string => Boolean(name)),
        dataProductType: form.dataProductType || undefined,
        visibility: form.visibility || undefined,
        portfolioPriority: form.portfolioPriority || undefined,
        coverImage: form.coverImage,
      },
      entityType: 'dataProduct',
      createEntity: (body) => createDataProduct(body),
      patchEntity: async (id, patch) => {
        const raw = await patchDataProduct(id, patch);
        return (raw && typeof raw === 'object' ? raw : { id }) as DataProduct;
      },
    });
    if (result.uploadFailed) {
      message.warning(t('message.entity-created-but-cover-image-failed', { entity: t('label.data-product') }));
    } else {
      message.success(t('server.create-entity-success', { entity: t('label.data-product') }));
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
    :title="t('label.add-entity', { entity: t('label.data-product') })"
    :width="670"
    :get-container="false"
    data-testid="data-product-create-drawer"
    @close="close"
  >
    <Form layout="vertical">
      <Form.Item :label="t('crud.name')" :rules="requiredField(t, t('crud.name'))">
        <Input v-model:value="form.name" data-testid="create-data-product-name" />
      </Form.Item>
      <Form.Item :label="t('crud.displayName')" :extra="t('crud.displayNameHelp')">
        <Input v-model:value="form.displayName" />
      </Form.Item>
      <Form.Item :label="t('label.icon-url')">
        <Input v-model:value="form.iconURL" data-testid="create-data-product-icon" />
      </Form.Item>
      <Form.Item :label="t('marketplace.color')">
        <Input v-model:value="form.color" data-testid="create-data-product-color" />
      </Form.Item>
      <Form.Item :label="t('label.domain-plural')" required>
        <Select v-model:value="form.domainFqns" mode="multiple" data-testid="create-data-product-domains">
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
        <UserTeamPicker v-model="form.owners" test-id="create-data-product-owners" />
      </Form.Item>
      <Form.Item :label="t('label.expert-plural')">
        <UserTeamPicker v-model="form.experts" users-only test-id="create-data-product-experts" />
      </Form.Item>
      <Form.Item :label="t('label.type')">
        <Select v-model:value="form.dataProductType" allow-clear data-testid="create-data-product-type">
          <Select.Option v-for="type in DATA_PRODUCT_TYPES" :key="type" :value="type">{{ type }}</Select.Option>
        </Select>
      </Form.Item>
      <Form.Item :label="t('label.visibility')">
        <Select v-model:value="form.visibility" allow-clear>
          <Select.Option v-for="item in VISIBILITY_OPTIONS" :key="item" :value="item">{{ item }}</Select.Option>
        </Select>
      </Form.Item>
      <Form.Item :label="t('label.portfolio-priority')">
        <Select v-model:value="form.portfolioPriority" allow-clear>
          <Select.Option v-for="item in PORTFOLIO_PRIORITIES" :key="item" :value="item">{{ item }}</Select.Option>
        </Select>
      </Form.Item>
      <Form.Item :label="t('crud.description')" required>
        <Input.TextArea v-model:value="form.description" :rows="3" data-testid="create-data-product-description" />
      </Form.Item>
      <Form.Item :label="t('label.cover-image')">
        <CoverImageFileField v-model="form.coverImage" test-id="create-data-product-cover-image" />
      </Form.Item>
    </Form>
    <template #footer>
      <Button @click="close">{{ t('crud.cancel') }}</Button>
      <Button type="primary" :loading="creating" data-testid="create-data-product-submit" @click="onSubmit">
        {{ t('crud.create') }}
      </Button>
    </template>
  </Drawer>
</template>
