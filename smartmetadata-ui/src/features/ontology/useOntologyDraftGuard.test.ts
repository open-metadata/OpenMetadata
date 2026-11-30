/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

import { defineComponent, h } from 'vue';
import { describe, expect, it } from 'vitest';
import { mount } from '@vue/test-utils';
import {
  defaultOntologyDraftGuard,
  useOntologyDraftGuard,
} from '@/features/ontology/useOntologyDraftGuard';
import OntologyDraftProvider from '@/features/ontology/OntologyDraftProvider.vue';

const Probe = defineComponent({
  setup() {
    const guard = useOntologyDraftGuard();
    return () =>
      h('button', {
        'data-testid': 'probe',
        onClick: () =>
          guard(() => {
            (window as unknown as { ran?: number }).ran = ((window as unknown as { ran?: number }).ran ?? 0) + 1;
          }),
      });
  },
});

describe('useOntologyDraftGuard', () => {
  it('is a no-op passthrough without a provider', async () => {
    (window as unknown as { ran?: number }).ran = 0;
    expect(defaultOntologyDraftGuard.guard(() => 7)).toBe(7);
    const wrapper = mount(Probe);
    await wrapper.get('[data-testid="probe"]').trigger('click');
    expect((window as unknown as { ran?: number }).ran).toBe(1);
    wrapper.unmount();
  });

  it('official default context runs the action immediately', () => {
    const seen: number[] = [];
    defaultOntologyDraftGuard.setDirty('form-1', true);
    defaultOntologyDraftGuard.guard(() => {
      seen.push(1);
    });
    expect(seen).toEqual([1]);
  });
});
