/**
 * Copyright 2026 SmartMetadata authors.
 * Licensed under the Apache License, Version 2.0.
 * Official ExecutionSource (observability/profiler/ExecutionSource/ExecutionSource.tsx).
 */
import { flushPromises, mount } from '@vue/test-utils';
import { describe, expect, it, vi } from 'vitest';
import { createTestI18n } from '@/test/i18n';
import type { ExecutionSource } from '@/types/quality';
import ExecutionSourceView from './ExecutionSource.vue';

const ORDERS: ExecutionSource = { databaseName: 'analytics', schemaName: 'public', tableName: 'orders' };

function mountSource(props: {
  source?: ExecutionSource;
  isSharded?: boolean;
  testId?: string;
  copyable?: boolean;
}) {
  return mount(ExecutionSourceView, {
    props,
    global: { plugins: [createTestI18n()] },
  });
}

describe('ExecutionSource', () => {
  it('renders the measured physical table with a copy button', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.assign(navigator, { clipboard: { writeText } });
    const wrapper = mountSource({ source: ORDERS, testId: 'run-execution-source' });
    expect(wrapper.find('[data-testid="run-execution-source"]').exists()).toBe(true);
    expect(wrapper.text()).toContain('Measured physical table');
    expect(wrapper.text()).toContain('analytics.public.orders');
    await wrapper.get('[data-testid="execution-source-copy-button"]').trigger('click');
    await flushPromises();
    expect(writeText).toHaveBeenCalledWith('analytics.public.orders');
    wrapper.unmount();
  });

  it('renders nothing when there is no source and the table is not sharded', () => {
    const wrapper = mountSource({});
    expect(wrapper.find('.execution-source').exists()).toBe(false);
    wrapper.unmount();
  });

  it('shows the unavailable note, without a copy button, for a sharded table with no source', () => {
    const wrapper = mountSource({ isSharded: true });
    expect(wrapper.text()).toContain('Physical execution scope unavailable.');
    expect(wrapper.find('[data-testid="execution-source-copy-button"]').exists()).toBe(false);
    wrapper.unmount();
  });

  it('hides the copy button when copyable is false', () => {
    const wrapper = mountSource({ source: ORDERS, copyable: false });
    expect(wrapper.text()).toContain('analytics.public.orders');
    expect(wrapper.find('[data-testid="execution-source-copy-button"]').exists()).toBe(false);
    wrapper.unmount();
  });

  it('renders only the parts the run reported', () => {
    const wrapper = mountSource({ source: { tableName: 'orders' } });
    expect(wrapper.text()).toContain('orders');
    expect(wrapper.text()).not.toContain('undefined');
    wrapper.unmount();
  });
});
