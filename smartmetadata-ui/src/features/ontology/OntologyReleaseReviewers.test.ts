/**
 * Copyright 2026 SmartMetadata authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

import { reactive } from 'vue';
import { mount, flushPromises } from '@vue/test-utils';
import { createI18n } from 'vue-i18n';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { OntologyApprovalRule } from '@/types/ontologyPublication';
import type { SettingsOutcome } from './useOntologyPublication.types';
import OntologyReleaseReviewers from './OntologyReleaseReviewers.vue';
import type { SearchEntityReferencePicker } from './useUserTeamOptions';

const picker = reactive<SearchEntityReferencePicker>({
  options: [],
  onFocus: vi.fn(),
  onSearchChange: vi.fn(),
  isFetching: false,
  isPlaceholderData: false,
  error: null,
  refetch: vi.fn().mockResolvedValue(undefined),
});

vi.mock('./useUserTeamOptions', () => ({
  useUserTeamOptions: () => picker,
}));

const messages = {
  label: {
    reviewers: 'Reviewers',
    'add-reviewer': 'Add reviewer',
    'approval-rule': 'Approval rule',
    'any-one': 'Any one',
    all: 'All',
    loading: 'Loading',
    'no-data-found': 'No data found',
    retry: 'Retry',
    approved: 'Approved',
    pending: 'Pending',
    rejected: 'Rejected',
    'ontology-release-revision': 'Release {revision}',
  },
  message: {
    'ontology-no-reviewers': 'No configured reviewers are available.',
    'ontology-one-team-reviewer': 'One team represents one reviewer, including when All is selected.',
    'ontology-reviewer-search-unavailable': 'Reviewer search unavailable.',
    'ontology-review-settings-locked': 'Reviewers and approval rule are locked by review {version}.',
    'ontology-review-lock-unavailable': 'Review lock unavailable. Refresh before editing.',
    'ontology-review-settings-conflict': 'Review settings changed. Current settings have been reloaded.',
    'ontology-review-settings-unavailable': 'Could not confirm the review settings. Refresh to check.',
  },
};

const mountReviewers = (props: Record<string, unknown> = {}) => {
  const i18n = createI18n({ legacy: false, locale: 'en-US', messages: { 'en-US': messages } });
  return mount(OntologyReleaseReviewers, {
    props: {
      settings: { reviewers: [], approvalRule: OntologyApprovalRule.AnyReviewer },
      canEdit: true,
      onChange: vi.fn().mockResolvedValue({ kind: 'saved' } satisfies SettingsOutcome),
      ...props,
    },
    global: { plugins: [i18n] },
  });
};

describe('OntologyReleaseReviewers', () => {
  beforeEach(() => {
    picker.options = [];
    picker.isFetching = false;
    picker.isPlaceholderData = false;
    picker.error = null;
    vi.mocked(picker.onFocus).mockClear();
    vi.mocked(picker.onSearchChange).mockClear();
    vi.mocked(picker.refetch).mockClear();
  });

  it('does not render the leftover ID-add reviewer field', () => {
    const wrapper = mountReviewers();
    expect(wrapper.find('[data-testid="ontology-add-reviewer"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="ontology-reviewer-search"]').exists()).toBe(true);
    wrapper.unmount();
  });

  it('does not search until the official picker is focused', () => {
    const wrapper = mountReviewers();
    expect(picker.onFocus).not.toHaveBeenCalled();
    wrapper.get('[data-testid="ontology-reviewer-search"]').trigger('focus');
    expect(picker.onFocus).toHaveBeenCalled();
    wrapper.unmount();
  });

  it('saves the official user EntityRef from the search picker', async () => {
    picker.options = [
      {
        id: 'alice',
        label: 'Alice',
        supportingText: 'alice',
        value: { id: 'alice', name: 'alice', displayName: 'Alice', type: 'user' },
      },
    ];
    const onChange = vi.fn().mockResolvedValue({ kind: 'saved' });
    const wrapper = mountReviewers({ onChange });
    await wrapper.get('[data-testid="ontology-reviewer-search"]').trigger('focus');
    await wrapper.get('[data-testid="ontology-reviewer-option-alice"]').trigger('click');
    await flushPromises();
    expect(onChange).toHaveBeenCalledWith({
      approvalRule: OntologyApprovalRule.AnyReviewer,
      reviewers: [{ id: 'alice', name: 'alice', displayName: 'Alice', type: 'user' }],
    });
    wrapper.unmount();
  });

  it('hides the official picker once a team reviewer is configured', async () => {
    picker.options = [
      {
        id: 'bob',
        label: 'Bob',
        value: { id: 'bob', name: 'bob', type: 'user' },
      },
    ];
    const wrapper = mountReviewers({
      settings: {
        approvalRule: OntologyApprovalRule.AnyReviewer,
        reviewers: [{ id: 'platform', name: 'platform', type: 'team' }],
      },
    });
    await wrapper.get('[data-testid="ontology-reviewer-search"]').trigger('focus');
    expect(wrapper.find('[data-testid="ontology-reviewer-options"]').exists()).toBe(false);
    expect(wrapper.get('[data-testid="ontology-reviewer-search"]').attributes('disabled')).toBeDefined();
    expect(wrapper.text()).toContain('One team represents one reviewer, including when All is selected.');
    wrapper.unmount();
  });

  it('shows official search failure and retries', async () => {
    picker.error = new Error('denied');
    const wrapper = mountReviewers();
    expect(wrapper.text()).toContain('Reviewer search unavailable.');
    await wrapper.get('[data-testid="ontology-reviewer-search-retry"]').trigger('click');
    expect(picker.refetch).toHaveBeenCalled();
    wrapper.unmount();
  });

  it('renders official user Avatar src and a Teams icon on team options', async () => {
    picker.options = [
      {
        id: 'alice',
        label: 'Alice',
        supportingText: 'alice',
        value: { id: 'alice', name: 'alice', displayName: 'Alice', type: 'user' },
        avatarSrc: 'https://cdn.example/alice.png',
        initials: 'A',
        avatarColor: 'hsl(10, 70%, 40%)',
        avatarBackgroundColor: 'hsl(10, 100%, 92%)',
      },
      {
        id: 'platform',
        label: 'Platform',
        value: { id: 'platform', name: 'platform', type: 'team' },
      },
    ];
    const wrapper = mountReviewers();
    await wrapper.get('[data-testid="ontology-reviewer-search"]').trigger('focus');
    const userAvatar = wrapper.get('[data-testid="ontology-reviewer-option-avatar-alice"]');
    expect(userAvatar.attributes('src') || userAvatar.find('img').attributes('src')).toBe(
      'https://cdn.example/alice.png',
    );
    expect(wrapper.get('[data-testid="ontology-reviewer-option-avatar-platform"]').find('svg').exists()).toBe(
      true,
    );
    wrapper.unmount();
  });

});
