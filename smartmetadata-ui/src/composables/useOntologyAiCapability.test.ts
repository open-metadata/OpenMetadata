/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
import { flushPromises, mount } from '@vue/test-utils';
import { defineComponent } from 'vue';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fetchRdfConfig } from '@/api/sparql';
import { useOntologyAiCapability } from './useOntologyAiCapability';

vi.mock('@/api/sparql', () => ({
  fetchRdfConfig: vi.fn(),
}));

const fetchRdfConfigMock = vi.mocked(fetchRdfConfig);

function mountHook() {
  let api: ReturnType<typeof useOntologyAiCapability> | undefined;
  const Comp = defineComponent({
    setup() {
      api = useOntologyAiCapability();
      return () => null;
    },
  });
  const wrapper = mount(Comp);
  return { wrapper, api: () => api! };
}

describe('useOntologyAiCapability', () => {
  beforeEach(() => {
    fetchRdfConfigMock.mockReset();
  });

  it('enables the AI tab only when official rdf status reports aiEnabled', async () => {
    fetchRdfConfigMock.mockResolvedValue({
      aiEnabled: true,
      enabled: true,
      baseUri: '',
      inference: { availableLevels: [], defaultLevel: '', enabled: false },
      projectionState: 'READY',
      storageType: '',
    } as Awaited<ReturnType<typeof fetchRdfConfig>>);
    const { wrapper, api } = mountHook();
    await flushPromises();
    expect(api().isEnabled.value).toBe(true);
    expect(api().isRdfEnabled.value).toBe(true);
    wrapper.unmount();
  });

  it('fails closed when the rdf status request errors', async () => {
    fetchRdfConfigMock.mockRejectedValue(new Error('offline'));
    const { wrapper, api } = mountHook();
    await flushPromises();
    expect(api().isEnabled.value).toBe(false);
    expect(api().isRdfEnabled.value).toBe(false);
    expect(api().isLoading.value).toBe(false);
    wrapper.unmount();
  });
});
