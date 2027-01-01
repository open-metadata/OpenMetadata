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
import { EntityType } from '../../../enums/entity.enum';
import {
  App,
  AppType,
  ScheduleType,
} from '../../../generated/entity/applications/app';
import {
  AppRunRecord,
  Status as AppRunStatus,
} from '../../../generated/entity/applications/appRunRecord';
import { Page, PageType } from '../../../generated/entity/data/page';
import {
  AnnouncementStatus,
  AnnouncementType,
} from '../../../generated/entity/feed/announcement';
import {
  Task,
  TaskCategory,
  TaskPriority,
  TaskStatus,
  TaskType,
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
import { formatDate, getRelativeTime } from '../../date-time/DateTimeUtils';
import {
  ANNOUNCEMENT_HOVER_CARD_CONFIG,
  APP_HOVER_CARD_CONFIG,
  getAppRunStatus,
  KNOWLEDGE_PAGE_HOVER_CARD_CONFIG,
  LEARNING_RESOURCE_HOVER_CARD_CONFIG,
  TASK_HOVER_CARD_CONFIG,
} from './appHoverCard.configs';
import { HOVER_CARD_CONFIGS } from './hoverCard.configs';
import { HOVER_CARD_FAMILY_BY_TYPE } from './hoverCard.constants';
import type { HoverCardView } from './hoverCard.types';
import { getHoverCardViewMoreHref } from './hoverCardViewMore.utils';

jest.mock('../../../rest/announcementsAPI', () => ({
  getAnnouncementByName: jest.fn().mockResolvedValue({}),
}));
jest.mock('../../../rest/applicationAPI', () => ({
  getApplicationRuns: jest.fn(),
}));
jest.mock('../../../rest/learningResourceAPI', () => ({
  getLearningResourceByName: jest.fn().mockResolvedValue({}),
}));
jest.mock('../../../rest/tasksAPI', () => ({
  getTaskByTaskId: jest.fn().mockResolvedValue({ data: { taskId: 'TASK-1' } }),
}));
jest.mock('../../date-time/DateTimeUtils', () => ({
  ...jest.requireActual('../../date-time/DateTimeUtils'),
  ensureCronstrueLoaded: jest.fn().mockResolvedValue(undefined),
  getCronDescription: jest.fn((cron: string) => `cron:${cron}`),
}));

// Keys stay readable, with their interpolation values.
const t = ((key: string, options?: Record<string, unknown>) =>
  options ? `${key}${JSON.stringify(options)}` : key) as unknown as TFunction;

const pillValues = (view: HoverCardView) =>
  Object.fromEntries(view.pills.map((pill) => [pill.id, pill.value]));

const DAY_MS = 24 * 60 * 60 * 1000;

const APP_TYPES = [
  EntityType.APPLICATION,
  EntityType.TASK,
  EntityType.ANNOUNCEMENT,
  EntityType.KNOWLEDGE_PAGE,
  EntityType.LEARNING_RESOURCE,
];

describe('app, work and content hover-card configs', () => {
  beforeEach(() => jest.clearAllMocks());

  it('registers five types in the app family', () => {
    for (const type of APP_TYPES) {
      expect(HOVER_CARD_CONFIGS[type]).toBeDefined();
      expect(HOVER_CARD_FAMILY_BY_TYPE[type]).toBe('app');
    }
  });

  describe('app', () => {
    const DATA_INSIGHTS: App = {
      id: 'app1',
      name: 'DataInsightsApplication',
      displayName: 'Data Insights',
      appType: AppType.Internal,
      className: 'x',
      scheduleType: ScheduleType.ScheduledOrManual,
      appSchedule: { scheduleTimeline: 'Custom', cronExpression: '0 3 * * *' },
      permission: 'All',
      runtime: {},
      enabled: true,
      developer: 'Collate Inc.',
      bot: {
        id: 'b1',
        type: 'bot',
        name: 'DataInsightsApplicationBot',
        displayName: 'Data Insights',
      },
    } as App;

    it('shows the app icon, its agent and developer; the cron waits for its parser', () => {
      const view = APP_HOVER_CARD_CONFIG.toCard(
        DATA_INSIGHTS,
        'DataInsightsApplication',
        t
      );

      expect(view.appName).toBe('DataInsightsApplication');
      expect(view.title).toBe('Data Insights');
      expect(view.status).toBeUndefined();
      expect(pillValues(view)).toEqual({ agent: 'Data Insights' });
      expect(view.rows).toEqual([
        {
          kind: 'text',
          id: 'developer',
          label: 'label.developer',
          text: 'Collate Inc.',
        },
      ]);
    });

    it('describes its cron, and reads its last run', async () => {
      const run: AppRunRecord = {
        status: AppRunStatus.Failed,
        startTime: 1_700_000_000_000,
      };
      (getApplicationRuns as jest.Mock).mockResolvedValue({ data: [run] });
      const [lastRun, schedule] = APP_HOVER_CARD_CONFIG.liveFacts ?? [];

      await expect(
        lastRun.load(DATA_INSIGHTS, 'DataInsightsApplication', t)
      ).resolves.toEqual({
        status: {
          status: 'error',
          label: 'label.last-run-failed',
          time: 1_700_000_000_000,
        },
      });
      expect(getApplicationRuns).toHaveBeenCalledWith(
        'DataInsightsApplication',
        {
          limit: 1,
        }
      );
      await expect(
        schedule.load(DATA_INSIGHTS, 'DataInsightsApplication', t)
      ).resolves.toEqual({
        pills: [
          {
            id: 'schedule',
            label: 'label.schedule',
            value: 'cron:0 3 * * * (UTC)',
          },
        ],
      });
    });

    it("names the zone the app's schedule stores", async () => {
      const [, schedule] = APP_HOVER_CARD_CONFIG.liveFacts ?? [];
      const inKolkata: App = {
        ...DATA_INSIGHTS,
        appSchedule: {
          scheduleTimeline: 'Custom',
          cronExpression: '0 3 * * *',
          timezone: 'Asia/Kolkata',
        } as App['appSchedule'],
      };

      await expect(
        schedule.load(inKolkata, 'DataInsightsApplication', t)
      ).resolves.toEqual({
        pills: [
          {
            id: 'schedule',
            label: 'label.schedule',
            value: 'cron:0 3 * * * (UTC+05:30)',
          },
        ],
      });
    });

    it.each([
      [AppRunStatus.Success, 'success', 'label.last-run-succeeded'],
      [AppRunStatus.Completed, 'success', 'label.last-run-succeeded'],
      [AppRunStatus.ActiveError, 'error', 'label.last-run-failed'],
      [AppRunStatus.Running, 'brand', 'label.running'],
      [AppRunStatus.Pending, 'gray', 'label.last-run-pending'],
      [AppRunStatus.Stopped, 'gray', 'label.last-run-stopped'],
    ])('a %s run reads %s', (runStatus, status, label) => {
      expect(getAppRunStatus({ status: runStatus, timestamp: 5 }, t)).toEqual({
        status,
        label,
        time: 5,
      });
    });

    it('an enabled app that has never run reads Enabled', () => {
      expect(getAppRunStatus(undefined, t)).toEqual({
        status: 'success',
        label: 'label.enabled',
      });
    });

    it('a disabled app reads Disabled and asks for no run; a manual one says so', () => {
      const app = {
        ...DATA_INSIGHTS,
        enabled: false,
        scheduleType: ScheduleType.OnlyManual,
        appSchedule: undefined,
      };
      const view = APP_HOVER_CARD_CONFIG.toCard(app, app.name, t);
      const [lastRun, schedule] = APP_HOVER_CARD_CONFIG.liveFacts ?? [];

      expect(view.status).toEqual({ status: 'gray', label: 'label.disabled' });
      expect(pillValues(view).schedule).toBe('label.manual');
      expect(lastRun.load(app, app.name, t)).toBeNull();
      expect(schedule.load(app, app.name, t)).toBeNull();
    });

    it('an app with no schedule, bot or developer shows no pills or rows', () => {
      const view = APP_HOVER_CARD_CONFIG.toCard(
        {
          ...DATA_INSIGHTS,
          scheduleType: ScheduleType.NoSchedule,
          appSchedule: undefined,
          bot: undefined,
          developer: undefined,
        },
        'AutoPilotApplication',
        t
      );

      expect(Object.values(pillValues(view))).toEqual([undefined, undefined]);
      expect(view.rows).toEqual([]);
    });
  });

  describe('task', () => {
    const DUE = Date.now() + 4 * DAY_MS;
    const TASK: Task = {
      id: 't1',
      taskId: 'TASK-00042',
      name: 'Update description for dim_address',
      fullyQualifiedName: 'TASK-00042',
      category: TaskCategory.MetadataUpdate,
      type: TaskType.DescriptionUpdate,
      status: TaskStatus.Open,
      priority: TaskPriority.High,
      dueDate: DUE,
      about: {
        id: 'tb1',
        type: 'table',
        name: 'dim_address',
        fullyQualifiedName: 'svc.db.shop.dim_address',
      },
      assignees: [
        { id: 'u1', type: 'user', name: 'alec_kane', displayName: 'Alec Kane' },
      ],
      createdBy: { id: 'u2', type: 'user', name: 'admin' },
    };

    it('reads the task by its id with its assignees and asset', async () => {
      await expect(
        TASK_HOVER_CARD_CONFIG.fetch?.(
          'TASK-00042',
          TASK_HOVER_CARD_CONFIG.fields
        )
      ).resolves.toEqual({ taskId: 'TASK-1' });
      expect(getTaskByTaskId).toHaveBeenCalledWith('TASK-00042', {
        fields: 'assignees,about',
        include: Include.All,
      });
    });

    it('shows its state, a high priority badge, when it is due, its asset and assignees', () => {
      const view = TASK_HOVER_CARD_CONFIG.toCard(TASK, 'TASK-00042', t);

      expect(view.title).toBe('Update description for dim_address');
      expect(view.status).toEqual({ status: 'warning', label: 'label.open' });
      expect(view.titleBadge).toEqual({
        id: 'priority',
        label: 'label.high-priority',
        color: 'warning',
      });
      expect(view.pills).toEqual([
        {
          id: 'due',
          label: 'label.due',
          value: `${formatDate(DUE)} · ${getRelativeTime(DUE)}`,
          tone: undefined,
        },
        {
          id: 'about',
          label: 'label.about',
          value: 'dim_address',
          tone: undefined,
        },
      ]);
      expect(view.rows).toEqual([
        {
          kind: 'people',
          id: 'assignees',
          label: 'label.assignee-plural',
          people: TASK.assignees,
        },
      ]);
    });

    it('an open task past its due date shows Due in the error tone; a closed one does not', () => {
      const overdue = { ...TASK, dueDate: Date.now() - DAY_MS };

      expect(
        TASK_HOVER_CARD_CONFIG.toCard(overdue, 'TASK-00042', t).pills[0].tone
      ).toBe('error');
      expect(
        TASK_HOVER_CARD_CONFIG.toCard(
          { ...overdue, status: TaskStatus.Completed },
          'TASK-00042',
          t
        ).pills[0].tone
      ).toBeUndefined();
    });

    it.each([
      [TaskStatus.InProgress, 'brand', 'label.in-progress'],
      [TaskStatus.Completed, 'success', 'label.completed'],
      [TaskStatus.Rejected, 'error', 'label.rejected'],
      [TaskStatus.Cancelled, 'gray', 'label.cancelled'],
      [TaskStatus.ManualRevoke, 'gray', 'label.revoked'],
    ])('a %s task reads %s', (status, tone, label) => {
      expect(
        TASK_HOVER_CARD_CONFIG.toCard({ ...TASK, status }, 'TASK-00042', t)
          .status
      ).toEqual({ status: tone, label });
    });

    it('a critical task takes an error badge; a medium or low one takes none', () => {
      expect(
        TASK_HOVER_CARD_CONFIG.toCard(
          { ...TASK, priority: TaskPriority.Critical },
          'TASK-00042',
          t
        ).titleBadge
      ).toMatchObject({ label: 'label.critical-priority', color: 'error' });

      for (const priority of [TaskPriority.Medium, TaskPriority.Low]) {
        expect(
          TASK_HOVER_CARD_CONFIG.toCard({ ...TASK, priority }, 'TASK-00042', t)
            .titleBadge
        ).toBeUndefined();
      }
    });

    it('View more opens the asset Tasks tab, once the task has loaded', () => {
      expect(
        getHoverCardViewMoreHref(
          EntityType.TASK,
          'TASK-00042',
          TASK_HOVER_CARD_CONFIG as never
        )
      ).toBeUndefined();
      expect(
        getHoverCardViewMoreHref(
          EntityType.TASK,
          'TASK-00042',
          TASK_HOVER_CARD_CONFIG as never,
          TASK
        )
      ).toBe('/table/svc.db.shop.dim_address/activity_feed/tasks');
    });

    it('a sparse task has no badge, no due date or asset, and no assignees', () => {
      const view = TASK_HOVER_CARD_CONFIG.toCard(
        {
          ...TASK,
          priority: undefined,
          dueDate: undefined,
          about: undefined,
          assignees: undefined,
        },
        'TASK-00042',
        t
      );

      expect(view.titleBadge).toBeUndefined();
      expect(Object.values(pillValues(view))).toEqual([undefined, undefined]);
      expect(view.rows).toEqual([
        expect.objectContaining({ id: 'assignees', people: [] }),
      ]);
    });
  });

  describe('announcement', () => {
    const NOW = Date.now();
    const ACTIVE: AnnouncementEntity = {
      id: 'an1',
      name: 'snowflake_migration',
      displayName: 'Snowflake migration this weekend',
      description: 'Read-only from Friday 18:00.',
      startTime: NOW - DAY_MS,
      endTime: NOW + 7 * DAY_MS,
      type: AnnouncementType.Notice,
      status: AnnouncementStatus.Active,
      entityLink: '<#E::databaseService::snowflake_prod>',
    };

    it('reads it by name', async () => {
      await ANNOUNCEMENT_HOVER_CARD_CONFIG.fetch?.('snowflake_migration', '');

      expect(getAnnouncementByName).toHaveBeenCalledWith('snowflake_migration');
    });

    it('shows that it is active, when it runs and what it is about, and has no View more', () => {
      const view = ANNOUNCEMENT_HOVER_CARD_CONFIG.toCard(
        ACTIVE,
        'snowflake_migration',
        t
      );

      expect(view.title).toBe('Snowflake migration this weekend');
      expect(view.status).toEqual({ status: 'success', label: 'label.active' });
      expect(pillValues(view)).toEqual({
        runs: new Intl.DateTimeFormat(undefined, {
          day: 'numeric',
          month: 'short',
        }).formatRange(new Date(ACTIVE.startTime), new Date(ACTIVE.endTime)),
        about: 'snowflake_prod',
      });
      expect(
        getHoverCardViewMoreHref(
          EntityType.ANNOUNCEMENT,
          'snowflake_migration',
          ANNOUNCEMENT_HOVER_CARD_CONFIG as never,
          ACTIVE
        )
      ).toBeUndefined();
    });

    it('a stored Active status that has passed its window reads as ended', () => {
      const view = ANNOUNCEMENT_HOVER_CARD_CONFIG.toCard(
        { ...ACTIVE, startTime: NOW - 9 * DAY_MS, endTime: NOW - DAY_MS },
        'snowflake_migration',
        t
      );

      expect(view.status).toEqual({ status: 'gray', label: 'label.in-active' });
    });

    it('a scheduled one, about no asset, has no About pill', () => {
      const view = ANNOUNCEMENT_HOVER_CARD_CONFIG.toCard(
        {
          ...ACTIVE,
          startTime: NOW + DAY_MS,
          endTime: NOW + 2 * DAY_MS,
          entityLink: undefined,
        },
        'snowflake_migration',
        t
      );

      expect(view.status).toEqual({
        status: 'brand',
        label: 'label.scheduled',
      });
      expect(pillValues(view).about).toBeUndefined();
    });
  });

  describe('knowledge page', () => {
    it('shows its child pages, related assets and editors, and opens its page', () => {
      const view = KNOWLEDGE_PAGE_HOVER_CARD_CONFIG.toCard(
        {
          id: 'pg1',
          name: 'onboarding',
          displayName: 'Onboarding guide',
          pageType: PageType.Article,
          childrenCount: 6,
          relatedEntities: [
            { id: 'r1', type: 'table' },
            { id: 'r2', type: 'table' },
            { id: 'r3', type: 'dashboard' },
            { id: 'r4', type: 'topic' },
          ],
          editors: [{ id: 'u1', type: 'user', name: 'alec_kane' }],
        } as Page,
        'onboarding',
        t
      );

      expect(KNOWLEDGE_PAGE_HOVER_CARD_CONFIG.fields).toBe(
        'childrenCount,relatedEntities,editors'
      );
      expect(view.title).toBe('Onboarding guide');
      expect(pillValues(view)).toEqual({
        children: 6,
        related: 'label.count-asset{"count":4}',
      });
      expect(view.rows).toEqual([
        expect.objectContaining({ kind: 'people', id: 'editors' }),
      ]);
      expect(
        getHoverCardViewMoreHref(
          EntityType.KNOWLEDGE_PAGE,
          'onboarding',
          KNOWLEDGE_PAGE_HOVER_CARD_CONFIG as never
        )
      ).toContain('onboarding');
    });

    it('a sparse page shows only its name', () => {
      const view = KNOWLEDGE_PAGE_HOVER_CARD_CONFIG.toCard(
        { name: 'draft', pageType: PageType.Article } as Page,
        'draft',
        t
      );

      expect(pillValues(view)).toEqual({
        children: undefined,
        related: undefined,
      });
    });
  });

  describe('learning resource', () => {
    const RESOURCE: LearningResource = {
      id: 'lr1',
      name: 'dq_basics',
      displayName: 'Data quality basics',
      resourceType: 'Video',
      difficulty: 'Intro',
      estimatedDuration: 720,
      source: { provider: 'Collate Academy', url: 'https://example.com' },
      categories: ['DataQuality'],
      contexts: [],
    } as unknown as LearningResource;

    it('reads it by name', async () => {
      await LEARNING_RESOURCE_HOVER_CARD_CONFIG.fetch?.('dq_basics', '');

      expect(getLearningResourceByName).toHaveBeenCalledWith('dq_basics', {
        fields: '',
      });
    });

    it('shows its difficulty, duration in minutes and source, and has no View more', () => {
      const view = LEARNING_RESOURCE_HOVER_CARD_CONFIG.toCard(
        RESOURCE,
        'dq_basics',
        t
      );

      expect(view.title).toBe('Data quality basics');
      expect(pillValues(view)).toEqual({
        difficulty: 'label.intro',
        duration: 'label.duration-in-minute{"duration":12}',
        source: 'Collate Academy',
      });
      expect(
        getHoverCardViewMoreHref(
          EntityType.LEARNING_RESOURCE,
          'dq_basics',
          LEARNING_RESOURCE_HOVER_CARD_CONFIG as never,
          RESOURCE
        )
      ).toBeUndefined();
    });

    it('a resource under a minute reads as one; a sparse one shows no values', () => {
      expect(
        pillValues(
          LEARNING_RESOURCE_HOVER_CARD_CONFIG.toCard(
            { ...RESOURCE, estimatedDuration: 20 },
            'dq_basics',
            t
          )
        ).duration
      ).toBe('label.duration-in-minute{"duration":1}');
      expect(
        Object.values(
          pillValues(
            LEARNING_RESOURCE_HOVER_CARD_CONFIG.toCard(
              {
                ...RESOURCE,
                difficulty: undefined,
                estimatedDuration: undefined,
                source: {} as LearningResource['source'],
              },
              'dq_basics',
              t
            )
          )
        )
      ).toEqual([undefined, undefined, undefined]);
    });
  });
});
