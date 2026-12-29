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

import { useQuery } from '@tanstack/react-query';
import { last, sortBy } from 'lodash';
import { EntityType, TabSpecificField } from '../../../../enums/entity.enum';
import { LineageDirection } from '../../../../generated/api/lineage/lineageDirection';
import { Task } from '../../../../generated/entity/tasks/task';
import {
  TestCaseResolutionStatus,
  TestCaseResolutionStatusTypes,
} from '../../../../generated/tests/testCaseResolutionStatus';
import { getIncidentStateId } from '../../../../hooks/useIncidentHistory';
import { getListTestCaseIncidentByStateId } from '../../../../rest/incidentManagerAPI';
import { getLineageByEntityCount } from '../../../../rest/lineageAPI';
import { getTableDetailsByFQN } from '../../../../rest/tableAPI';
import { getTestCaseByFqn } from '../../../../rest/testAPI';
import { getEntityByFqnUtil } from '../../../../utils/EntityByFqnUtils';
import EntityLink from '../../../../utils/EntityLink';
import {
  isBatchApprovalTask,
  isOntologyReviewTask,
} from '../../../../utils/TaskUtils';
import { EntityUnion } from '../../../Explore/ExplorePage.interface';
import { TaskAboutEntity } from './taskDetail.types';
import {
  deriveTaskAboutEntity,
  resolveIncidentTestCaseFqn,
} from './taskDetail.utils';

export const TASK_ABOUT_ENTITY_QUERY_KEY = 'inbox-task-about-entity';
const ABOUT_STALE_TIME = 60_000;

// Owners come back for every entity type. Tags — and so the tier badge — only
// for the types whose fetch handler honours the requested fields: several
// (database, database schema, glossary term, domain, container) hardcode owners
// and drop the rest, so those assets simply render no tier. Columns and usage
// exist only on tables, and asking another handler for them can 400.
const COMMON_FIELDS = 'tags,owners';
const TABLE_FIELDS = 'tags,owners,columns,usageSummary';

interface TaskAboutTarget {
  fqn: string;
  entityType: string;
}

// An incident often names no `about`; its failing test case is then read off the
// description, which is still enough to show what failed and against what.
const getAboutTarget = (task?: Task): TaskAboutTarget | undefined => {
  // A batch approval is about its workflow definition, not a data asset: the
  // asset card's entity and lineage context does not apply to it.
  if (task && (isOntologyReviewTask(task) || isBatchApprovalTask(task))) {
    return undefined;
  }

  const fqn = task?.about?.fullyQualifiedName;
  const entityType = task?.about?.type;
  if (fqn && entityType) {
    return { fqn, entityType };
  }
  const testCaseFqn = task ? resolveIncidentTestCaseFqn(task) : '';

  return testCaseFqn.includes('.')
    ? { fqn: testCaseFqn, entityType: EntityType.TEST_CASE }
    : undefined;
};

const readIncidentStatuses = (stateId: string) =>
  getListTestCaseIncidentByStateId(stateId).then(({ data }) =>
    sortBy(data, 'timestamp')
  );

const isSameStep = (
  first?: TestCaseResolutionStatus,
  second?: TestCaseResolutionStatus
) =>
  first?.testCaseResolutionStatusType ===
    second?.testCaseResolutionStatusType &&
  first?.testCaseResolutionStatusDetails?.assignee?.id ===
    second?.testCaseResolutionStatusDetails?.assignee?.id;

// The upgrade restarts a migrated incident's workflow, which records a second
// New and then repeats the last old step (MigrationUtil v200,
// applyMigratedIncidentState). Neither is something a user did.
const dropReplayedSteps = (
  before: TestCaseResolutionStatus[],
  after: TestCaseResolutionStatus[]
) => {
  const opening =
    after[0]?.testCaseResolutionStatusType === TestCaseResolutionStatusTypes.New
      ? 1
      : 0;
  const replayed = isSameStep(after[opening], last(before)) ? 1 : 0;

  return after.slice(opening + replayed);
};

// The incident's status history, oldest first. It drives the timeline and the
// severity tile; a failed read just leaves both to what the task itself records.
// An incident migrated from a thread keeps its pre-upgrade records under the
// payload's state id, while the workflow files later ones under the task id, so
// both are read and joined. If either read fails, neither is shown: half a
// history would look complete.
const fetchIncidentStatuses = ([stateId, taskId]: string[]) =>
  Promise.all([
    readIncidentStatuses(stateId),
    taskId ? readIncidentStatuses(taskId) : [],
  ])
    .then(([before, after]) => ({
      // A severity edit lands on the newest record, a replayed one included.
      incidentSeverity: last([...before, ...after])?.severity,
      incidentStatuses: before.length
        ? [...before, ...dropReplayedSteps(before, after)]
        : after,
    }))
    .catch(() => undefined);

// A test case carries no tier of its own; the tier that matters is the tested
// table's. Needs the test case's entity link, so it follows that fetch.
const fetchTableTier = (tableFqn?: string) =>
  tableFqn
    ? getTableDetailsByFQN(tableFqn, { fields: TabSpecificField.TAGS })
        .then((table) => deriveTaskAboutEntity(table).tier)
        .catch(() => undefined)
    : Promise.resolve(undefined);

// The test case's own context: what it tests, and against which table.
// Fetched directly rather than through `getEntityByFqnUtil`, whose test-case
// handler asks for owners only and so never returns the test definition.
const fetchTestCaseContext = async (
  fqn: string,
  stateIds: string[]
): Promise<TaskAboutEntity> => {
  const [testCase, history] = await Promise.all([
    getTestCaseByFqn(fqn, {
      fields: [TabSpecificField.OWNERS, TabSpecificField.TEST_DEFINITION],
    }),
    stateIds.length ? fetchIncidentStatuses(stateIds) : undefined,
  ]);
  const testCaseTableFqn = testCase.entityLink
    ? EntityLink.getEntityFqn(testCase.entityLink)
    : undefined;

  return {
    ...deriveTaskAboutEntity(testCase),
    tier: await fetchTableTier(testCaseTableFqn),
    testCase,
    testCaseTableFqn,
    ...history,
  };
};

const fetchDownstreamCount = async ({
  fqn,
  entityType,
}: TaskAboutTarget): Promise<number | undefined> => {
  const response = await getLineageByEntityCount({
    fqn,
    entityType: entityType as EntityType,
    direction: LineageDirection.Downstream,
    nodeDepth: 1,
    from: 0,
    // Only the count is wanted; one node keeps the payload small.
    size: 1,
    include_pagination_info: true,
  });

  return response.paginationInfo?.totalDownstreamEntities;
};

export interface UseTaskAboutEntityResult {
  about?: TaskAboutEntity;
  isLoading: boolean;
}

/**
 * The about-entity context behind the detail pane's asset card: the entity
 * itself plus its downstream count, fetched in parallel and folded into the
 * shape the stat tiles read.
 *
 * Both legs are allowed to fail independently — a type with no fetch handler, a
 * lineage service that is unavailable, or an asset the viewer cannot read each
 * drop their own tiles rather than failing the pane. Called once by the panel
 * and passed down, so the card and its tiles never fetch for themselves.
 */
export const useTaskAboutEntity = (
  task?: Task,
  enabled = true
): UseTaskAboutEntityResult => {
  const target = enabled ? getAboutTarget(task) : undefined;

  const incidentStateId = getIncidentStateId(task);
  const historyIds = incidentStateId
    ? [...new Set([incidentStateId, task?.id ?? incidentStateId])]
    : [];
  const { data, isPending } = useQuery({
    // An incident's severity is per task, and two incidents can share a test
    // case, so the task keys those.
    queryKey: [
      TASK_ABOUT_ENTITY_QUERY_KEY,
      target?.entityType,
      target?.fqn,
      target?.entityType === EntityType.TEST_CASE
        ? historyIds.join()
        : undefined,
    ],
    enabled: Boolean(target),
    staleTime: ABOUT_STALE_TIME,
    queryFn: async () => {
      const { fqn, entityType } = target as TaskAboutTarget;
      // A test case has no lineage of its own; its tiles describe the test.
      if (entityType === EntityType.TEST_CASE) {
        return fetchTestCaseContext(fqn, historyIds);
      }
      const fields =
        entityType === EntityType.TABLE ? TABLE_FIELDS : COMMON_FIELDS;
      const [entity, downstream] = await Promise.allSettled([
        getEntityByFqnUtil(entityType, fqn, fields) ??
          Promise.resolve<EntityUnion | undefined>(undefined),
        fetchDownstreamCount({ fqn, entityType }),
      ]);

      return deriveTaskAboutEntity(
        entity.status === 'fulfilled' ? entity.value : undefined,
        downstream.status === 'fulfilled' ? downstream.value : undefined
      );
    },
  });

  // Only a first load shows skeletons; a background refetch keeps the cached
  // tiles. A disabled query (no target) stays pending, hence the guard.
  return { about: data, isLoading: Boolean(target) && isPending };
};
