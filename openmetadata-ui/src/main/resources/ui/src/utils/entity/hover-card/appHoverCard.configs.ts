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
import type { ContextCardPill } from '@openmetadata/ui-core-components';
import type { TFunction } from 'i18next';
import { compact, pick } from 'lodash';
import { EntityType } from '../../../enums/entity.enum';
import { App, ScheduleType } from '../../../generated/entity/applications/app';
import {
  AppRunRecord,
  Status as AppRunStatus,
} from '../../../generated/entity/applications/appRunRecord';
import type { Page } from '../../../generated/entity/data/page';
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
import { getLatestAppRun } from '../../../rest/applicationAPI';
import {
  getLearningResourceByName,
  LearningResource,
} from '../../../rest/learningResourceAPI';
import { getTaskByTaskId } from '../../../rest/tasksAPI';
import {
  ANNOUNCEMENT_STATUS_COLORS,
  ANNOUNCEMENT_STATUS_LABEL_KEYS,
  getAnnouncementStatus,
} from '../../AnnouncementsUtils';
import { getAppCronExpression } from '../../ApplicationUtils';
import {
  ensureCronstrueLoaded,
  formatDate,
  getCronDescription,
  getRelativeTime,
} from '../../date-time/DateTimeUtils';
import { getEntityName } from '../../EntityNameUtils';
import { getEntityFQN } from '../../FeedUtilsPure';
import { getNameFromFQN } from '../../FqnUtils';
import { getTaskAboutPath } from '../../TaskNavigationUtils';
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
import { getTextRows } from './hoverCard.utils';

interface StatusPresentation {
  status: HoverCardStatus['status'];
  labelKey: string;
}

const pill = (
  id: string,
  label: string,
  value: ContextCardPill['value'],
  tone?: ContextCardPill['tone']
): ContextCardPill => ({ id, label, value, tone });

const toStatus = (
  presentation: StatusPresentation | undefined,
  t: TFunction,
  time?: number
): HoverCardStatus | undefined =>
  presentation && {
    status: presentation.status,
    label: t(presentation.labelKey),
    time,
  };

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
  toStatus(
    run?.status ? APP_RUN_STATUS[run.status] : undefined,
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
          : pill('schedule', t('label.schedule'), getScheduleTypeLabel(app, t)),
        pill('agent', t('label.agent'), app.bot && getEntityName(app.bot)),
      ]),
      rows: getTextRows('developer', t('label.developer'), app.developer),
    }),
    appName: app.name,
  }),
  liveFacts: [
    {
      id: 'last-run',
      pills: () => [],
      load: (app, _fqn, t) =>
        app.enabled === false
          ? null
          : getLatestAppRun(app.name).then((run) => ({
              status: getAppRunStatus(run, t),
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
                pill('schedule', t('label.schedule'), getCronDescription(cron)),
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

  return pill(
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
    (task && getTaskAboutPath(task, '')) || undefined,
  toCard: (task, fqn, t) => ({
    ...getGovernanceHoverCardView(task, EntityType.TASK, fqn, t, {
      status: toStatus(TASK_STATUS[task.status], t),
      pills: [
        getTaskDuePill(task, t),
        pill(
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

// The status colours the announcements drawer gives its badge.
const ANNOUNCEMENT_STATUS_TYPE: Record<string, HoverCardStatus['status']> = {
  success: 'success',
  blue: 'brand',
  gray: 'gray',
};

export const ANNOUNCEMENT_HOVER_CARD_CONFIG: HoverCardConfig<AnnouncementEntity> =
  {
    fields: '',
    fetch: (fqn) => getAnnouncementByName(fqn),
    // Announcements have no page of their own.
    viewMoreHref: () => undefined,
    toCard: (announcement, fqn, t) => {
      // Recomputed from the window: the stored status goes stale when it closes.
      const state = getAnnouncementStatus(announcement);

      return getGovernanceHoverCardView(
        announcement,
        EntityType.ANNOUNCEMENT,
        fqn,
        t,
        {
          status: {
            status:
              ANNOUNCEMENT_STATUS_TYPE[ANNOUNCEMENT_STATUS_COLORS[state]] ??
              'gray',
            label: t(ANNOUNCEMENT_STATUS_LABEL_KEYS[state]),
          },
          pills: [
            pill(
              'runs',
              t('label.run-plural'),
              formatEffectiveRange(
                announcement.startTime,
                announcement.endTime,
                { day: 'numeric', month: 'short' }
              )
            ),
            pill(
              'about',
              t('label.about'),
              announcement.entityLink
                ? getNameFromFQN(getEntityFQN(announcement.entityLink))
                : undefined
            ),
          ],
        }
      );
    },
  };

// ----------------------------------------------------------- knowledge page

export const KNOWLEDGE_PAGE_HOVER_CARD_CONFIG: HoverCardConfig<Page> = {
  fields: 'childrenCount,relatedEntities,editors',
  toCard: (page, fqn, t) =>
    getGovernanceHoverCardView(page, EntityType.KNOWLEDGE_PAGE, fqn, t, {
      pills: [
        pill('children', t('label.child-page-plural'), page.childrenCount),
        pill(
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
    viewMoreHref: () => undefined,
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
            pill(
              'difficulty',
              t('label.difficulty'),
              resource.difficulty
                ? t(DIFFICULTY_LABEL_KEY[resource.difficulty])
                : undefined
            ),
            pill(
              'duration',
              t('label.duration'),
              formatResourceDuration(resource.estimatedDuration, t)
            ),
            pill('source', t('label.source'), resource.source?.provider),
          ],
        }
      ),
  };
