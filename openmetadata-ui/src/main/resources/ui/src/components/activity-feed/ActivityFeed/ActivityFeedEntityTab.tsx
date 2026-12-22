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
import React, { useCallback, useEffect, useState } from 'react';
import { useLocation, useNavigate, useParams } from 'react-router-dom';
import { EntityTabs } from '../../../enums/entity.enum';
import { getTaskById } from '../../../rest/tasksAPI';
import EntityLink from '../../../utils/EntityLink';
import entityUtilClassBase from '../../../utils/EntityUtilClassBase';
import {
  ActivityFeedTabProps,
  ActivityFeedTabs,
} from '../../ActivityFeed/ActivityFeedTab/ActivityFeedTab.interface';
import { isTaskAboutEntity } from '../../ActivityFeed/ActivityFeedTab/ActivityFeedTab.utils';
import Loader from '../../common/Loader/Loader';
import { useLinkedTaskId } from '../../discovery/personal-space/InboxPage/useLinkedTaskId';
import { INBOX_TASK_ID_PARAM } from '../../discovery/personal-space/personalSpace.constants';
import ActivityFeed, { ActivityFeedView } from './ActivityFeed';
import { useActivityDatePresetParam } from './useActivityDatePresetParam';
import { useTaskStatusParam } from './useTaskStatusParam';

export type ActivityFeedEntityTabProps = Pick<
  ActivityFeedTabProps,
  'onFeedUpdate' | 'onUpdateEntityDetails'
> & {
  // The entity the page shows, e.g. `<#E::table::fqn>`.
  entityLink: string;
};

/**
 * An entity page's Activity Feeds & Tasks tab in AI mode, where the new Inbox
 * lives: the Inbox's Activity and Tasks for the entity.
 */
const ActivityFeedEntityTab: React.FC<ActivityFeedEntityTabProps> = ({
  entityLink,
  onFeedUpdate,
  onUpdateEntityDetails,
}) => {
  const navigate = useNavigate();
  const { search } = useLocation();
  const { subTab } = useParams<{ subTab?: string }>();
  // In the URL, so the page's tab label counts the same Status and window.
  const [taskStatus, setTaskStatus] = useTaskStatusParam();
  const [dateRange, setDatePreset] = useActivityDatePresetParam();
  // The route names the view, as it does for today's tab, so a link to
  // …/activity_feed/tasks opens on Tasks and a switch can be shared.
  const view: ActivityFeedView =
    subTab === ActivityFeedTabs.TASKS ? 'tasks' : 'activity';

  // The task queue opens whatever `?taskId=` names, so a link to another
  // asset's task would show it inside this one. The queue mounts only once the
  // linked task proves to be about this entity; otherwise the link is dropped.
  const linkedTaskId = useLinkedTaskId();
  // Keyed by entity too: the same task id on another asset's page is checked again.
  const [verifiedLink, setVerifiedLink] = useState<string>();
  const linkKey = `${entityLink}|${linkedTaskId}`;
  const isVerifyingLinkedTask =
    view === 'tasks' && linkedTaskId !== undefined && verifiedLink !== linkKey;
  useEffect(() => {
    if (!isVerifyingLinkedTask || !linkedTaskId) {
      return undefined;
    }
    let isCurrent = true;
    const dropLink = () => {
      const params = new URLSearchParams(search);
      params.delete(INBOX_TASK_ID_PARAM);
      navigate({ search: params.toString() }, { replace: true });
    };
    getTaskById(linkedTaskId, { fields: 'about' })
      .then(({ data }) => {
        if (!isCurrent) {
          return;
        }
        if (
          isTaskAboutEntity(
            data,
            EntityLink.getEntityType(entityLink),
            EntityLink.getEntityFqn(entityLink)
          )
        ) {
          setVerifiedLink(linkKey);
        } else {
          dropLink();
        }
      })
      .catch(() => {
        if (isCurrent) {
          dropLink();
        }
      });

    return () => {
      isCurrent = false;
    };
  }, [
    isVerifyingLinkedTask,
    linkedTaskId,
    linkKey,
    entityLink,
    search,
    navigate,
  ]);

  const handleViewChange = useCallback(
    (next: ActivityFeedView) =>
      navigate(
        {
          pathname: entityUtilClassBase.getEntityLink(
            EntityLink.getEntityType(entityLink),
            EntityLink.getEntityFqn(entityLink),
            EntityTabs.ACTIVITY_FEED,
            next === 'tasks' ? ActivityFeedTabs.TASKS : ActivityFeedTabs.ALL
          ),
          // Keeps the Tasks Status across the switch.
          search,
        },
        { replace: true }
      ),
    [navigate, entityLink, search]
  );

  // A resolved task can change the entity (an approved description, a new
  // owner) and moves the tab's count.
  const handleTaskChange = useCallback(() => {
    onUpdateEntityDetails?.();
    onFeedUpdate();
  }, [onUpdateEntityDetails, onFeedUpdate]);

  if (isVerifyingLinkedTask) {
    return <Loader />;
  }

  return (
    <ActivityFeed
      dateRange={dateRange}
      entityLink={entityLink}
      taskStatus={taskStatus}
      view={view}
      onDatePresetChange={setDatePreset}
      onTaskChange={handleTaskChange}
      onTaskStatusChange={setTaskStatus}
      onViewChange={handleViewChange}
    />
  );
};

export default ActivityFeedEntityTab;
