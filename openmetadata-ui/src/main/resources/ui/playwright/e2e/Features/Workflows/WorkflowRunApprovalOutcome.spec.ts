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
import { APIRequestContext, Page } from '@playwright/test';
import { TableClass } from '../../../support/entity/TableClass';
import { Glossary } from '../../../support/glossary/Glossary';
import { GlossaryTerm } from '../../../support/glossary/GlossaryTerm';
import { okJson } from '../../../utils/apiResponse';
import { getApiContext, redirectToHomePage, uuid } from '../../../utils/common';
import { waitForAllLoadersToDisappear } from '../../../utils/entity';
import { expect, test } from '../../fixtures/pages';

/**
 * A workflow's execution history says how each run's approval step was decided: by the workflow
 * itself when the table had no owner to ask, or by the owner who approved the task. The run
 * records the outcome itself, so the workflow stores no step records. It runs on every table edit
 * (a filtered-out edit still records a run), so the spec follows its own runs by their recorded
 * approval and checks each one right after it lands.
 */

const APPROVAL_NODE = 'ReviewDescription';

type Run = { id: string; variables?: { approvals?: { node: string }[] } };

const loggedInUserName = async (page: Page) => {
  await redirectToHomePage(page);
  const { apiContext, afterAction } = await getApiContext(page);
  const user = await okJson<{ id: string; name: string }>(
    await apiContext.get('/api/v1/users/loggedInUser'),
    'loggedInUser'
  );
  await afterAction();

  return user;
};

// The approval step asks the table's owners; with none it approves the run itself.
const createOwnerReview = async (
  apiContext: APIRequestContext,
  name: string,
  tableId: string
) =>
  okJson<{ id: string }>(
    await apiContext.post('/api/v1/governance/workflowDefinitions', {
      data: {
        name,
        displayName: 'Playwright owner review',
        description: 'Asks the owners of one table to review its description.',
        config: { storeStageStatus: false },
        trigger: {
          type: 'eventBasedEntity',
          config: {
            entityTypes: ['table'],
            events: ['Updated'],
            include: ['description'],
            exclude: [],
            filter: {
              table: JSON.stringify({ '!=': [{ var: 'id' }, tableId] }),
            },
          },
          output: ['relatedEntity', 'updatedBy'],
        },
        nodes: [
          { type: 'startEvent', subType: 'startEvent', name: 'Start' },
          {
            type: 'userTask',
            subType: 'userApprovalTask',
            name: APPROVAL_NODE,
            displayName: 'Review description',
            config: {
              assignees: {
                addReviewers: false,
                addOwners: true,
                candidates: [],
              },
              approvalThreshold: 1,
              rejectionThreshold: 1,
            },
            inputNamespaceMap: { relatedEntity: 'global' },
          },
          { type: 'endEvent', subType: 'endEvent', name: 'ApprovedEnd' },
          { type: 'endEvent', subType: 'endEvent', name: 'RejectedEnd' },
        ],
        edges: [
          { from: 'Start', to: APPROVAL_NODE },
          { from: APPROVAL_NODE, to: 'ApprovedEnd', condition: 'approve' },
          { from: APPROVAL_NODE, to: 'RejectedEnd', condition: 'reject' },
        ],
      },
    }),
    'createOwnerReview'
  );

// The runs of an entity, read once; a run's decided approval steps are in its variables.
const runsOf = async (
  apiContext: APIRequestContext,
  entityLink: string,
  name?: string
) =>
  (
    await okJson<{ data: Run[] }>(
      await apiContext.get('/api/v1/governance/workflowInstances', {
        params: {
          ...(name && { workflowDefinitionName: name }),
          entityLink,
          startTs: 0,
          endTs: Date.now(),
          limit: 50,
        },
      }),
      'workflowInstances'
    )
  ).data;

// The run of this table whose approval step has been decided and is not one of `known`.
const decidedRunOf = async (
  apiContext: APIRequestContext,
  name: string,
  table: TableClass,
  known: string[]
) =>
  (
    await runsOf(
      apiContext,
      `<#E::table::${table.entityResponseData.fullyQualifiedName}>`,
      name
    )
  ).find(
    ({ id, variables }) =>
      !known.includes(id) &&
      variables?.approvals?.some(({ node }) => node === APPROVAL_NODE)
  )?.id ?? '';

const awaitDecidedRun = async (
  apiContext: APIRequestContext,
  name: string,
  table: TableClass,
  known: string[]
) => {
  let decidedRunId = '';
  await expect
    .poll(
      async () => {
        decidedRunId = await decidedRunOf(apiContext, name, table, known);

        return decidedRunId;
      },
      { timeout: 90_000 }
    )
    .toBeTruthy();

  return decidedRunId;
};

const expectOutcome = async (
  page: Page,
  name: string,
  runId: string,
  outcome: string
) => {
  await page.goto(`/workflows/${encodeURIComponent(name)}/workflow`, {
    waitUntil: 'domcontentloaded',
  });
  await waitForAllLoadersToDisappear(page);
  await page.getByTestId('workflow-execution-history').click();
  await expect(
    page.getByTestId(`workflow-approval-outcome-${runId}`)
  ).toHaveText(outcome);
};

// Approves the user's open task on the entity until `isDecided` holds. A workflow's own status
// write can start a newer run that supersedes the task just created, and a task resolved in that
// moment stays undecided, so a task is approved only once it is still the open one a poll later,
// and whichever task is open for the user is approved again until a decision is recorded.
const approveUntilDecided = async (
  userPage: Page,
  entityFqn: string,
  userName: string,
  isDecided: () => Promise<boolean>
) => {
  const { apiContext, afterAction } = await getApiContext(userPage);
  let seenTaskId = '';
  try {
    await expect
      .poll(
        async () => {
          const { data } = await okJson<{
            data: { id: string; assignees?: { name: string }[] }[];
          }>(
            await apiContext.get('/api/v1/tasks', {
              params: {
                aboutEntity: entityFqn,
                status: 'Open',
                limit: 20,
                fields: 'assignees',
              },
            }),
            'openTasks'
          );
          const task = data.find((open) =>
            open.assignees?.some(({ name }) => name === userName)
          );
          if (task && task.id === seenTaskId) {
            await apiContext.post(`/api/v1/tasks/${task.id}/resolve`, {
              data: { transitionId: 'approve' },
            });
          }
          seenTaskId = task?.id ?? '';

          return isDecided();
        },
        { timeout: 120_000, intervals: [2_000] }
      )
      .toBe(true);
  } finally {
    await afterAction();
  }
};

const setDescription = (
  apiContext: APIRequestContext,
  table: TableClass,
  description: string
) =>
  table.patch({
    apiContext,
    patchData: [{ op: 'add', path: '/description', value: description }],
  });

test.describe(
  'Workflow run approval outcome',
  { tag: ['@workflow', '@Governance'] },
  () => {
    // Stays in Playwright: needs the real Flowable engine to run the workflow and record each run's approval outcome
    test('execution history says who decided each approval', async ({
      page,
      dataConsumerPage,
    }) => {
      test.slow();
      const owner = await loggedInUserName(dataConsumerPage);
      await redirectToHomePage(page);
      const { apiContext, afterAction } = await getApiContext(page);
      const table = new TableClass();
      const workflowName = `PwOwnerReview${uuid()}`;
      let workflowId = '';

      try {
        await table.create(apiContext);
        workflowId = (
          await createOwnerReview(
            apiContext,
            workflowName,
            table.entityResponseData.id
          )
        ).id;

        const autoRun =
          await test.step('a run with no owner to ask approves itself', async () => {
            await setDescription(apiContext, table, 'Addresses of customers.');
            const runId = await awaitDecidedRun(
              apiContext,
              workflowName,
              table,
              []
            );
            await expectOutcome(
              page,
              workflowName,
              runId,
              'Auto-approved: no one to assign'
            );

            return runId;
          });

        await test.step('a run the owner approves names the owner', async () => {
          await table.patch({
            apiContext,
            patchData: [
              {
                op: 'add',
                path: '/owners',
                value: [{ id: owner.id, type: 'user' }],
              },
            ],
          });
          await setDescription(
            apiContext,
            table,
            'Billing and shipping addresses of customers.'
          );
          await approveUntilDecided(
            dataConsumerPage,
            table.entityResponseData.fullyQualifiedName,
            owner.name,
            async () =>
              Boolean(
                await decidedRunOf(apiContext, workflowName, table, [autoRun])
              )
          );
          const runId = await awaitDecidedRun(apiContext, workflowName, table, [
            autoRun,
          ]);
          await expectOutcome(
            page,
            workflowName,
            runId,
            `Approved by ${owner.name}`
          );
        });
      } finally {
        if (workflowId) {
          await apiContext.delete(
            `/api/v1/governance/workflowDefinitions/${workflowId}`,
            { params: { hardDelete: true } }
          );
        }
        if (table.entityResponseData.id) {
          await table.delete(apiContext);
        }
        await afterAction();
      }
    });

    // Stays in Playwright: needs the real Flowable engine to run the approval and record who decided it
    test('the status badge says who approved the status', async ({
      page,
      dataConsumerPage,
    }) => {
      test.slow();
      const reviewer = await loggedInUserName(dataConsumerPage);
      await redirectToHomePage(page);
      const { apiContext, afterAction } = await getApiContext(page);
      const glossary = new Glossary(`PwStatusDecision${uuid()}`);
      const term = new GlossaryTerm(glossary, undefined, `NetRevenue${uuid()}`);
      const termStatus = async () =>
        (
          await okJson<{ entityStatus?: string }>(
            await apiContext.get(
              `/api/v1/glossaryTerms/${term.responseData.id}`
            ),
            'glossaryTerm'
          )
        ).entityStatus;

      try {
        await glossary.create(apiContext);
        await term.create(apiContext);
        await expect.poll(termStatus, { timeout: 60_000 }).toBe('Approved');

        await test.step('the reviewer approves the term', async () => {
          // A reviewer added to an approved term sends it back for review.
          await okJson(
            await apiContext.patch(
              `/api/v1/glossaryTerms/${term.responseData.id}`,
              {
                data: [
                  {
                    op: 'add',
                    path: '/reviewers',
                    value: [{ id: reviewer.id, type: 'user' }],
                  },
                ],
                headers: { 'Content-Type': 'application/json-patch+json' },
              }
            ),
            'addReviewer'
          );
          await expect.poll(termStatus, { timeout: 60_000 }).toBe('In Review');
          const termLink = `<#E::glossaryTerm::${term.responseData.fullyQualifiedName}>`;
          await approveUntilDecided(
            dataConsumerPage,
            term.responseData.fullyQualifiedName,
            reviewer.name,
            async () =>
              (
                await runsOf(apiContext, termLink)
              ).some(({ variables }) => variables?.approvals?.length)
          );
          await expect.poll(termStatus, { timeout: 60_000 }).toBe('Approved');
        });

        await test.step('hovering the status names the reviewer', async () => {
          await page.goto(
            `/glossary/${encodeURIComponent(
              term.responseData.fullyQualifiedName
            )}`,
            { waitUntil: 'domcontentloaded' }
          );
          await waitForAllLoadersToDisappear(page);
          // The status explanation is a tooltip, which opens on hover only after React Aria has
          // seen the pointer move.
          await page.mouse.move(10, 10);
          await page.getByTestId('entity-status-badge-trigger').hover();

          await expect(
            page.getByTestId('entity-status-decision-outcome')
          ).toHaveText(`Approved by ${reviewer.name}`);
          await expect(
            page.getByTestId('entity-status-decision-detail')
          ).not.toBeEmpty();
        });
      } finally {
        await glossary.delete(apiContext);
        await afterAction();
      }
    });
  }
);
