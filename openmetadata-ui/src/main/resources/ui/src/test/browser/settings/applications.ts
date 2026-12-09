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
import { applyPatch, Operation } from 'fast-json-patch';
import { http, HttpResponse } from 'msw';
import {
  App,
  ScheduleTimeline,
} from '../../../generated/entity/applications/app';
import { worker } from '../msw';

export const APP_NAME = 'DataRetentionApplication';

const DESCRIPTION =
  "The Data Retention App automates the cleanup of OpenMetadata's internal database to maintain performance and efficiency.";

/** The marketplace definition the server seeds for Data Retention. */
export const DATA_RETENTION_DEFINITION = {
  id: 'definition-data-retention',
  name: APP_NAME,
  fullyQualifiedName: APP_NAME,
  displayName: 'Data Retention',
  description: DESCRIPTION,
  appType: 'internal',
  appScreenshots: [APP_NAME],
  developer: 'Collate Inc.',
  developerUrl: 'https://www.getcollate.io',
  privacyPolicyUrl: 'https://www.getcollate.io',
  supportEmail: 'support@getcollate.io',
  scheduleType: 'ScheduledOrManual',
  permission: 'All',
  className:
    'org.openmetadata.service.apps.bundles.dataRetention.DataRetention',
  runtime: { enabled: true },
  allowConfiguration: true,
  appConfiguration: {},
};

/** The marketplace definition the server seeds for Data Insights Report. */
export const DATA_INSIGHTS_REPORT_DEFINITION = {
  ...DATA_RETENTION_DEFINITION,
  id: 'definition-data-insights-report',
  name: 'DataInsightsReportApplication',
  fullyQualifiedName: 'DataInsightsReportApplication',
  displayName: 'Data Insights Report',
  description: 'Weekly email reports on the KPIs.',
  appScreenshots: ['DataInsightsReportPic1'],
  className:
    'org.openmetadata.service.apps.bundles.insights.DataInsightsReportApp',
  appConfiguration: { sendToAdmins: true, sendToTeams: true },
};

/** The marketplace definition the server seeds for Data Insights. */
export const DATA_INSIGHTS_DEFINITION = {
  ...DATA_RETENTION_DEFINITION,
  id: 'definition-data-insights',
  name: 'DataInsightsApplication',
  fullyQualifiedName: 'DataInsightsApplication',
  displayName: 'Data Insights',
  description: 'Runs the Data Insight module.',
  appScreenshots: ['DataInsightsPic1'],
  className: 'org.openmetadata.service.apps.bundles.insights.DataInsightsApp',
  appConfiguration: {
    batchSize: 100,
    recreateDataAssetsIndex: false,
    backfillConfiguration: { enabled: false },
    moduleConfiguration: {
      dataAssets: { enabled: true, entities: ['all'], retention: 90 },
      appAnalytics: { enabled: true },
      costAnalysis: { enabled: true },
    },
  },
};

/** The installed app as `GET /apps/name/DataRetentionApplication` returns it. */
export const dataRetentionApp = (): App =>
  ({
    ...DATA_RETENTION_DEFINITION,
    id: 'app-data-retention',
    appConfiguration: {
      changeEventRetentionPeriod: 7,
      activityThreadsRetentionPeriod: 60,
      activityCommentsRetentionPeriod: 0,
      activityStreamRetentionPeriod: 90,
      profileDataRetentionPeriod: 1440,
      testCaseResultsRetentionPeriod: 1440,
      auditLogRetentionPeriod: 90,
      workflowRetentionPeriod: 30,
      workflowInstanceRetentionPeriod: 30,
    },
    appSchedule: { scheduleTimeline: 'Custom', cronExpression: '0 0 * * 0' },
    updatedAt: Date.now() - 60 * 60 * 1000,
    updatedBy: 'admin',
    version: 0.1,
    deleted: false,
  } as unknown as App);

/** The server's seeded Data Insights app, installed and run daily at 03:00. */
export const dataInsightsApp = (): App => ({
  ...dataRetentionApp(),
  ...(DATA_INSIGHTS_DEFINITION as unknown as App),
  id: 'app-data-insights',
  appSchedule: {
    scheduleTimeline: ScheduleTimeline.Custom,
    cronExpression: '0 3 * * *',
  },
});

/** Data Insights Report installed with its weekly default (Sunday 00:00). */
export const dataInsightsReportApp = (): App => ({
  ...dataRetentionApp(),
  ...(DATA_INSIGHTS_REPORT_DEFINITION as unknown as App),
  id: 'app-data-insights-report',
  appSchedule: {
    scheduleTimeline: ScheduleTimeline.Custom,
    cronExpression: '0 0 * * 0',
  },
});

export interface AppsServer {
  apps: App[];
  patches: Operation[][];
  configures: Record<string, unknown>[];
  installs: Record<string, unknown>[];
  deletes: { name: string; hardDelete: string | null }[];
  restores: string[];
}

/**
 * Installed apps as the server keeps them: the list honours `include`
 * (`non-deleted` by default), PATCH applies the JSON patch, a soft DELETE
 * disables, a hard one uninstalls, restore re-enables and POST installs the
 * posted app. The marketplace offers `definitions`.
 */
export const serveApps = (
  initial: App[] = [dataRetentionApp()],
  definitions = [DATA_RETENTION_DEFINITION]
) => {
  const server: AppsServer = {
    apps: [...initial],
    patches: [],
    configures: [],
    installs: [],
    deletes: [],
    restores: [],
  };
  const byName = (name: unknown) =>
    server.apps.find((app) => app.name === name);
  const notFound = (name: unknown) =>
    HttpResponse.json(
      { code: 404, message: `app instance for ${name} not found` },
      { status: 404 }
    );

  worker.use(
    http.get('/api/v1/apps', ({ request }) => {
      const include =
        new URL(request.url).searchParams.get('include') ?? 'non-deleted';
      const data = server.apps.filter(
        ({ deleted }) =>
          include === 'all' || (include === 'deleted') === Boolean(deleted)
      );

      return HttpResponse.json({ data, paging: { total: data.length } });
    }),
    http.get('/api/v1/apps/name/:name', ({ params, request }) => {
      const app = byName(params.name);
      const include =
        new URL(request.url).searchParams.get('include') ?? 'non-deleted';

      return app && (!app.deleted || include !== 'non-deleted')
        ? HttpResponse.json(app)
        : notFound(params.name);
    }),
    http.get('/api/v1/apps/name/:name/status', () =>
      HttpResponse.json({ data: [], paging: { total: 0 } })
    ),
    http.patch('/api/v1/apps/:id', async ({ params, request }) => {
      const ops = (await request.json()) as Operation[];
      server.patches.push(ops);
      const index = server.apps.findIndex(({ id }) => id === params.id);
      if (index === -1) {
        return notFound(params.id);
      }
      server.apps[index] = applyPatch(
        structuredClone(server.apps[index]),
        ops
      ).newDocument;

      return HttpResponse.json(server.apps[index]);
    }),
    http.post('/api/v1/apps/configure/:name', async ({ params, request }) => {
      server.configures.push((await request.json()) as Record<string, unknown>);

      return HttpResponse.json(byName(params.name));
    }),
    http.delete('/api/v1/apps/name/:name', ({ params, request }) => {
      const hardDelete = new URL(request.url).searchParams.get('hardDelete');
      server.deletes.push({ name: String(params.name), hardDelete });
      const app = byName(params.name);
      if (!app) {
        return notFound(params.name);
      }
      server.apps =
        hardDelete === 'true'
          ? server.apps.filter(({ name }) => name !== params.name)
          : server.apps.map((item) =>
              item === app ? { ...item, deleted: true } : item
            );

      return HttpResponse.json(app);
    }),
    http.put('/api/v1/apps/restore', async ({ request }) => {
      const { id } = (await request.json()) as { id: string };
      server.restores.push(id);
      if (!server.apps.some((app) => app.id === id)) {
        return notFound(id);
      }
      server.apps = server.apps.map((app) =>
        app.id === id ? { ...app, deleted: false } : app
      );

      return HttpResponse.json(server.apps.find((app) => app.id === id));
    }),
    http.post('/api/v1/apps', async ({ request }) => {
      const body = (await request.json()) as Record<string, unknown>;
      server.installs.push(body);
      const definition = definitions.find(({ name }) => name === body.name);
      // AppMapper reads the marketplace definition by name: no definition, no install.
      if (!definition) {
        return notFound(body.name);
      }
      const installed = {
        ...definition,
        ...body,
        id: `app-${body.name}`,
        deleted: false,
      } as App;
      server.apps.push(installed);

      return HttpResponse.json(installed, { status: 201 });
    }),
    http.get('/api/v1/apps/marketplace', () =>
      HttpResponse.json({
        data: definitions,
        paging: { total: definitions.length },
      })
    ),
    http.get('/api/v1/apps/marketplace/name/:name', ({ params }) => {
      const definition = definitions.find(({ name }) => name === params.name);

      return definition ? HttpResponse.json(definition) : notFound(params.name);
    })
  );

  return server;
};
