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
import type { TFunction } from 'i18next';
import { compact, pick } from 'lodash';
import { DEFAULT_PIPELINE_TIMEZONE } from '../../../constants/Schedular.constants';
import { EntityType } from '../../../enums/entity.enum';
import { App, ScheduleType } from '../../../generated/entity/applications/app';
import {
  AppRunRecord,
  Status as AppRunStatus,
} from '../../../generated/entity/applications/appRunRecord';
import type { Page } from '../../../generated/entity/data/page';
import { AnnouncementStatus } from '../../../generated/entity/feed/announcement';
import { ResourceDifficulty } from '../../../generated/entity/learning/learningResource';
import {
  Task,
  TaskPriority,
  TaskStatus,
} from '../../../generated/entity/tasks/task';
import { Include } from '../../../generated/type/include';
import {
  AnnouncementEntity,
  getAnnouncementByName,
} from '../../../rest/announcementsAPI';
import { getApplicationRuns } from '../../../rest/applicationAPI';
import {
  getLearningResourceByName,
  LearningResource,
} from '../../../rest/learningResourceAPI';
import { getTaskByTaskId } from '../../../rest/tasksAPI';
import {
  ANNOUNCEMENT_STATUS_LABEL_KEYS,
  getAnnouncementStatus,
} from '../../AnnouncementsUtils';
import {
  getAppCronExpression,
  getAppScheduleTimezone,
} from '../../ApplicationUtils';
import {
  ensureCronstrueLoaded,
  formatDate,
  getCronDescription,
  getRelativeTime,
  withScheduleTimezone,
} from '../../date-time/DateTimeUtils';
import { getEntityName } from '../../EntityNameUtils';
import { getEntityFQN } from '../../FeedUtilsPure';
import { getNameFromFQN } from '../../FqnUtils';
import { getTaskAboutPath, resolveTaskLink } from '../../TaskNavigationUtils';
import {
  formatEffectiveRange,
  getGovernanceHoverCardView,
  getPeopleRow,
} from './governanceHoverCard.configs';
import type {
  HoverCardBadge,
  HoverCardConfig,
  HoverCardStatus,
} from './hoverCard.types';
import {
  getMappedStatus,
  getTextRows,
  StatusPresentation,
  toPill,
} from './hoverCard.utils';
import { getRoutedViewMoreHref } from './hoverCardViewMore.utils';

// ---------------------------------------------------------------------- app

// The labels the ingestion card gives a pipeline's last run.
const APP_RUN_STATUS: Record<AppRunStatus, StatusPresentation> = {
  [AppRunStatus.Success]: {
    status: 'success',
    labelKey: 'label.last-run-succeeded',
  },
  [AppRunStatus.Completed]: {
    status: 'success',
    labelKey: 'label.last-run-succeeded',
  },
  [AppRunStatus.Failed]: { status: 'error', labelKey: 'label.last-run-failed' },
  [AppRunStatus.ActiveError]: {
    status: 'error',
    labelKey: 'label.last-run-failed',
  },
  [AppRunStatus.Running]: { status: 'brand', labelKey: 'label.running' },
  [AppRunStatus.Started]: { status: 'brand', labelKey: 'label.running' },
  [AppRunStatus.Active]: { status: 'brand', labelKey: 'label.running' },
  [AppRunStatus.StopInProgress]: {
    status: 'brand',
    labelKey: 'label.running',
  },
  [AppRunStatus.Pending]: {
    status: 'gray',
    labelKey: 'label.last-run-pending',
  },
  [AppRunStatus.Stopped]: {
    status: 'gray',
    labelKey: 'label.last-run-stopped',
  },
};

/** The last run, else "Enabled" for an app that has never run. */
export const getAppRunStatus = (
  run: AppRunRecord | undefined,
  t: TFunction
): HoverCardStatus =>
  getMappedStatus(
    APP_RUN_STATUS,
    run?.status,
    t,
    run?.startTime ?? run?.timestamp
  ) ?? { status: 'success', label: t('label.enabled') };

// What an app without a cron runs on; one with no schedule shows no pill.
const SCHEDULE_TYPE_LABEL_KEY: Partial<Record<ScheduleType, string>> = {
  [ScheduleType.Live]: 'label.live',
  [ScheduleType.OnlyManual]: 'label.manual',
  [ScheduleType.Scheduled]: 'label.scheduled',
  [ScheduleType.ScheduledOrManual]: 'label.scheduled',
};

const getScheduleTypeLabel = (app: App, t: TFunction) => {
  const key = SCHEDULE_TYPE_LABEL_KEY[app.scheduleType];

  return key ? t(key) : undefined;
};

export const APP_HOVER_CARD_CONFIG: HoverCardConfig<App> = {
  fields: '',
  toCard: (app, fqn, t) => ({
    ...getGovernanceHoverCardView(app, EntityType.APPLICATION, fqn, t, {
      // An enabled app's status is its last run, which the live fact reads.
      status:
        app.enabled === false
          ? { status: 'gray', label: t('label.disabled') }
          : undefined,
      pills: compact([
        // A cron is described by the live fact, once its parser has loaded.
        getAppCronExpression(app.appSchedule)
          ? undefined
          : toPill(
              'schedule',
              t('label.schedule'),
              getScheduleTypeLabel(app, t)
            ),
        toPill('agent', t('label.agent'), app.bot && getEntityName(app.bot)),
      ]),
      rows: getTextRows('developer', t('label.developer'), app.developer),
    }),
    appName: app.name,
  }),
  liveFacts: [
    {
      id: 'last-run',
      pills: () => [],
      // The run list, unlike runs/latest, gives an External app's pipeline run
      // as a run record and reads no logs.
      load: (app, _fqn, t) =>
        app.enabled === false
          ? null
          : getApplicationRuns(app.name, { limit: 1 }).then(({ data }) => ({
              status: getAppRunStatus(data[0], t),
            })),
    },
    {
      id: 'schedule',
      pills: (t) => [{ id: 'schedule', label: t('label.schedule') }],
      load: (app, _fqn, t) => {
        const cron = getAppCronExpression(app.appSchedule);

        return cron
          ? ensureCronstrueLoaded().then(() => ({
              pills: [
                toPill(
                  'schedule',
                  t('label.schedule'),
                  withScheduleTimezone(
                    getCronDescription(cron),
                    getAppScheduleTimezone(app.appSchedule) ??
                      DEFAULT_PIPELINE_TIMEZONE
                  )
                ),
              ],
            }))
          : null;
      },
    },
  ],
};

// --------------------------------------------------------------------- task

const TASK_STATUS: Record<TaskStatus, StatusPresentation> = {
  [TaskStatus.Open]: { status: 'warning', labelKey: 'label.open' },
  [TaskStatus.Pending]: { status: 'warning', labelKey: 'label.pending' },
  [TaskStatus.InProgress]: { status: 'brand', labelKey: 'label.in-progress' },
  [TaskStatus.Approved]: { status: 'success', labelKey: 'label.approved' },
  [TaskStatus.Granted]: { status: 'success', labelKey: 'label.granted' },
  [TaskStatus.Completed]: { status: 'success', labelKey: 'label.completed' },
  [TaskStatus.Rejected]: { status: 'error', labelKey: 'label.rejected' },
  [TaskStatus.Failed]: { status: 'error', labelKey: 'label.failed' },
  [TaskStatus.Cancelled]: { status: 'gray', labelKey: 'label.cancelled' },
  [TaskStatus.Expired]: { status: 'gray', labelKey: 'label.expired' },
  [TaskStatus.Revoked]: { status: 'gray', labelKey: 'label.revoked' },
  [TaskStatus.ManualRevoke]: { status: 'gray', labelKey: 'label.revoked' },
};

// Only a priority that needs attention takes a badge.
const TASK_PRIORITY_BADGE: Partial<
  Record<TaskPriority, Pick<HoverCardBadge, 'color'> & { labelKey: string }>
> = {
  [TaskPriority.Critical]: {
    color: 'error',
    labelKey: 'label.critical-priority',
  },
  [TaskPriority.High]: { color: 'warning', labelKey: 'label.high-priority' },
};

const OPEN_TASK_STATUSES = new Set<TaskStatus>([
  TaskStatus.Open,
  TaskStatus.Pending,
  TaskStatus.InProgress,
]);

const getTaskPriorityBadge = (
  task: Task,
  t: TFunction
): HoverCardBadge | undefined => {
  const badge = task.priority ? TASK_PRIORITY_BADGE[task.priority] : undefined;

  return (
    badge && { id: 'priority', label: t(badge.labelKey), color: badge.color }
  );
};

/** "Nov 28, 2026 · in 4 days", in the error tone once an open task is overdue. */
const getTaskDuePill = (task: Task, t: TFunction) => {
  const due = task.dueDate;
  const isOverdue =
    due !== undefined &&
    due < Date.now() &&
    OPEN_TASK_STATUSES.has(task.status);

  return toPill(
    'due',
    t('label.due'),
    due === undefined
      ? undefined
      : [formatDate(due), getRelativeTime(due)].join(' · '),
    isOverdue ? 'error' : undefined
  );
};

export const TASK_HOVER_CARD_CONFIG: HoverCardConfig<Task> = {
  fields: 'assignees,about',
  // A task is addressed by its id ("TASK-00019"), which is its FQN.
  fetch: (fqn, fields) =>
    getTaskByTaskId(fqn, { fields, include: Include.All }).then(
      (response) => response.data
    ),
  // A task opens on its asset's Tasks tab, so View more waits for the task.
  viewMoreHref: (_fqn, task) =>
    (task && resolveTaskLink(getTaskAboutPath(task, ''))) || undefined,
  toCard: (task, fqn, t) => ({
    ...getGovernanceHoverCardView(task, EntityType.TASK, fqn, t, {
      status: getMappedStatus(TASK_STATUS, task.status, t),
      pills: [
        getTaskDuePill(task, t),
        toPill(
          'about',
          t('label.about'),
          task.about && getEntityName(task.about)
        ),
      ],
      rows: [
        getPeopleRow('assignees', t('label.assignee-plural'), task.assignees),
      ],
    }),
    titleBadge: getTaskPriorityBadge(task, t),
  }),
};

// ------------------------------------------------------------- announcement

// The colours and labels the announcements drawer gives its status badge.
const ANNOUNCEMENT_STATUS: Record<AnnouncementStatus, StatusPresentation> = {
  [AnnouncementStatus.Active]: {
    status: 'success',
    labelKey: ANNOUNCEMENT_STATUS_LABEL_KEYS[AnnouncementStatus.Active],
  },
  [AnnouncementStatus.Scheduled]: {
    status: 'brand',
    labelKey: ANNOUNCEMENT_STATUS_LABEL_KEYS[AnnouncementStatus.Scheduled],
  },
  [AnnouncementStatus.Expired]: {
    status: 'gray',
    labelKey: ANNOUNCEMENT_STATUS_LABEL_KEYS[AnnouncementStatus.Expired],
  },
};

export const ANNOUNCEMENT_HOVER_CARD_CONFIG: HoverCardConfig<AnnouncementEntity> =
  {
    fields: '',
    fetch: (fqn) => getAnnouncementByName(fqn),
    viewMoreHref: getRoutedViewMoreHref(EntityType.ANNOUNCEMENT),
    toCard: (announcement, fqn, t) =>
      getGovernanceHoverCardView(
        announcement,
        EntityType.ANNOUNCEMENT,
        fqn,
        t,
        {
          // Recomputed from the window: the stored status goes stale when it closes.
          status: getMappedStatus(
            ANNOUNCEMENT_STATUS,
            getAnnouncementStatus(announcement),
            t
          ),
          pills: [
            toPill(
              'runs',
              t('label.run-plural'),
              formatEffectiveRange(
                announcement.startTime,
                announcement.endTime,
                { day: 'numeric', month: 'short' }
              )
            ),
            toPill(
              'about',
              t('label.about'),
              announcement.entityLink
                ? getNameFromFQN(getEntityFQN(announcement.entityLink))
                : undefined
            ),
          ],
        }
      ),
  };

// ----------------------------------------------------------- knowledge page

export const KNOWLEDGE_PAGE_HOVER_CARD_CONFIG: HoverCardConfig<Page> = {
  fields: 'childrenCount,relatedEntities,editors',
  toCard: (page, fqn, t) =>
    getGovernanceHoverCardView(page, EntityType.KNOWLEDGE_PAGE, fqn, t, {
      pills: [
        toPill('children', t('label.child-page-plural'), page.childrenCount),
        toPill(
          'related',
          t('label.related'),
          page.relatedEntities
            ? t('label.count-asset', { count: page.relatedEntities.length })
            : undefined
        ),
      ],
      rows: [getPeopleRow('editors', t('label.editor-plural'), page.editors)],
    }),
};

// -------------------------------------------------------- learning resource

const DIFFICULTY_LABEL_KEY: Record<`${ResourceDifficulty}`, string> = {
  [ResourceDifficulty.Intro]: 'label.intro',
  [ResourceDifficulty.Intermediate]: 'label.intermediate',
  [ResourceDifficulty.Advanced]: 'label.advanced',
};

const SECONDS_PER_MINUTE = 60;

/** "12 min"; a resource under a minute reads as one. */
const formatResourceDuration = (seconds: number | undefined, t: TFunction) =>
  seconds === undefined
    ? undefined
    : t('label.duration-in-minute', {
        duration: Math.max(1, Math.round(seconds / SECONDS_PER_MINUTE)),
      });

export const LEARNING_RESOURCE_HOVER_CARD_CONFIG: HoverCardConfig<LearningResource> =
  {
    fields: '',
    fetch: (fqn, fields) => getLearningResourceByName(fqn, { fields }),
    // A resource plays in a drawer on the page that lists it; it has no page.
    viewMoreHref: getRoutedViewMoreHref(EntityType.LEARNING_RESOURCE),
    toCard: (resource, fqn, t) =>
      getGovernanceHoverCardView(
        // The learning API types its tags and owners loosely; the card reads neither.
        pick(resource, [
          'name',
          'displayName',
          'description',
          'deleted',
          'updatedAt',
        ]),
        EntityType.LEARNING_RESOURCE,
        fqn,
        t,
        {
          pills: [
            toPill(
              'difficulty',
              t('label.difficulty'),
              resource.difficulty
                ? t(DIFFICULTY_LABEL_KEY[resource.difficulty])
                : undefined
            ),
            toPill(
              'duration',
              t('label.duration'),
              formatResourceDuration(resource.estimatedDuration, t)
            ),
            toPill('source', t('label.source'), resource.source?.provider),
          ],
        }
      ),
  };
