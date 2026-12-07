/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

/**
 * The workflow builder on one stored workflow: which node forms are locked,
 * a schema form's values, the check-condition negation it reads and writes,
 * the git sink's masked token, and the execution history's entity column.
 * What the server stores and masks is WorkflowDefinitionResourceIT's job.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { WorkflowDefinition } from '../../../generated/governance/workflows/workflowDefinition';
import { pickOption } from '../advanced-search/queryBuilder';
import { worker } from '../msw';
import { currentUrl } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import {
  endNode,
  enterEditMode,
  openNode,
  openWorkflow,
  saveNodeAndWorkflow,
  SECRET_MASK,
  serveWorkflow,
  sidebar,
  startNode,
  UNSCHEDULED_BATCH,
  workflow,
} from './workflowBuilder';

/**
 * The seeded RecognizerFeedbackReviewWorkflow
 * (openmetadata-service/.../governance/workflows/RecognizerFeedbackReviewWorkflow.json):
 * an event-based flow whose three task nodes are schema-based subtypes.
 */
const RECOGNIZER_FEEDBACK = workflow('RecognizerFeedbackReviewWorkflow', {
  displayName: 'Recognizer Feedback Review Workflow',
  config: { storeStageStatus: true },
  trigger: {
    type: 'eventBasedEntity',
    config: {
      entityTypes: ['recognizerFeedback'],
      events: ['Created', 'Updated'],
      exclude: ['reviewers'],
      include: [],
      filter: {},
    },
    output: [
      'relatedEntity',
      'updatedBy',
      'triggeringObjectId',
      'recognizerFeedback',
    ],
  } as unknown as WorkflowDefinition['trigger'],
  nodes: [
    startNode('FeedbackSubmitted'),
    {
      type: 'userTask',
      subType: 'createRecognizerFeedbackApprovalTask',
      name: 'ReviewFeedback',
      displayName: 'Review Recognizer Feedback',
      config: {
        assignees: { addReviewers: true, addOwners: false },
        approvalThreshold: 1,
        rejectionThreshold: 1,
      },
      input: [
        'relatedEntity',
        'updatedBy',
        'triggeringObjectId',
        'recognizerFeedback',
      ],
      inputNamespaceMap: {
        relatedEntity: 'global',
        updatedBy: 'global',
        triggeringObjectId: 'global',
        recognizerFeedback: 'global',
      },
    },
    ...['ApplyApprovedFeedback', 'RejectFeedback'].map((name) => ({
      type: 'automatedTask',
      subType:
        name === 'RejectFeedback'
          ? 'rejectRecognizerFeedbackTask'
          : 'applyRecognizerFeedbackTask',
      name,
      displayName:
        name === 'RejectFeedback'
          ? 'Reject Feedback'
          : 'Apply Feedback (Approved)',
      input: [
        'relatedEntity',
        'updatedBy',
        'triggeringObjectId',
        'recognizerFeedback',
      ],
      inputNamespaceMap: {
        relatedEntity: 'global',
        updatedBy: 'ReviewFeedback',
        triggeringObjectId: 'global',
        recognizerFeedback: 'global',
      },
    })),
    endNode('FeedbackApplied', 'Feedback Applied'),
    endNode('FeedbackRejected', 'Feedback Rejected'),
  ] as WorkflowDefinition['nodes'],
  edges: [
    { from: 'FeedbackSubmitted', to: 'ReviewFeedback' },
    {
      from: 'ReviewFeedback',
      to: 'ApplyApprovedFeedback',
      condition: 'approve',
    },
    { from: 'ReviewFeedback', to: 'RejectFeedback', condition: 'reject' },
    { from: 'ApplyApprovedFeedback', to: 'FeedbackApplied' },
    { from: 'RejectFeedback', to: 'FeedbackRejected' },
  ],
});

const SCHEMA_BASED_NODES = [
  'Review Recognizer Feedback',
  'Apply Feedback (Approved)',
  'Reject Feedback',
];

const NOOP_RUN_APP = workflow('pw-noop-workflow', {
  trigger: {
    type: 'noOp',
    output: [],
  } as unknown as WorkflowDefinition['trigger'],
  nodes: [
    startNode('Start'),
    {
      type: 'automatedTask',
      subType: 'runAppTask',
      name: 'RunApp',
      displayName: 'Run App',
      config: {
        appName: 'DataInsightsApplication',
        waitForCompletion: true,
        timeoutSeconds: 3600,
      },
      input: ['relatedEntity'],
      inputNamespaceMap: { relatedEntity: 'global' },
    },
    endNode('End'),
  ] as WorkflowDefinition['nodes'],
  edges: [
    { from: 'Start', to: 'RunApp' },
    { from: 'RunApp', to: 'End', condition: 'success' },
    { from: 'RunApp', to: 'End', condition: 'failure' },
  ],
});

const tagIs = (fqn: string) => ({
  some: [{ var: 'tags' }, { '==': [{ var: 'tagFQN' }, fqn] }],
});

const checkWorkflow = (rules: unknown) =>
  workflow('pw-check-negation', {
    trigger: UNSCHEDULED_BATCH,
    nodes: [
      startNode(),
      {
        name: 'checkTags',
        displayName: 'Check Tags',
        type: 'automatedTask',
        subType: 'checkEntityAttributesTask',
        config: { rules: JSON.stringify(rules) },
        inputNamespaceMap: { relatedEntity: 'global' },
      },
      endNode('matched', 'Matched'),
      endNode('unmatched', 'Unmatched'),
    ] as WorkflowDefinition['nodes'],
    edges: [
      { from: 'start', to: 'checkTags' },
      { from: 'checkTags', to: 'matched', condition: 'true' },
      { from: 'checkTags', to: 'unmatched', condition: 'false' },
    ],
  });

const GIT_SINK = workflow('pw-git-sink-mask', {
  trigger: UNSCHEDULED_BATCH,
  nodes: [
    startNode(),
    {
      name: 'gitSink',
      displayName: 'Git Sink',
      type: 'automatedTask',
      subType: 'sinkTask',
      config: {
        sinkType: 'git',
        sinkConfig: {
          repositoryUrl: 'https://github.com/open-metadata/sink-mask-e2e.git',
          credentials: { type: 'token', token: SECRET_MASK },
        },
        batchMode: true,
      },
    },
    endNode(),
  ] as WorkflowDefinition['nodes'],
  edges: [
    { from: 'start', to: 'gitSink' },
    { from: 'gitSink', to: 'end' },
  ],
});

const nodeConfig = (saved: WorkflowDefinition, name: string) =>
  saved.nodes?.find((node) => node.name === name)?.config as
    | Record<string, unknown>
    | undefined;

const nameInput = () =>
  sidebar().getByTestId('workflow-name-input').getByRole('textbox');
const descriptionInput = () =>
  sidebar().getByTestId('workflow-description-input').getByRole('textbox');

describe('Workflow builder', suiteTimeout(300_000), () => {
  test('a seeded event-based workflow can be edited', async () => {
    serveWorkflow(RECOGNIZER_FEEDBACK);
    await openWorkflow(RECOGNIZER_FEEDBACK.name);

    await expect
      .element(page.getByTestId('edit-workflow-button'))
      .toBeVisible();
  });

  describe.each([
    ['View', false],
    ['Edit', true],
  ])('%s mode', (_mode, edit) => {
    test.each(SCHEMA_BASED_NODES)(
      '%s: node name and description are locked, with no Save or Delete',
      async (label) => {
        serveWorkflow(RECOGNIZER_FEEDBACK);
        await openWorkflow(RECOGNIZER_FEEDBACK.name);
        if (edit) {
          await enterEditMode();
        }
        await openNode(label);

        await expect
          .element(sidebar().getByTestId('metadata-form-section'))
          .toBeVisible();
        await expect.element(nameInput()).toHaveValue(label);
        await expect.element(nameInput()).toBeDisabled();
        await expect.element(descriptionInput()).toBeDisabled();

        expect(
          sidebar().getByTestId('save-node-configuration-button').elements()
        ).toHaveLength(0);
        expect(
          sidebar().getByTestId('delete-node-button').elements()
        ).toHaveLength(0);
      }
    );
  });

  test('a run-app node shows its schema fields, read-only', async () => {
    serveWorkflow(NOOP_RUN_APP);
    await openWorkflow(NOOP_RUN_APP.name);
    await openNode('Run App');

    await expect.element(sidebar().getByText('App Name')).toBeVisible();
    await expect
      .element(sidebar().getByText('Wait for Completion'))
      .toBeVisible();

    const appName = sidebar().getByCSS(
      'input[value="DataInsightsApplication"]'
    );

    await expect.element(appName).toBeVisible();
    await expect.element(appName).toBeDisabled();
  });

  test('a negated single tag rule reads as "Is Not"', async () => {
    serveWorkflow(checkWorkflow({ '!': { and: [tagIs('PII.Sensitive')] } }));
    await openWorkflow('pw-check-negation');
    await openNode('Check Tags');

    await expect
      .element(
        sidebar()
          .getByTestId('advanced-search-operator-select')
          .getByRole('combobox')
      )
      .toHaveValue('Is Not');

    expect(
      sidebar().getByTestId('query-builder-negated-group').elements()
    ).toHaveLength(0);
  });

  test('a NOT over several conditions is shown, not dropped', async () => {
    serveWorkflow(
      checkWorkflow({
        '!': { and: [tagIs('PII.Sensitive'), tagIs('PII.NonSensitive')] },
      })
    );
    await openWorkflow('pw-check-negation');
    await openNode('Check Tags');

    await expect
      .element(sidebar().getByTestId('query-builder-negated-group'))
      .toBeVisible();
    await expect
      .element(sidebar().getByText('At least one condition must not match'))
      .toBeVisible();
  });

  test('"Is Not" on tags saves as "no tag is X"', async () => {
    const server = serveWorkflow(
      checkWorkflow({ and: [tagIs('PII.Sensitive')] })
    );
    await openWorkflow('pw-check-negation');
    await enterEditMode();
    await openNode('Check Tags');
    await pickOption(
      sidebar().getByTestId('advanced-search-operator-select'),
      'Is Not',
      {
        filter: false,
        leave: () => sidebar().getByTestId('metadata-form-section'),
      }
    );
    const saved = await saveNodeAndWorkflow(server);

    expect(JSON.parse(String(nodeConfig(saved, 'checkTags')?.rules))).toEqual({
      and: [{ '!': tagIs('PII.Sensitive') }],
    });
  });

  test('saving the git sink without typing a token sends the mask back', async () => {
    const server = serveWorkflow(GIT_SINK);
    await openWorkflow(GIT_SINK.name);
    await enterEditMode();
    await userEvent.click(page.getByTestId('workflow-sinktask-node'));
    const token = sidebar().getByTestId('token-input').getByCSS('input');

    await expect.element(token).toHaveValue(SECRET_MASK);

    (token.element() as HTMLInputElement).focus();

    await expect.element(token).toHaveValue('');

    (
      sidebar()
        .getByTestId('base-path-input')
        .getByCSS('input')
        .element() as HTMLInputElement
    ).focus();

    await expect.element(token).toHaveValue(SECRET_MASK);

    const saved = await saveNodeAndWorkflow(server);

    expect(nodeConfig(saved, 'gitSink')).toMatchObject({
      sinkConfig: { credentials: { token: SECRET_MASK } },
    });
  });

  test('a token typed over the mask is saved verbatim', async () => {
    const server = serveWorkflow(GIT_SINK);
    await openWorkflow(GIT_SINK.name);
    await enterEditMode();
    await userEvent.click(page.getByTestId('workflow-sinktask-node'));
    const token = sidebar().getByTestId('token-input').getByCSS('input');

    await expect.element(token).toHaveValue(SECRET_MASK);

    await userEvent.fill(token, '*hunter2*');

    await expect.element(token).toHaveValue('*hunter2*');

    const saved = await saveNodeAndWorkflow(server);

    expect(nodeConfig(saved, 'gitSink')).toMatchObject({
      sinkConfig: { credentials: { token: '*hunter2*' } },
    });
  });
});

const HISTORY_WORKFLOW = workflow('pw-execution-history-entity', {
  trigger: {
    type: 'eventBasedEntity',
    config: {
      entityTypes: ['table'],
      events: ['Created'],
      exclude: [],
      include: [],
      filter: {},
    },
    output: ['relatedEntity', 'updatedBy'],
  } as unknown as WorkflowDefinition['trigger'],
  nodes: [startNode('Start'), endNode('End')] as WorkflowDefinition['nodes'],
  edges: [{ from: 'Start', to: 'End' }],
});

const TABLE_FQN = 'sample_data.ecommerce_db.shopify.dim_address';

const INSTANCES = [
  {
    id: 'a1a1a1a1-0000-4000-8000-000000000001',
    status: 'FINISHED',
    startedAt: 1730000000000,
    endedAt: 1730000060000,
    timestamp: 1730000000000,
    variables: { global_relatedEntity: `<#E::table::${TABLE_FQN}>` },
  },
  {
    id: 'a1a1a1a1-0000-4000-8000-000000000002',
    status: 'FINISHED',
    startedAt: 1730000100000,
    endedAt: 1730000160000,
    timestamp: 1730000100000,
    variables: {},
  },
];

const openExecutionHistory = async () => {
  serveWorkflow(HISTORY_WORKFLOW, { instances: INSTANCES });
  await openWorkflow(HISTORY_WORKFLOW.name);
  await userEvent.click(page.getByTestId('workflow-execution-history'));

  await expect
    .element(page.getByTestId('workflow-execution-history-table'), {
      timeout: scaled(30_000),
    })
    .toBeVisible();
};

describe('Workflow execution history', suiteTimeout(300_000), () => {
  test('an instance with a related entity links to it; one without shows the placeholder', async () => {
    await openExecutionHistory();
    const link = page
      .getByTestId('workflow-execution-history-table')
      .getByTestId('related-entity-link');

    await expect.element(link).toHaveTextContent(/^dim_address$/);
    await expect
      .element(link)
      .toHaveAttribute('href', expect.stringMatching(/\/table\/.*dim_address/));
    await expect
      .element(page.getByTestId('related-entity-placeholder'))
      .toBeVisible();
  });

  test('clicking the entity link opens its page', async () => {
    await openExecutionHistory();

    await expect
      .element(page.getByTestId('related-entity-link'))
      .toBeVisible();

    // The table page's own reads are not under test; answer them empty.
    worker.use(
      http.all('/api/v1/*', () => HttpResponse.json({}, { status: 404 }))
    );
    await userEvent.click(page.getByTestId('related-entity-link'));

    await expect
      .poll(currentUrl)
      .toMatch(new RegExp(`/table/${TABLE_FQN.replaceAll('.', '\\.')}`));
  });
});
