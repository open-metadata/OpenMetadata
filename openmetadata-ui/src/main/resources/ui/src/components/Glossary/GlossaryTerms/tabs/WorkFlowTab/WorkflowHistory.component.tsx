/*
 *  Copyright 2024 Collate.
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
import { Box, Card, Typography } from '@openmetadata/ui-core-components';
import {
  CheckCircle02,
  ClockRewind,
} from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { isEmpty } from 'lodash';
import {
  memo,
  ReactNode,
  useCallback,
  useEffect,
  useMemo,
  useState,
} from 'react';
import { Button as AriaButton } from 'react-aria-components';
import { useTranslation } from 'react-i18next';
import {
  EntityStatus,
  GlossaryTerm,
} from '../../../../../generated/entity/data/glossaryTerm';
import { ApprovalOutcome } from '../../../../../generated/governance/workflows/approvalOutcome';
import {
  WorkflowInstanceState,
  WorkflowStatus,
} from '../../../../../generated/governance/workflows/workflowInstanceState';
import {
  getCurrentMillis,
  getEpochMillisForPastDays,
  getShortRelativeTime,
} from '../../../../../utils/date-time/DateTimeUtils';
import { getEntityName } from '../../../../../utils/EntityNameUtils';
import { createGlossaryTermEntityLink } from '../../../../../utils/GlossaryTerm/GlossaryTermReferenceUtils';
import { showErrorToast } from '../../../../../utils/ToastUtils';
import {
  getApprovalOutcomeMessage,
  getLatestApprovalOutcome,
} from '../../../../../utils/WorkflowApprovalOutcomeUtils';
import NoDataPlaceholder from '../../../../common/EmptyPlaceholder/NoDataPlaceholder';
import Loader from '../../../../common/Loader/Loader';
import { useGenericContext } from '../../../../Customization/GenericProvider/GenericContext';
import { getLatestWorkflowRun } from './WorkflowHistory.utils';

interface WorkflowHistoryProps {
  glossaryTerm?: GlossaryTerm;
}

interface WorkflowHistoryContainerProps {
  isWidget: boolean;
  className?: string;
  children: ReactNode;
  'data-testid'?: string;
}

// The right-panel widget is a card of its own; inside the status popover the
// popover already is the surface, so the content renders bare.
const WorkflowHistoryContainer = ({
  isWidget,
  className,
  children,
  'data-testid': dataTestId,
}: WorkflowHistoryContainerProps) =>
  isWidget ? (
    <Card
      className={classNames('tw:w-full tw:px-5 tw:pt-4.5 tw:pb-3', className)}
      data-testid={dataTestId}
      size="sm">
      {children}
    </Card>
  ) : (
    <div
      className={classNames('tw:flex tw:min-h-0 tw:flex-col', className)}
      data-testid={dataTestId}>
      {children}
    </div>
  );

const WorkflowHistory = memo(
  ({ glossaryTerm: propGlossaryTerm }: WorkflowHistoryProps) => {
    const { t } = useTranslation();
    const { data: contextGlossaryTerm } = useGenericContext<GlossaryTerm>();

    // Use prop if provided, otherwise fall back to context
    const glossaryTerm = propGlossaryTerm || contextGlossaryTerm;

    const [workflowHistory, setWorkflowHistory] = useState<
      WorkflowInstanceState[]
    >([]);
    const [workflowName, setWorkflowName] = useState('');
    const [approvals, setApprovals] = useState<ApprovalOutcome[]>([]);
    const [isLoading, setIsLoading] = useState(false);

    // Collapse only when status is approved
    const initialCollapseState = useMemo(() => {
      const status = glossaryTerm?.entityStatus ?? EntityStatus.Approved;

      return status === EntityStatus.Approved && !propGlossaryTerm;
    }, [glossaryTerm?.entityStatus]);

    const [isCollapsed, setIsCollapsed] = useState(initialCollapseState);

    const toggleCollapse = useCallback(() => {
      setIsCollapsed((prev) => !prev);
    }, []);

    const fetchWorkflowHistory = useCallback(async () => {
      if (!glossaryTerm?.fullyQualifiedName) {
        return;
      }

      setIsLoading(true);
      try {
        const timeRange = {
          startTs: getEpochMillisForPastDays(180),
          endTs: getCurrentMillis(),
        };
        const entityLink = createGlossaryTermEntityLink(
          glossaryTerm.fullyQualifiedName
        );

        const latestRun = await getLatestWorkflowRun(entityLink, timeRange);

        setWorkflowName(getEntityName(latestRun?.definition));
        setWorkflowHistory(latestRun?.states ?? []);
        setApprovals(latestRun?.approvals ?? []);
      } catch (error) {
        showErrorToast(error as string);
        setWorkflowName('');
        setWorkflowHistory([]);
        setApprovals([]);
      } finally {
        setIsLoading(false);
      }
    }, [glossaryTerm?.fullyQualifiedName]);

    useEffect(() => {
      fetchWorkflowHistory();
    }, [fetchWorkflowHistory]);

    // Update collapsed state when glossary term status changes
    useEffect(() => {
      setIsCollapsed(initialCollapseState);
    }, [initialCollapseState]);

    const { completedSteps, totalSteps } = useMemo(() => {
      const completed = workflowHistory.filter(
        (item) => item.status === WorkflowStatus.Finished
      ).length;
      const total = workflowHistory.length;

      return {
        completedSteps: completed,
        totalSteps: total,
      };
    }, [workflowHistory]);

    const getStatusIcon = useCallback((status: string) => {
      switch (status) {
        case WorkflowStatus.Finished:
          return (
            <div className="completed-icon bedge-icon flex-center tw:rounded-full tw:bg-utility-brand-100 tw:p-1 tw:text-fg-brand-primary">
              <CheckCircle02 data-testid="completed-icon" size={10} />
            </div>
          );
        case WorkflowStatus.Running:
        case WorkflowStatus.Exception:
        case WorkflowStatus.Failure:
        default:
          return (
            <div className="pending-icon bedge-icon flex-center tw:rounded-full tw:bg-utility-orange-100 tw:p-1 tw:text-utility-error-600">
              <ClockRewind data-testid="pending-icon" size={12} />
            </div>
          );
      }
    }, []);

    const renderTimelineItem = useCallback(
      (item: WorkflowInstanceState) => {
        const approvalOutcome = getLatestApprovalOutcome(
          approvals,
          item.stage?.name
        );
        const message =
          approvalOutcome && getApprovalOutcomeMessage(approvalOutcome);

        return (
          <div
            className="timeline-container flex gap-2 w-full relative tw:group"
            key={item.id}>
            <div className="relative z-10">
              {getStatusIcon(item.status || 'RUNNING')}
            </div>
            <div className="horizontal-line tw:absolute tw:top-3 tw:-bottom-4.25 tw:left-2.25 tw:w-px tw:bg-utility-brand-100 tw:group-last:hidden" />
            <div className="d-flex flex-col w-full">
              <div className="stage-name font-medium tw:text-xs tw:text-secondary">
                {item.stage?.displayName ?? item.stage?.name}
              </div>
              {message && (
                <Typography
                  as="span"
                  color="secondary"
                  data-testid="workflow-history-approval-outcome"
                  size="text-xs">
                  {t(message.key, { user: message.users })}
                </Typography>
              )}
              <div className="stage-time tw:text-[10px] tw:text-quaternary">
                {getShortRelativeTime(item.timestamp)}
              </div>
            </div>
          </div>
        );
      },
      [approvals, getStatusIcon, t]
    );

    const workflowSteps = useMemo(
      () =>
        Array.from({ length: totalSteps }, (_, index) => (
          <div
            className={classNames(
              'workflow-step tw:h-2 tw:min-w-2 tw:flex-1 tw:rounded-sm tw:transition-colors tw:duration-200',
              index < completedSteps
                ? 'completed tw:bg-brand-solid'
                : 'pending tw:bg-utility-gray-200'
            )}
            key={index}
          />
        )),
      [totalSteps, completedSteps]
    );

    const workflowContent = useMemo(() => {
      const workflowHistoryLabel = t('label.workflow-history');
      const isWidget = !propGlossaryTerm;

      if (isLoading) {
        return (
          <WorkflowHistoryContainer
            className="flex-center h-40"
            isWidget={isWidget}>
            <Loader size="small" />
          </WorkflowHistoryContainer>
        );
      }

      if (isEmpty(workflowHistory)) {
        return (
          <WorkflowHistoryContainer
            data-testid="workflow-history-empty"
            isWidget={isWidget}>
            <Box direction="col" gap={1}>
              <Typography
                as="span"
                color="quaternary"
                size="text-sm"
                weight="semibold">
                {workflowHistoryLabel}
              </Typography>
              <NoDataPlaceholder
                size="sm"
                title={t('label.no-entity-found', {
                  entity: workflowHistoryLabel,
                })}
              />
            </Box>
          </WorkflowHistoryContainer>
        );
      }

      return (
        <WorkflowHistoryContainer
          className="workflow-history-widget"
          data-testid="workflow-history-widget"
          isWidget={isWidget}>
          <AriaButton
            aria-expanded={!isCollapsed}
            aria-label={workflowHistoryLabel}
            className="tw:flex tw:w-full tw:cursor-pointer tw:flex-col tw:gap-2 tw:rounded-md tw:text-left tw:outline-focus-ring tw:focus-visible:outline-2"
            onPress={toggleCollapse}>
            <Box
              align="center"
              className="workflow-header tw:mb-4 tw:flex tw:w-full tw:items-center tw:justify-between"
              gap={2}
              justify="between">
              <Box className="tw:min-w-0" direction="col">
                <Typography
                  as="span"
                  className="tw:text-primary"
                  size="text-sm"
                  weight="medium">
                  {workflowHistoryLabel}
                </Typography>
                {workflowName && (
                  <Typography
                    as="span"
                    className="tw:truncate tw:text-tertiary"
                    data-testid="workflow-history-workflow-name"
                    size="text-xs"
                    title={workflowName}>
                    {workflowName}
                  </Typography>
                )}
              </Box>
              <Typography
                as="span"
                className="tw:shrink-0 tw:text-tertiary"
                size="text-sm">
                {completedSteps}/{totalSteps}
              </Typography>
            </Box>
            <div className="workflow-progress tw:mb-5 tw:w-full">
              <div className="workflow-steps tw:flex tw:items-center tw:gap-1">
                {workflowSteps}
              </div>
            </div>
          </AriaButton>
          {!isCollapsed && (
            <div
              className={classNames(
                'workflow-timeline flex flex-col tw:gap-3',
                {
                  'tw:min-h-0 tw:overflow-y-auto': !isWidget,
                }
              )}>
              {workflowHistory.map(renderTimelineItem)}
            </div>
          )}
        </WorkflowHistoryContainer>
      );
    }, [
      isLoading,
      workflowHistory,
      workflowName,
      completedSteps,
      totalSteps,
      workflowSteps,
      renderTimelineItem,
      propGlossaryTerm,
      isCollapsed,
      toggleCollapse,
    ]);

    return workflowContent;
  }
);

export default WorkflowHistory;
