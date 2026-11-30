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
import Antd from 'ant-design-vue';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createTestI18n } from '@/test/i18n';
import type { Ontology, OntologyRelease } from '@/types/ontology';
import OntologyReleasePanel from './OntologyReleasePanel.vue';

const {
  activateOntologyRelease,
  captureOntologyRelease,
  getOntologyState,
  getOntologyReleaseReview,
  getOntologyReleaseValidation,
  patchOntology,
  getOntology,
  listOntologyReleaseHistory,
  getOntologyRelease,
  getOntologyWorkingDiff,
} = vi.hoisted(() => ({
  activateOntologyRelease: vi.fn(),
  captureOntologyRelease: vi.fn(),
  getOntologyState: vi.fn(),
  getOntologyReleaseReview: vi.fn(),
  getOntologyReleaseValidation: vi.fn(),
  patchOntology: vi.fn(),
  getOntology: vi.fn(),
  listOntologyReleaseHistory: vi.fn(),
  getOntologyRelease: vi.fn(),
  getOntologyWorkingDiff: vi.fn(),
}));

vi.mock('@/api/ontologyEdit', () => ({
  activateOntologyRelease,
  captureOntologyRelease,
  getOntologyState,
  getOntologyReleaseReview,
  getOntologyReleaseValidation,
}));

vi.mock('@/api/ontology', () => ({
  getOntology,
  patchOntology,
}));

vi.mock('@/api/ontologyRelease', () => ({
  listOntologyReleaseHistory,
  getOntologyRelease,
  getOntologyWorkingDiff,
}));

const ONTOLOGY_ID = '11111111-1111-4111-8111-111111111111';
const USER_ID = '22222222-2222-4222-8222-222222222222';
const ACTIVE_ID = '33333333-3333-4333-8333-333333333333';
const LATEST_ID = '55555555-5555-4555-8555-555555555555';
const DIGEST = 'ab'.repeat(32);

const previous: OntologyRelease = {
  id: ACTIVE_ID,
  name: 'release-1',
  fullyQualifiedName: 'Sales.1.0.0',
  semanticVersion: '1.0.0',
  ontology: { id: ONTOLOGY_ID, type: 'ontology' },
  owners: [],
  reviewers: [],
  entityStatus: 'Approved',
  releaseRevision: 1,
  sourceWorkingRevision: 1,
  contentDigest: DIGEST,
};

const latest: OntologyRelease = {
  id: LATEST_ID,
  name: 'release-5',
  fullyQualifiedName: 'Sales.1.5.0',
  semanticVersion: '1.5.0',
  ontology: { id: ONTOLOGY_ID, type: 'ontology' },
  owners: [],
  reviewers: [],
  entityStatus: 'Approved',
  releaseRevision: 5,
  sourceWorkingRevision: 7,
  contentDigest: DIGEST,
};

const ontology: Ontology = {
  id: ONTOLOGY_ID,
  name: 'Sales',
  fullyQualifiedName: 'Sales',
  owners: [],
  reviewers: [],
  publicationStatus: {
    unpublishedChanges: 1,
    latest: {
      releaseId: LATEST_ID,
      releaseRevision: 5,
      semanticVersion: '1.5.0',
      stage: 'Approved',
    },
    active: { releaseId: ACTIVE_ID, releaseRevision: 1, semanticVersion: '1.0.0' },
  },
};

const state = {
  ontologyId: ONTOLOGY_ID,
  workingRevision: 7,
  activationRevision: 3,
  lastReleaseRevision: 5,
  activeReleaseId: ACTIVE_ID,
};

async function render(view: 'changes' | 'releases' = 'changes') {
  const wrapper = mount(OntologyReleasePanel, {
    props: { canEdit: true, ontology, view, userId: USER_ID },
    global: { plugins: [Antd, createTestI18n()] },
  });
  await flushPromises();
  return wrapper;
}

describe('OntologyReleasePanel', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    sessionStorage.clear();
    getOntology.mockResolvedValue(ontology);
    getOntologyState.mockResolvedValue(state);
    getOntologyWorkingDiff.mockResolvedValue({ state, changes: [], groups: [] });
    listOntologyReleaseHistory.mockResolvedValue({
      data: [latest, previous],
      paging: { total: 2 },
    });
    getOntologyRelease.mockImplementation(async (id: string) =>
      id === LATEST_ID ? latest : previous,
    );
    getOntologyReleaseValidation.mockResolvedValue({
      valid: true,
      deprecationImpacts: [],
      shacl: { findings: [], violationCount: 0, warningCount: 0 },
      structure: { valid: true, violations: [], violationCount: 0 },
    });
    activateOntologyRelease.mockResolvedValue({
      ontologyId: ONTOLOGY_ID,
      activationRevision: 4,
      activeReleaseId: LATEST_ID,
    });
  });

  it('publishes the captured version with the official activation contract', async () => {
    const wrapper = await render('changes');
    const button = wrapper.get('[data-testid="ontology-publish-release"]');
    expect(button.attributes('disabled')).toBeUndefined();
    await button.trigger('click');
    await flushPromises();
    expect(activateOntologyRelease).toHaveBeenCalledWith(ONTOLOGY_ID, {
      releaseId: LATEST_ID,
      expectedActivationRevision: 3,
    });
    expect(wrapper.emitted('published')).toHaveLength(1);
  });

  it('keeps the official publish action disabled until the stage is Approved', async () => {
    const taskId = '44444444-4444-4444-8444-444444444444';
    const inReviewLatest = { ...latest, entityStatus: 'In Review' as const, reviewTask: taskId };
    const inReviewOntology: Ontology = {
      ...ontology,
      publicationStatus: {
        ...ontology.publicationStatus!,
        latest: { ...ontology.publicationStatus!.latest!, stage: 'InReview' },
      },
    };
    const review = {
      approvalRule: 'AnyReviewer' as const,
      assignees: [],
      callerCanVote: false,
      callerCompletesRule: false,
      ontology: { id: ONTOLOGY_ID, type: 'ontology' },
      release: { id: LATEST_ID, type: 'ontologyRelease' },
      status: 'In Review' as const,
      task: { id: taskId, type: 'task' },
      taskId: 'TASK-00042',
    };
    getOntology.mockResolvedValue(inReviewOntology);
    getOntologyRelease.mockImplementation(async (id: string) =>
      id === LATEST_ID ? inReviewLatest : previous,
    );
    getOntologyReleaseReview.mockResolvedValue(review);
    listOntologyReleaseHistory.mockResolvedValue({
      data: [inReviewLatest, previous],
      paging: { total: 2 },
    });
    const wrapper = mount(OntologyReleasePanel, {
      props: { canEdit: true, ontology: inReviewOntology, view: 'changes', userId: USER_ID },
      global: { plugins: [Antd, createTestI18n()] },
    });
    await flushPromises();
    const button = wrapper.get('[data-testid="ontology-publish-release"]');
    expect(button.attributes('disabled')).toBeDefined();
    await button.trigger('click');
    await flushPromises();
    expect(activateOntologyRelease).not.toHaveBeenCalled();
  });

  it('marks the active release in history', async () => {
    const wrapper = await render('releases');
    expect(wrapper.get(`[data-testid="ontology-release-select-${LATEST_ID}"]`).text()).toContain(
      '1.5.0',
    );
    expect(wrapper.get(`[data-testid="ontology-release-select-${ACTIVE_ID}"]`).text()).toMatch(
      /Active|当前|活跃/,
    );
    expect(wrapper.get(`[data-testid="ontology-release-select-${LATEST_ID}"]`).text()).not.toMatch(
      /Active|当前|活跃/,
    );
  });
});
