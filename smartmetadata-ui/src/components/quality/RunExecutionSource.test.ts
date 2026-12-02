/**
 * Copyright 2026 SmartMetadata authors.
 * Licensed under the Apache License, Version 2.0.
 * Official RunExecutionSource (DataQuality/IncidentManager/RunDetailsCard/RunDetailsCard.tsx:412-435).
 */
import { flushPromises, mount } from '@vue/test-utils';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { persistSession } from '@/auth/token';
import { toEntityLink } from '@/quality/entityLink';
import { createTestI18n } from '@/test/i18n';
import type { TestCase, TestCaseResult } from '@/types/quality';
import RunExecutionSource from './RunExecutionSource.vue';

const TEST_CASE: TestCase = {
  id: 'tc1',
  name: 'not_null',
  fullyQualifiedName: 'svc.db.schema.users.not_null',
  entityLink: toEntityLink('table', 'svc.db.schema.users'),
  testSuites: [],
  parameterValues: [],
};

function jsonResponse(body: unknown): Response {
  return new Response(JSON.stringify(body), { status: 200, headers: { 'Content-Type': 'application/json' } });
}

function mountSource(result: TestCaseResult) {
  return mount(RunExecutionSource, {
    props: { testCase: TEST_CASE, result },
    global: { plugins: [createTestI18n()] },
  });
}

describe('RunExecutionSource', () => {
  beforeEach(() => {
    localStorage.clear();
    persistSession(localStorage, { accessToken: 'tok', tokenType: 'Bearer' });
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    localStorage.clear();
  });

  it('renders the run execution source without fetching the table', async () => {
    const fetchMock = vi.fn(async () => {
      throw new Error('must not fetch when the run carries a source');
    });
    vi.stubGlobal('fetch', fetchMock);
    const wrapper = mountSource({
      timestamp: 1,
      testCaseStatus: 'Success',
      evaluationScope: {
        executionSource: { databaseName: 'analytics', schemaName: 'public', tableName: 'orders' },
      },
    });
    await flushPromises();
    expect(fetchMock).not.toHaveBeenCalled();
    expect(wrapper.find('[data-testid="run-execution-source"]').exists()).toBe(true);
    expect(wrapper.text()).toContain('analytics.public.orders');
    wrapper.unmount();
  });

  it('shows the unavailable note for a sharded table whose run has no source', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input);
        expect(url).toContain('/api/v1/tables/name/svc.db.schema.users');
        expect(url).toContain('fields=tableSharding%2CtableType');
        return jsonResponse({ tableType: 'Sharded' });
      }),
    );
    const wrapper = mountSource({ timestamp: 1, testCaseStatus: 'Success' });
    await flushPromises();
    expect(wrapper.find('[data-testid="run-execution-source"]').exists()).toBe(true);
    expect(wrapper.text()).toContain('Physical execution scope unavailable.');
    wrapper.unmount();
  });

  it('renders nothing for a non-sharded table whose run has no source', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => jsonResponse({ tableType: 'Regular' })));
    const wrapper = mountSource({ timestamp: 1, testCaseStatus: 'Success' });
    await flushPromises();
    expect(wrapper.find('[data-testid="run-execution-source"]').exists()).toBe(false);
    wrapper.unmount();
  });

  it('renders nothing when the table lookup fails', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => new Response('not found', { status: 404 })),
    );
    const wrapper = mountSource({ timestamp: 1, testCaseStatus: 'Success' });
    await flushPromises();
    expect(wrapper.find('[data-testid="run-execution-source"]').exists()).toBe(false);
    wrapper.unmount();
  });

  it('renders nothing and never fetches when the test case has no entity link', async () => {
    const fetchMock = vi.fn(async () => {
      throw new Error('must not fetch without an entity link');
    });
    vi.stubGlobal('fetch', fetchMock);
    const wrapper = mount(RunExecutionSource, {
      props: { testCase: { ...TEST_CASE, entityLink: undefined }, result: { timestamp: 1, testCaseStatus: 'Success' } },
      global: { plugins: [createTestI18n()] },
    });
    await flushPromises();
    expect(fetchMock).not.toHaveBeenCalled();
    expect(wrapper.find('[data-testid="run-execution-source"]').exists()).toBe(false);
    wrapper.unmount();
  });
});
