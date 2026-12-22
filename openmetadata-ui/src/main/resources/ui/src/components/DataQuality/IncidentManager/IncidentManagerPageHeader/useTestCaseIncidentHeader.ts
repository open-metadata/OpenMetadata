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
import { useQueryClient } from '@tanstack/react-query';
import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import { first, isEmpty, isUndefined, last } from 'lodash';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { EntityType } from '../../../../enums/entity.enum';
import { ResourceEntity } from '../../../../enums/permissions.enum';
import { Operation } from '../../../../generated/entity/policies/policy';
import {
  ChangeDescription,
  EntityReference,
  TestCase,
} from '../../../../generated/tests/testCase';
import {
  Severities,
  TestCaseResolutionStatus,
  TestCaseResolutionStatusTypes,
} from '../../../../generated/tests/testCaseResolutionStatus';
import { useEntityPermissions } from '../../../../hooks/useEntityPermissions/useEntityPermissions';
import { useEntityRules } from '../../../../hooks/useEntityRules';
import {
  getIncidentStateId,
  useIncidentHistory,
} from '../../../../hooks/useIncidentHistory';
import { useTestCaseStore } from '../../../../pages/IncidentManager/IncidentManagerDetailPage/useTestCase.store';
import {
  getIncidentTaskByStateId,
  getListTestCaseIncidentByStateId,
  IncidentTransitionId,
  INCIDENT_TRANSITION_ID,
  Task,
  transitionIncident,
  updateTestCaseIncidentById,
} from '../../../../rest/incidentManagerAPI';
import type { ResolveTask } from '../../../../rest/tasksAPI';
import { updateTestCaseById } from '../../../../rest/testAPI';
import { getColumnNameFromEntityLink } from '../../../../utils/EntityPureUtils';
import { getCommonExtraInfoForVersionDetails } from '../../../../utils/EntityVersionUtilsPure';
import { getEntityFQN } from '../../../../utils/FeedUtilsPure';
import observabilityRouterClassBase from '../../../../utils/ObservabilityRouterClassBase';
import { getDerivedPermissionFlags } from '../../../../utils/PermissionDerivation';
import { DEFAULT_ENTITY_PERMISSION } from '../../../../utils/PermissionsUtils';
import { isLaterUpdate } from '../../../../utils/TaskListPureUtils';
import { getTaskDisplayId } from '../../../../utils/TaskNavigationUtils';
import { showErrorToast } from '../../../../utils/ToastUtils';
import { useRequiredParams } from '../../../../utils/useRequiredParams';
import { useFeedActions } from '../../../ActivityFeed/ActivityFeedProvider/useFeedActions';
import { TASK_ABOUT_ENTITY_QUERY_KEY } from '../../../discovery/personal-space/InboxPage/useTaskAboutEntity';

export interface UseTestCaseIncidentHeaderProps {
  fetchTaskCount: () => void;
  isVersionPage?: boolean;
}

export interface TaskLinkInfo {
  path: string;
  label: string;
}

export interface UseTestCaseIncidentHeaderResult {
  testCaseData: TestCase | undefined;
  incidentTask: Task | null;
  testCaseStatusData: TestCaseResolutionStatus | undefined;
  isLoading: boolean;
  taskLinkInfo: TaskLinkInfo | null;
  ownerDisplayName:
    | ReturnType<typeof getCommonExtraInfoForVersionDetails>['ownerDisplayName']
    | undefined;
  ownerRef:
    | ReturnType<typeof getCommonExtraInfoForVersionDetails>['ownerRef']
    | undefined;
  columnName: string | null;
  tableFqn: string;
  dimensionKey: string | undefined;
  hasEditStatusPermission: boolean | undefined;
  hasEditOwnerPermission: boolean | undefined;
  hasEditDomainPermission: boolean;
  canAddMultipleUserOwners: boolean;
  canAddMultipleTeamOwner: boolean;
  handleSeverityUpdate: (severity?: Severities) => Promise<void>;
  handleAssigneeUpdate: (assignee?: EntityReference[]) => Promise<void>;
  handleAcknowledgeIncident: () => Promise<void>;
  handleDomainUpdate: (
    selectedDomain: EntityReference | EntityReference[]
  ) => Promise<void>;
  onIncidentStatusUpdate: (data: TestCaseResolutionStatus) => void;
}

/**
 * Status a transition leaves the incident in, for reflecting a transition the
 * server applied when reading the new status back fails. Only transitions whose
 * every displayed field is derivable belong here: `ack` changes nothing but the
 * type, whereas `assign` also sets an assignee that lives on the status the
 * read-back would have returned.
 */
/** A transition this hook drives always names its edge. */
type IncidentTransitionRequest = Omit<ResolveTask, 'transitionId'> & {
  transitionId: IncidentTransitionId;
};

const TRANSITION_RESULT_STATUS: Partial<
  Record<IncidentTransitionId, TestCaseResolutionStatusTypes>
> = {
  [INCIDENT_TRANSITION_ID.Ack]: TestCaseResolutionStatusTypes.ACK,
};

/**
 * Incident-context data + handlers for the test-case details strip
 * (owner / incident / status / assignee / severity / table / test type).
 * Shared by the OSS antd renderer (IncidentManagerPageHeader) and the
 * AskCollate AI strip — each renderer only lays the fields out.
 */
export const useTestCaseIncidentHeader = ({
  fetchTaskCount,
  isVersionPage = false,
}: UseTestCaseIncidentHeaderProps): UseTestCaseIncidentHeaderResult => {
  const { entityRules } = useEntityRules(EntityType.TABLE);
  const [incidentTask, setIncidentTask] = useState<Task | null>(null);
  const [testCaseStatusData, setTestCaseStatusData] =
    useState<TestCaseResolutionStatus>();
  const [isLoading, setIsLoading] = useState(true);
  const {
    testCase: testCaseData,
    testCasePermission,
    mergeTestCase,
  } = useTestCaseStore();

  const isDeleted = Boolean(testCaseData?.deleted);

  const { dimensionKey } = useRequiredParams<{
    fqn: string;
    dimensionKey?: string;
  }>();
  const queryClient = useQueryClient();
  const { fetchUpdatedTask } = useFeedActions();
  const incidentTaskId = incidentTask?.id;
  const incidentStateId = getIncidentStateId(incidentTask ?? undefined);
  // Read only: the history reaches this cache through addStatuses, from this
  // hook's own transitions and the incident tab's.
  const { statuses: testCaseResolutionStatus, addStatuses } =
    useIncidentHistory(incidentStateId, false);

  const publishIncidentStatus = useCallback(
    (status: TestCaseResolutionStatus) => {
      addStatuses([status]);
      // The open task panel reads severity and history from this query. A
      // severity edit leaves the task untouched, so refetching it is not enough.
      void queryClient.invalidateQueries({
        queryKey: [TASK_ABOUT_ENTITY_QUERY_KEY],
      });
      if (incidentTaskId) {
        void fetchUpdatedTask(incidentTaskId);
      }
    },
    [addStatuses, fetchUpdatedTask, incidentTaskId, queryClient]
  );

  const { ownerDisplayName, ownerRef } = useMemo(() => {
    // Owner diff styling belongs to the version page only; the live page
    // renders owners plainly even when the entity carries a
    // changeDescription (e.g. right after an owner update).
    if (!isVersionPage) {
      return { ownerDisplayName: undefined, ownerRef: undefined };
    }

    return getCommonExtraInfoForVersionDetails(
      testCaseData?.changeDescription as ChangeDescription,
      testCaseData?.owners
    );
  }, [isVersionPage, testCaseData?.changeDescription, testCaseData?.owners]);

  const columnName = useMemo(() => {
    const isColumn = testCaseData?.entityLink.includes('::columns::');
    if (isColumn) {
      const name = getColumnNameFromEntityLink(testCaseData?.entityLink ?? '');

      return name;
    }

    return null;
  }, [testCaseData]);

  const tableFqn = useMemo(
    () => getEntityFQN(testCaseData?.entityLink ?? ''),
    [testCaseData]
  );

  // The incident APIs also accept EditTests/EditAll on the table under test
  // (TestCaseResolutionStatusResource.buildEditAuthRequests), a grant the test
  // case permission never reflects.
  const { permissions: tablePermission } = useEntityPermissions(
    ResourceEntity.TABLE,
    tableFqn,
    { enabled: Boolean(tableFqn) && !isVersionPage && !isDeleted }
  );

  const handleSeverityUpdate = async (severity?: Severities) => {
    if (isDeleted || isUndefined(testCaseStatusData)) {
      return;
    }

    const updatedData = { ...testCaseStatusData, severity };
    const patch = compare(testCaseStatusData, updatedData);
    try {
      await updateTestCaseIncidentById(testCaseStatusData.id ?? '', patch);
      setTestCaseStatusData(updatedData);
      publishIncidentStatus(updatedData);
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };

  const onIncidentStatusUpdate = useCallback(
    (data: TestCaseResolutionStatus) => {
      setTestCaseStatusData(data);
      publishIncidentStatus(data);
    },
    [publishIncidentStatus]
  );

  // The task transition returns the task, not the resolution status the header
  // renders, so the new status is read back before it is published.
  const applyIncidentTransition = useCallback(
    async (request: IncidentTransitionRequest) => {
      if (isDeleted || isUndefined(testCaseStatusData)) {
        return;
      }

      const taskId = testCaseStatusData.stateId;
      if (!taskId) {
        return;
      }

      try {
        await transitionIncident(taskId, request);
      } catch (error) {
        showErrorToast(error as AxiosError);

        return;
      }

      // The transition already landed, so the header must move off the old
      // status even when the read-back fails - leaving it on the previous one
      // would invite the user to repeat a transition the server has applied.
      let latest: TestCaseResolutionStatus | undefined;
      try {
        const refreshed = await getListTestCaseIncidentByStateId(taskId, {
          limit: 1,
        });
        latest = refreshed?.data?.[0];
      } catch (error) {
        showErrorToast(error as AxiosError);
      }

      const transitionResult = TRANSITION_RESULT_STATUS[request.transitionId];

      if (latest) {
        onIncidentStatusUpdate(latest);
      } else if (transitionResult) {
        onIncidentStatusUpdate({
          ...testCaseStatusData,
          testCaseResolutionStatusType: transitionResult,
        });
      }
    },
    [isDeleted, testCaseStatusData, onIncidentStatusUpdate]
  );

  const handleAssigneeUpdate = useCallback(
    async (assignee?: EntityReference[]) => {
      const assigneeData = assignee?.[0];
      const transitionId =
        testCaseStatusData?.testCaseResolutionStatusType ===
        TestCaseResolutionStatusTypes.Assigned
          ? INCIDENT_TRANSITION_ID.Reassign
          : INCIDENT_TRANSITION_ID.Assign;

      await applyIncidentTransition({
        transitionId,
        payload: assigneeData
          ? {
              assignees: [
                {
                  id: assigneeData.id,
                  type: assigneeData.type ?? 'user',
                  name: assigneeData.name,
                  fullyQualifiedName:
                    assigneeData.fullyQualifiedName ?? assigneeData.name,
                  displayName: assigneeData.displayName,
                },
              ],
            }
          : undefined,
      });
    },
    [testCaseStatusData?.testCaseResolutionStatusType, applyIncidentTransition]
  );

  const handleAcknowledgeIncident = useCallback(
    () => applyIncidentTransition({ transitionId: INCIDENT_TRANSITION_ID.Ack }),
    [applyIncidentTransition]
  );

  const fetchTestCaseResolution = async (id: string) => {
    try {
      const { data } = await getListTestCaseIncidentByStateId(id, { limit: 1 });

      return first(data);
    } catch {
      return undefined;
    }
  };

  const fetchIncidentTask = async (stateId: string) => {
    try {
      return await getIncidentTaskByStateId(stateId);
    } catch {
      return null;
    }
  };

  useEffect(() => {
    const status = last(testCaseResolutionStatus);

    // A migrated incident's newer statuses carry the task id, its older ones the
    // payload's state id; both belong to this incident.
    if (
      status?.stateId &&
      [incidentStateId, incidentTaskId].includes(status.stateId)
    ) {
      // The history is a cache. After a change made elsewhere it can be older
      // than the status this hook fetched, which then stands. A severity edit
      // moves only updatedAt.
      setTestCaseStatusData((current) =>
        isLaterUpdate(
          current?.updatedAt ?? current?.timestamp,
          status.updatedAt ?? status.timestamp
        )
          ? current
          : status
      );
      // Refresh the open-task count on any transition: resolving closes a task and
      // reopening opens one, so gating on Resolved left the tab badge stale after reopen.
      fetchTaskCount();
    }
  }, [
    testCaseResolutionStatus,
    incidentStateId,
    incidentTaskId,
    fetchTaskCount,
  ]);

  useEffect(() => {
    const inlineStatus = testCaseData?.incidentStatus;
    const resolvedStatus =
      inlineStatus?.testCaseResolutionStatusType ===
      TestCaseResolutionStatusTypes.Resolved
        ? inlineStatus
        : undefined;
    const incidentId = testCaseData?.incidentId;
    const stateId = incidentId ?? resolvedStatus?.stateId;

    if (!stateId) {
      setTestCaseStatusData(undefined);
      setIncidentTask(null);
      setIsLoading(false);

      return;
    }

    // Guard against a stale response landing after the test case changed:
    // both fetches below resolve asynchronously, so the cleanup flips `active`
    // and the late writer is dropped instead of showing the prior incident.
    let active = true;
    setIsLoading(true);

    Promise.all([
      incidentId
        ? fetchTestCaseResolution(incidentId)
        : Promise.resolve(resolvedStatus),
      fetchIncidentTask(stateId),
    ])
      .then(([status, task]) => {
        if (active) {
          setTestCaseStatusData(status);
          setIncidentTask(task);
        }
      })
      .finally(() => {
        if (active) {
          setIsLoading(false);
        }
      });

    return () => {
      active = false;
    };
  }, [testCaseData?.incidentId, testCaseData?.incidentStatus]);

  const handleDomainUpdate = async (
    selectedDomain: EntityReference | EntityReference[]
  ) => {
    if (!testCaseData || isDeleted) {
      return;
    }

    let domains: EntityReference[] = [];
    if (Array.isArray(selectedDomain)) {
      domains = selectedDomain;
    } else if (!isEmpty(selectedDomain)) {
      domains = [selectedDomain];
    }

    const patch = compare(testCaseData, { ...testCaseData, domains });
    if (patch.length && testCaseData.id) {
      try {
        const updated = await updateTestCaseById(testCaseData.id, patch);
        mergeTestCase(updated);
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    }
  };

  const { hasEditStatusPermission, hasEditOwnerPermission } = useMemo(() => {
    return isVersionPage || isDeleted
      ? {
          hasEditStatusPermission: false,
          hasEditOwnerPermission: false,
        }
      : {
          hasEditStatusPermission:
            (testCasePermission &&
              getDerivedPermissionFlags(testCasePermission).canEditStatus) ||
            getDerivedPermissionFlags(tablePermission).can(Operation.EditTests),
          hasEditOwnerPermission:
            testCasePermission &&
            getDerivedPermissionFlags(testCasePermission).canEditOwners,
        };
  }, [testCasePermission, tablePermission, isVersionPage, isDeleted]);

  const taskLinkInfo = useMemo(
    () =>
      incidentTask
        ? {
            path: observabilityRouterClassBase.getIncidentTaskPath(
              incidentTask,
              testCaseData?.fullyQualifiedName
            ),
            label: `#${getTaskDisplayId(incidentTask.taskId)}`,
          }
        : null,
    [incidentTask, testCaseData?.fullyQualifiedName]
  );

  return {
    testCaseData,
    incidentTask,
    testCaseStatusData,
    isLoading,
    taskLinkInfo,
    ownerDisplayName,
    ownerRef,
    columnName,
    tableFqn,
    dimensionKey,
    hasEditStatusPermission,
    hasEditOwnerPermission,
    // testCasePermission is undefined until the store's fetch-owner populates it (out of
    // this file's scope); DEFAULT_ENTITY_PERMISSION (all-false) reproduces the old
    // undefined/absent-is-false behavior. canEditDomains reads EditDomains, falling back
    // to EditAll, to match how the server authorizes a domain change.
    hasEditDomainPermission:
      !isVersionPage &&
      getDerivedPermissionFlags(
        testCasePermission ?? DEFAULT_ENTITY_PERMISSION,
        isDeleted
      ).canEditDomains,
    canAddMultipleUserOwners: entityRules.canAddMultipleUserOwners,
    canAddMultipleTeamOwner: entityRules.canAddMultipleTeamOwner,
    handleSeverityUpdate,
    handleAssigneeUpdate,
    handleAcknowledgeIncident,
    handleDomainUpdate,
    onIncidentStatusUpdate,
  };
};
