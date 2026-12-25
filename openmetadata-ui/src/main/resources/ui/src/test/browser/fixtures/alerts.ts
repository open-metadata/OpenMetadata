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
import { without } from 'lodash';
import { http, HttpResponse } from 'msw';
import { Operation as PolicyOperation } from '../../../generated/entity/policies/policy';
import {
  AlertCapabilities,
  AlertConditionCapability,
  EventFilterRule,
  SourceKind,
  SubscriptionCategory,
} from '../../../generated/events/api/alertCapabilities';
import { AlertCapabilitiesRequest } from '../../../generated/events/api/alertCapabilitiesRequest';
import { CreateEventSubscription } from '../../../generated/events/api/createEventSubscription';
import { TypedEvent } from '../../../generated/events/api/typedEvent';
import {
  AlertType,
  EventSubscription,
  InputType,
} from '../../../generated/events/eventSubscription';
import { worker } from '../msw';
import { uid } from './entities';
import { DATA_CONSUMER, Persona } from './personas';

type Rule = Omit<EventFilterRule, 'effect'> & { name: string };

const rule = (
  name: string,
  displayName: string,
  condition: string,
  args: string[] = []
): Rule => ({
  name,
  fullyQualifiedName: `eventSubscription.${name}`,
  displayName,
  condition,
  ...(args.length > 0
    ? { arguments: args, inputType: InputType.Runtime }
    : { inputType: InputType.None }),
});

// The filters and triggers of openmetadata-service/src/main/resources/json/data/AlertCatalog.json
// these tests choose from.
const FILTERS: Record<string, Rule> = Object.fromEntries(
  [
    rule('filterByOwnerName', 'Owner', 'matchAnyOwnerName(${ownerNameList})', [
      'ownerNameList',
    ]),
    rule('filterByFqn', 'Entity FQN', 'matchAnyEntityFqn(${fqnList})', [
      'fqnList',
    ]),
    rule(
      'filterByEventType',
      'Event Type',
      'matchAnyEventType(${eventTypeList})',
      ['eventTypeList']
    ),
    rule(
      'filterByUpdaterName',
      'Updater Name',
      'matchUpdatedBy(${updateByUserList})',
      ['updateByUserList']
    ),
    rule('filterByDomain', 'Domain', 'matchAnyDomain(${domainList})', [
      'domainList',
    ]),
    rule(
      'filterByMentionedName',
      'Mentioned Users',
      'matchConversationUser(${userList})',
      ['userList']
    ),
    rule(
      'filterByGeneralMetadataEvents',
      'General Metadata Events',
      "matchAnyFieldChange({'description', 'tags'})"
    ),
    rule('filterByOwner', 'Owner Name', 'matchAnyOwnerName(${ownerNameList})', [
      'ownerNameList',
    ]),
    rule(
      'filterByTableNameTestCaseBelongsTo',
      'Table Name A Test Case Belongs To',
      'filterByTableNameTestCaseBelongsTo(${tableNameList})',
      ['tableNameList']
    ),
  ].map((filter) => [filter.name, filter])
);

const TRIGGERS: Record<string, Rule> = Object.fromEntries(
  [
    rule(
      'GetTableSchemaChanges',
      'Get Schema Changes',
      "matchAnyFieldChange({'columns','dataModel','joins'})"
    ),
    rule(
      'GetTableMetricsUpdates',
      'Get Table Metrics Updates',
      "matchAnyFieldChange({'customMetrics', 'profile'})"
    ),
    rule(
      'GetTopicSchemaChanges',
      'Get Schema Changes',
      "matchAnyFieldChange({'messageSchema'})"
    ),
    rule(
      'GetContainerSchemaChanges',
      'Get Schema Changes',
      "matchAnyFieldChange({'parent','children'})"
    ),
    rule(
      'GetPipelineStatusUpdates',
      'Get Pipeline Status Updates',
      'matchPipelineState(${pipelineStateList})',
      ['pipelineStateList']
    ),
    rule(
      'GetIngestionPipelineStatusUpdates',
      'Get Ingestion Pipeline Status Updates',
      'matchIngestionPipelineState(${ingestionPipelineStateList})',
      ['ingestionPipelineStateList']
    ),
    rule(
      'GetTestCaseStatusUpdates',
      'Get Test Case Status Updates',
      'matchTestResult(${testResultList})',
      ['testResultList']
    ),
    rule(
      'GetTestCaseStatusUpdatesUnderSuite',
      'Get Test Case Status Updates belonging to a Test Suite',
      'getTestCaseStatusIfInTestSuite(${testStatusList}, ${testSuiteList})',
      ['testStatusList', 'testSuiteList']
    ),
    rule(
      'GetTestSuiteStatusUpdates',
      'Get Test Suite Status Updates',
      'matchTestResult(${testResultList})',
      ['testResultList']
    ),
    rule(
      'GetDataContractStatusUpdates',
      'Get Data Contract Status Updates',
      'matchDataContractStatus(${contractStatusList})',
      ['contractStatusList']
    ),
  ].map((trigger) => [trigger.name, trigger])
);

interface CatalogSource {
  kind: SourceKind;
  filters: string[];
  triggers?: string[];
  containerEntities?: string[];
  /** The name the Entity FQN filter has when this source is chosen alone. */
  fqnLabel?: string;
  recipientCategories?: SubscriptionCategory[];
}

const ENTITY_RECIPIENTS = [
  SubscriptionCategory.Users,
  SubscriptionCategory.Teams,
  SubscriptionCategory.Admins,
  SubscriptionCategory.Owners,
  SubscriptionCategory.Followers,
];

const OBSERVABILITY_FILTERS = [
  'filterByFqn',
  'filterByDomain',
  'filterByOwner',
];
const ENTITY_FILTERS = [
  'filterByOwnerName',
  'filterByFqn',
  'filterByEventType',
  'filterByUpdaterName',
  'filterByDomain',
  'filterByGeneralMetadataEvents',
];

const observability = (
  fqnLabel: string,
  triggers: string[],
  extra: Partial<CatalogSource> = {}
): CatalogSource => ({
  kind: SourceKind.Entity,
  filters: OBSERVABILITY_FILTERS,
  triggers,
  fqnLabel,
  ...extra,
});

/** The catalog's sources these tests use, per alert type, in catalog order. */
const SOURCES: Record<string, Record<string, CatalogSource>> = {
  [AlertType.Observability]: {
    table: observability(
      'Table Name',
      ['GetTableSchemaChanges', 'GetTableMetricsUpdates'],
      { containerEntities: ['databaseService', 'database', 'databaseSchema'] }
    ),
    topic: observability('Topic Name', ['GetTopicSchemaChanges']),
    container: observability('Container Name', ['GetContainerSchemaChanges']),
    pipeline: observability('Pipeline Name', ['GetPipelineStatusUpdates']),
    ingestionPipeline: observability('Ingestion Pipeline Name', [
      'GetIngestionPipelineStatusUpdates',
    ]),
    testCase: observability(
      'Test Case Name',
      ['GetTestCaseStatusUpdates', 'GetTestCaseStatusUpdatesUnderSuite'],
      {
        filters: [
          ...OBSERVABILITY_FILTERS,
          'filterByTableNameTestCaseBelongsTo',
        ],
        containerEntities: [
          'databaseService',
          'database',
          'databaseSchema',
          'table',
        ],
      }
    ),
    testSuite: observability('Test Suite Name', ['GetTestSuiteStatusUpdates']),
    dataContract: observability('Data Contract Name', [
      'GetDataContractStatusUpdates',
    ]),
  },
  [AlertType.Notification]: {
    all: { kind: SourceKind.All, filters: ENTITY_FILTERS },
    table: { kind: SourceKind.Entity, filters: ENTITY_FILTERS },
    dashboard: { kind: SourceKind.Entity, filters: ENTITY_FILTERS },
    task: {
      kind: SourceKind.Activity,
      filters: [
        ...without(ENTITY_FILTERS, 'filterByGeneralMetadataEvents'),
        'filterByMentionedName',
      ],
      recipientCategories: [
        SubscriptionCategory.Assignees,
        SubscriptionCategory.Owners,
        SubscriptionCategory.Mentions,
      ],
    },
    conversation: {
      kind: SourceKind.Activity,
      filters: ['filterByMentionedName'],
      recipientCategories: [
        SubscriptionCategory.Owners,
        SubscriptionCategory.Mentions,
      ],
    },
  },
};

// ResourceEventTypes.forResource: a conversation emits thread events, an entity its CRUD events too.
const THREAD_EVENTS = [
  'threadCreated',
  'threadUpdated',
  'postCreated',
  'postUpdated',
];
const ENTITY_EVENTS = [
  'entityCreated',
  'entityUpdated',
  'entitySoftDeleted',
  'entityDeleted',
  'entityRestored',
];
const eventTypesOf = (source: string) =>
  source === 'conversation'
    ? THREAD_EVENTS
    : [...ENTITY_EVENTS, ...THREAD_EVENTS];

const conditionOf = (rule: Rule): EventFilterRule =>
  ({ ...rule, effect: 'include' } as EventFilterRule);

const kindsOf = (catalog: Record<string, CatalogSource>, sources: string[]) =>
  new Set(sources.map((source) => catalog[source].kind));

// SeveralSources.requireCombinable: the wildcard alone, and one kind.
const whyItCannotJoin = (
  catalog: Record<string, CatalogSource>,
  selected: string[],
  source: string
) => {
  const withIt = [...selected, source];
  if (kindsOf(catalog, withIt).has(SourceKind.All) && withIt.length > 1) {
    return "The source 'all' already watches everything, so it cannot be combined with others.";
  }

  return kindsOf(catalog, withIt).size > 1
    ? 'Sources of different kinds cannot be combined. They share no filters; use one alert for each kind.'
    : undefined;
};

/**
 * What the server's SourceCapabilities answers for a selection: every source with whether it can
 * join, the filters every selected source supports (under the source's own name when there is
 * one source), the triggers any selected source supports with the sources they apply to, and the
 * recipients any selected source reaches. A selected source no chosen trigger applies to gets the
 * server's warning.
 */
export const capabilitiesOf = ({
  alertType,
  sources = [],
  input,
}: AlertCapabilitiesRequest): AlertCapabilities => {
  const catalog = SOURCES[alertType];
  const chosen = sources.map((name) => ({ name, ...catalog[name] }));
  const chosenTriggers = (input?.actions ?? []).map(({ name }) => name);
  const filters: AlertConditionCapability[] = (chosen[0]?.filters ?? [])
    .filter((name) => chosen.every((source) => source.filters.includes(name)))
    .map((name) => ({
      condition: conditionOf(
        name === 'filterByFqn' && chosen.length === 1 && chosen[0].fqnLabel
          ? { ...FILTERS[name], displayName: chosen[0].fqnLabel }
          : FILTERS[name]
      ),
      sources,
    }));
  const triggers: AlertConditionCapability[] = [];
  chosen.forEach((source) =>
    (source.triggers ?? []).forEach((name) => {
      const known = triggers.find(({ condition }) => condition.name === name);
      if (known) {
        known.sources.push(source.name);
      } else {
        triggers.push({
          condition: conditionOf(TRIGGERS[name]),
          sources: [source.name],
        });
      }
    })
  );
  const recipients = new Set(
    sources.length === 0
      ? ENTITY_RECIPIENTS
      : chosen.flatMap(
          (source) => source.recipientCategories ?? ENTITY_RECIPIENTS
        )
  );

  return {
    alertType: alertType as unknown as AlertCapabilities['alertType'],
    sources: Object.entries(catalog).map(([name, source]) => {
      const selected = sources.includes(name);
      const reason = selected
        ? undefined
        : whyItCannotJoin(catalog, sources, name);
      const unreachable =
        selected &&
        chosenTriggers.length > 0 &&
        !chosenTriggers.some((trigger) =>
          (source.triggers ?? []).includes(trigger ?? '')
        );

      return {
        name,
        kind: source.kind,
        selected,
        ...(selected ? {} : { canJoin: !reason, reason }),
        ...(unreachable
          ? {
              warning:
                'No chosen trigger applies to this source, so none of its events match.',
            }
          : {}),
      };
    }),
    filters,
    triggers,
    containerEntities: [
      ...new Set(chosen.flatMap((source) => source.containerEntities ?? [])),
    ],
    eventTypes: [...new Set(sources.flatMap(eventTypesOf))],
    recipientCategories: [...recipients],
  };
};

/** One saved alert as the server returns it. */
export const makeAlert = (
  i: number,
  overrides: Partial<EventSubscription> = {}
): EventSubscription => {
  const name = overrides.name ?? `pw_alert_${i}`;

  return {
    id: uid('a1e7a1e7', i),
    name,
    fullyQualifiedName: name,
    displayName: name,
    description: '',
    alertType: AlertType.Observability,
    enabled: true,
    provider: 'user' as EventSubscription['provider'],
    batchSize: 100,
    trigger: { triggerType: 'RealTime' } as EventSubscription['trigger'],
    filteringRules: { resources: ['table'], rules: [], actions: [] },
    input: { filters: [], actions: [] },
    destinations: [],
    owners: [],
    version: 0.1,
    ...overrides,
  } as EventSubscription;
};

export interface AlertsServer {
  alerts: EventSubscription[];
  created: CreateEventSubscription[];
  patches: Operation[][];
  deleted: string[];
  capabilities: AlertCapabilitiesRequest[];
  destinationTests: { destinations: Record<string, unknown>[] }[];
  /** The query of each `listEvents` request. */
  eventQueries: URLSearchParams[];
}

/**
 * Alerts as the server keeps them: the list filtered by `alertType`, GET by name, POST (201,
 * the stored alert with its `filteringRules` built from `resources`), PATCH (applies the JSON
 * patch), DELETE, capabilities from the catalog, destination tests that report 200, diagnostic
 * info, event counts and `listEvents` from `events`.
 */
export const serveAlerts = (
  initial: EventSubscription[] = [],
  { events = [] }: { events?: TypedEvent[] } = {}
) => {
  const server: AlertsServer = {
    alerts: [...initial],
    created: [],
    patches: [],
    deleted: [],
    capabilities: [],
    destinationTests: [],
    eventQueries: [],
  };
  const notFound = (key: unknown) =>
    HttpResponse.json(
      { code: 404, message: `eventsubscription instance for ${key} not found` },
      { status: 404 }
    );
  const byName = (name: unknown) =>
    server.alerts.find((alert) => alert.fullyQualifiedName === name);

  worker.use(
    http.get('/api/v1/events/subscriptions', ({ request }) => {
      const alertType = new URL(request.url).searchParams.get('alertType');
      const data = server.alerts.filter(
        (alert) => !alertType || alert.alertType === alertType
      );

      return HttpResponse.json({ data, paging: { total: data.length } });
    }),
    http.get('/api/v1/events/subscriptions/name/ActivityFeedAlert', () =>
      HttpResponse.json(
        makeAlert(900, {
          name: 'ActivityFeedAlert',
          alertType: AlertType.ActivityFeed,
          provider: 'system' as EventSubscription['provider'],
        })
      )
    ),
    http.get('/api/v1/events/subscriptions/name/:name', ({ params }) => {
      const alert = byName(params.name);

      return alert ? HttpResponse.json(alert) : notFound(params.name);
    }),
    http.get(
      '/api/v1/events/subscriptions/name/:name/eventsRecord',
      ({ params }) =>
        byName(params.name)
          ? HttpResponse.json({
              totalEventsCount: events.length,
              pendingEventsCount: 0,
              successfulEventsCount: events.length,
              failedEventsCount: 0,
            })
          : notFound(params.name)
    ),
    http.get(
      '/api/v1/events/subscriptions/name/:name/diagnosticInfo',
      ({ params }) =>
        byName(params.name)
          ? HttpResponse.json({
              latestOffset: events.length,
              currentOffset: events.length,
              startingOffset: 0,
              hasProcessedAllEvents: true,
              successfulEventsCount: events.length,
              failedEventsCount: 0,
              relevantUnprocessedEventsCount: 0,
              totalUnprocessedEventsCount: 0,
            })
          : notFound(params.name)
    ),
    http.get(
      '/api/v1/events/subscriptions/id/:id/listEvents',
      ({ request }) => {
        const query = new URL(request.url).searchParams;
        server.eventQueries.push(query);
        const status = query.get('status');
        const data = events.filter(
          (event) => !status || event.status === status
        );

        return HttpResponse.json({ data, paging: { total: data.length } });
      }
    ),
    http.post(
      '/api/v1/events/subscriptions/capabilities',
      async ({ request }) => {
        const body = (await request.json()) as AlertCapabilitiesRequest;
        server.capabilities.push(body);

        return HttpResponse.json(capabilitiesOf(body));
      }
    ),
    http.post(
      '/api/v1/events/subscriptions/testDestination',
      async ({ request }) => {
        const body =
          (await request.json()) as AlertsServer['destinationTests'][number];
        server.destinationTests.push(body);

        // The server reports each destination's status and never echoes its config.
        return HttpResponse.json(
          body.destinations.map(({ config: _config, ...destination }) => ({
            ...destination,
            statusDetails: {
              status: 'Success',
              statusCode: 200,
              reason: 'OK',
              timestamp: Date.now(),
            },
          }))
        );
      }
    ),
    http.post('/api/v1/events/subscriptions', async ({ request }) => {
      const body = (await request.json()) as CreateEventSubscription;
      server.created.push(body);
      const { resources, ...rest } = body;
      const alert = makeAlert(server.alerts.length + 1, {
        ...(rest as Partial<EventSubscription>),
        displayName: body.displayName ?? body.name,
        filteringRules: { resources: resources ?? [], rules: [], actions: [] },
      });
      server.alerts.push(alert);

      return HttpResponse.json(alert, { status: 201 });
    }),
    http.patch(
      '/api/v1/events/subscriptions/:id',
      async ({ params, request }) => {
        const ops = (await request.json()) as Operation[];
        server.patches.push(ops);
        const index = server.alerts.findIndex(({ id }) => id === params.id);
        if (index === -1) {
          return notFound(params.id);
        }
        server.alerts[index] = applyPatch(
          structuredClone(server.alerts[index]),
          ops
        ).newDocument;

        return HttpResponse.json(server.alerts[index]);
      }
    ),
    http.delete('/api/v1/events/subscriptions/:id', ({ params }) => {
      const alert = server.alerts.find(({ id }) => id === params.id);
      if (!alert) {
        return notFound(params.id);
      }
      server.deleted.push(String(params.id));
      server.alerts = server.alerts.filter((item) => item !== alert);

      return HttpResponse.json(alert);
    })
  );

  return server;
};

const alertUser = (n: number, name: string) => ({
  ...DATA_CONSUMER.user,
  id: `0a8f0c1e-0000-4000-8000-0000000004${String(n).padStart(2, '0')}`,
  name,
  displayName: name,
  fullyQualifiedName: name,
  email: `${name}@open-metadata.org`,
});

// The two users of playwright/constant/alert.ts: an alert role on top of what every user inherits.
export const WITH_PERMISSION: Persona = {
  ...DATA_CONSUMER,
  user: alertUser(1, 'pw_alert_editor'),
  allowedOn: {
    ...DATA_CONSUMER.allowedOn,
    eventsubscription: [
      PolicyOperation.Create,
      PolicyOperation.EditAll,
      PolicyOperation.ViewAll,
      PolicyOperation.Delete,
    ],
  },
};

export const WITHOUT_PERMISSION: Persona = {
  ...DATA_CONSUMER,
  user: alertUser(2, 'pw_alert_viewer'),
  allowedOn: {
    ...DATA_CONSUMER.allowedOn,
    eventsubscription: [PolicyOperation.ViewAll],
  },
  deniedOn: {
    eventsubscription: [
      PolicyOperation.Create,
      PolicyOperation.EditAll,
      PolicyOperation.Delete,
      PolicyOperation.EditOwners,
      PolicyOperation.EditDescription,
    ],
  },
};
