/**
 * Copyright 2026 SmartMetadata authors.
 * Licensed under the Apache License, Version 2.0.
 * Official ProfileExecutionSource (observability/profiler/ExecutionSource/ProfileExecutionSource.tsx).
 */
import { mount } from '@vue/test-utils';
import { describe, expect, it } from 'vitest';
import { createTestI18n } from '@/test/i18n';
import ProfileExecutionSource from './ProfileExecutionSource.vue';

function mountSource(props: {
  profiles?: { timestamp?: number; executionSource?: { databaseName?: string; schemaName?: string; tableName?: string } }[];
  timestamp?: number;
  isSharded?: boolean;
}) {
  return mount(ProfileExecutionSource, {
    props,
    global: { plugins: [createTestI18n()] },
  });
}

const ORDERS = { databaseName: 'analytics', schemaName: 'public', tableName: 'orders' };
const CUSTOMERS = { databaseName: 'analytics', schemaName: 'public', tableName: 'customers' };

describe('ProfileExecutionSource', () => {
  it('shows the latest profile source with its timestamp and a copy button', () => {
    const wrapper = mountSource({
      profiles: [
        { timestamp: 1, executionSource: ORDERS },
        { timestamp: 2, executionSource: CUSTOMERS },
      ],
    });
    expect(wrapper.find('[data-testid="latest-profile-execution-source"]').exists()).toBe(true);
    expect(wrapper.text()).toContain('analytics.public.customers');
    expect(wrapper.text()).toContain('1970');
    expect(wrapper.find('[data-testid="execution-source-copy-button"]').exists()).toBe(true);
    wrapper.unmount();
  });

  it('shows the matching historical profile source without timestamp or copy button', () => {
    const wrapper = mountSource({
      profiles: [
        { timestamp: 1, executionSource: ORDERS },
        { timestamp: 2, executionSource: CUSTOMERS },
      ],
      timestamp: 1,
    });
    expect(wrapper.find('[data-testid="historical-profile-execution-source"]').exists()).toBe(true);
    expect(wrapper.text()).toContain('analytics.public.orders');
    expect(wrapper.text()).not.toContain('1970');
    expect(wrapper.find('[data-testid="execution-source-copy-button"]').exists()).toBe(false);
    wrapper.unmount();
  });

  it('renders nothing when there are no profiles', () => {
    const wrapper = mountSource({ profiles: [] });
    expect(wrapper.find('.profile-execution-source').exists()).toBe(false);
    wrapper.unmount();
  });

  it('renders nothing when the latest profile has no source and the table is not sharded', () => {
    const wrapper = mountSource({ profiles: [{ timestamp: 1 }] });
    expect(wrapper.find('.profile-execution-source').exists()).toBe(false);
    wrapper.unmount();
  });

  it('shows the unavailable note for a sharded table whose latest profile has no source', () => {
    const wrapper = mountSource({ profiles: [{ timestamp: 1 }], isSharded: true });
    expect(wrapper.find('[data-testid="latest-profile-execution-source"]').exists()).toBe(true);
    expect(wrapper.text()).toContain('Physical execution scope unavailable.');
    wrapper.unmount();
  });
});
