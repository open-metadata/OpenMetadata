/**
 * Copyright 2026 SmartMetadata authors.
 * Licensed under the Apache License, Version 2.0.
 * Official SampleDataTable (Database/SampleDataTable/SampleDataTable.component.tsx:347):
 * the sample-data execution source renders above the table.
 */
import { mount } from '@vue/test-utils';
import { describe, expect, it } from 'vitest';
import { createTestI18n } from '@/test/i18n';
import type { TableSampleData } from '@/types/quality';
import AssetSamplePanel from './AssetSamplePanel.vue';

function mountPanel(props: {
  tableSample: TableSampleData | null;
  isSharded?: boolean;
}) {
  return mount(AssetSamplePanel, {
    props: { tableSample: props.tableSample, topicSample: null, observabilityError: '', entityType: 'table', isSharded: props.isSharded },
    global: { plugins: [createTestI18n()] },
  });
}

describe('AssetSamplePanel execution source', () => {
  it('shows the sample-data execution source above the table', () => {
    const wrapper = mountPanel({
      tableSample: {
        columns: ['id'],
        rows: [['1']],
        executionSource: { databaseName: 'analytics', schemaName: 'public', tableName: 'orders' },
      },
    });
    expect(wrapper.text()).toContain('analytics.public.orders');
    expect(wrapper.find('[data-testid="asset-sample-table"]').exists()).toBe(true);
    wrapper.unmount();
  });

  it('shows nothing extra when the sample data has no execution source', () => {
    const wrapper = mountPanel({ tableSample: { columns: ['id'], rows: [['1']] } });
    expect(wrapper.text()).not.toContain('Measured physical table');
    expect(wrapper.find('[data-testid="asset-sample-table"]').exists()).toBe(true);
    wrapper.unmount();
  });

  it('shows the unavailable note for a sharded table with no sample-data source', () => {
    const wrapper = mountPanel({ tableSample: { columns: ['id'], rows: [['1']] }, isSharded: true });
    expect(wrapper.text()).toContain('Physical execution scope unavailable.');
    wrapper.unmount();
  });
});
