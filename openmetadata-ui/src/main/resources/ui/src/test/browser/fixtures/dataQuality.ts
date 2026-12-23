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
import {
  applyPatch,
  deepClone,
  Operation as PatchOperation,
} from 'fast-json-patch';
import { isUndefined } from 'lodash';
import { http, HttpResponse } from 'msw';
import { cleanup } from 'vitest-browser-react';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { CreateIngestionPipeline } from '../../../generated/api/services/ingestionPipelines/createIngestionPipeline';
import { CreateTestCase } from '../../../generated/api/tests/createTestCase';
import { TableData } from '../../../generated/entity/data/table';
import { Operation } from '../../../generated/entity/policies/policy';
import {
  IngestionPipeline,
  PipelineType,
} from '../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import {
  Task,
  TaskCategory,
  TaskStatus,
  TaskType,
} from '../../../generated/entity/tasks/task';
import { DataQualityReport } from '../../../generated/tests/dataQualityReport';
import {
  DataQualityReportBatchRequest,
  DataQualityReportRequest,
} from '../../../generated/tests/dataQualityReportBatchRequest';
import {
  ChangeDescription,
  TestCase,
  TestCaseResult,
  TestCaseStatus,
} from '../../../generated/tests/testCase';
import {
  IncidentGroupBy,
  TestCaseIncidentGroup,
  TestCaseResolutionStatusTypes as GroupStatusTypes,
} from '../../../generated/tests/testCaseIncidentGroup';
import {
  Severities,
  TestCaseResolutionStatus,
  TestCaseResolutionStatusTypes,
} from '../../../generated/tests/testCaseResolutionStatus';
import { TestDefinition } from '../../../generated/tests/testDefinition';
import { TestSuite } from '../../../generated/tests/testSuite';
import { EntityHistory } from '../../../generated/type/entityHistory';
import { EntityReference } from '../../../generated/type/entityReference';
import { queryClient } from '../../../queryClient';
import {
  INCIDENT_TRANSITION_ID,
  ResolveTask,
} from '../../../rest/incidentManagerAPI';
import { EMPTY_LIST, worker } from '../msw';
import { named, uid } from './entities';
import { serveEntity } from './entityPage';
import { cursorPage, isListPage, offsetPage } from './paging';
import { ADMIN, permissionsFor, Persona } from './personas';
import { makeTable, TABLE_FQN } from './table';

/**
 * Data Quality pages read three search-backed lists (test cases, test suites,
 * incidents). The server pages them by offset (ResultList), not by cursor, so
 * they are served with `offsetPage`.
 */

const RESULT_TIMESTAMP = 1_700_000_000_000;

const TRANSITION_STATUS: Record<string, TestCaseResolutionStatusTypes> = {
  [INCIDENT_TRANSITION_ID.New]: TestCaseResolutionStatusTypes.New,
  [INCIDENT_TRANSITION_ID.Ack]: TestCaseResolutionStatusTypes.ACK,
  [INCIDENT_TRANSITION_ID.Resolve]: TestCaseResolutionStatusTypes.Resolved,
};

const reference = (
  entity: { id?: string; name: string; fullyQualifiedName?: string },
  type: string
): EntityReference => ({
  id: entity.id ?? '',
  type,
  name: entity.name,
  fullyQualifiedName: entity.fullyQualifiedName,
});

/** One run of a test case, as the results list and `fields=testCaseResult` return it. */
export const makeTestCaseResult = (
  timestamp: number,
  testCaseStatus: TestCaseStatus,
  overrides: Partial<TestCaseResult> = {}
): TestCaseResult => ({
  timestamp,
  testCaseStatus,
  result: `${testCaseStatus} at ${timestamp}`,
  ...overrides,
});

export const makeBasicTestSuite = (
  table = makeTable(),
  overrides: Partial<TestSuite> = {}
): TestSuite => ({
  id: table.id?.replace(/^[^-]+/, '7e570000'),
  name: `${table.fullyQualifiedName}.testSuite`,
  fullyQualifiedName: `${table.fullyQualifiedName}.testSuite`,
  basic: true,
  basicEntityReference: reference(table, 'table'),
  ...overrides,
});

/**
 * A table-level test case on `TABLE_FQN` by default; pass `column` for a
 * column-level one. Carries its latest result, as `fields=testCaseResult` does.
 */
export const makeTestCase = (
  i: number,
  {
    column,
    status = TestCaseStatus.Success,
    ...overrides
  }: Partial<TestCase> & { column?: string; status?: TestCaseStatus } = {}
): TestCase => {
  const entity = named('test_case', i, TABLE_FQN);
  const entityLink = column
    ? `<#E::table::${TABLE_FQN}::columns::${column}>`
    : `<#E::table::${TABLE_FQN}>`;

  return {
    ...entity,
    entityLink,
    entityFQN: column ? `${TABLE_FQN}.${column}` : TABLE_FQN,
    testDefinition: {
      id: uid('7e5d0000', 1),
      type: 'testDefinition',
      name: 'tableRowCountToBeBetween',
      fullyQualifiedName: 'tableRowCountToBeBetween',
    },
    testSuite: reference(makeBasicTestSuite(), 'testSuite'),
    testSuites: [makeBasicTestSuite()],
    testCaseStatus: status,
    testCaseResult: makeTestCaseResult(RESULT_TIMESTAMP - i, status),
    deleted: false,
    ...overrides,
  };
};

export const makeLogicalTestSuite = (
  i: number,
  testCases: TestCase[] = [],
  overrides: Partial<TestSuite> = {}
): TestSuite => ({
  ...named('test_suite', i),
  basic: false,
  tests: testCases.map((testCase) => reference(testCase, 'testCase')),
  ...overrides,
});

/** One status of an incident; statuses of the same incident share `stateId`. */
export const makeIncident = (
  testCase: TestCase,
  testCaseResolutionStatusType = TestCaseResolutionStatusTypes.New,
  overrides: Partial<TestCaseResolutionStatus> = {}
): TestCaseResolutionStatus => ({
  id: testCase.id?.replace(/^[^-]+/, '1ac1de00'),
  stateId: testCase.id,
  timestamp: RESULT_TIMESTAMP,
  updatedAt: RESULT_TIMESTAMP,
  severity: Severities.Severity1,
  testCaseResolutionStatusType,
  testCaseReference: reference(testCase, 'testCase'),
  ...overrides,
});

const csv = (url: URL, key: string) =>
  url.searchParams.get(key)?.split(',').filter(Boolean) ?? [];

const nameMatches = (
  entity: { name: string; displayName?: string },
  q: string
) => {
  const term = q.replaceAll('*', '').toLowerCase();

  return (
    !term ||
    entity.name.toLowerCase().includes(term) ||
    (entity.displayName ?? '').toLowerCase().includes(term)
  );
};

/**
 * GET /dataQuality/testCases/search/list. Filters on the parameters that change
 * which rows are visible (`q`, `testCaseStatus`, `entityLink`, `testSuiteId`,
 * `include`); other parameters are only recorded. As in SearchListFilter,
 * `entityLink` also matches the entity's columns only with
 * `includeAllTests=true`. With `includePermissions=true` each row's test case
 * permissions for `persona` come back in `entityPermissions`, keyed by id, as
 * EntityResource.addPermissions answers.
 * Records page requests only (`limit=0` count requests are skipped).
 */
export const serveTestCases = (
  testCases: TestCase[],
  persona: Persona = ADMIN
) => {
  const calls: URL[] = [];
  worker.use(
    http.get('/api/v1/dataQuality/testCases/search/list', ({ request }) => {
      const url = new URL(request.url);
      if (isListPage(url)) {
        calls.push(url);
      }
      const statuses = csv(url, 'testCaseStatus');
      const entityLink = url.searchParams.get('entityLink')?.replace(/>$/, '');
      const testSuiteId = url.searchParams.get('testSuiteId');
      const include = url.searchParams.get('include') ?? 'non-deleted';
      const includeAllTests =
        url.searchParams.get('includeAllTests') === 'true';
      const keep: ((testCase: TestCase) => boolean)[] = [
        (testCase) => nameMatches(testCase, url.searchParams.get('q') ?? ''),
        (testCase) =>
          !statuses.length || statuses.includes(testCase.testCaseStatus ?? ''),
        (testCase) =>
          !entityLink ||
          testCase.entityLink === `${entityLink}>` ||
          (includeAllTests &&
            testCase.entityLink.startsWith(`${entityLink}::`)),
        (testCase) =>
          !testSuiteId ||
          Boolean(testCase.testSuites?.some(({ id }) => id === testSuiteId)),
        (testCase) =>
          include === 'all' ||
          Boolean(testCase.deleted) === (include === 'deleted'),
      ];
      const rows = testCases.filter((testCase) =>
        keep.every((test) => test(testCase))
      );
      // The search index sorts by the name keyword when the list asks for it.
      if (url.searchParams.get('sortField') === 'name.keyword') {
        rows.sort((a, b) => a.name.localeCompare(b.name));
        if (url.searchParams.get('sortType') === 'desc') {
          rows.reverse();
        }
      }

      const page = offsetPage(rows, url);

      return HttpResponse.json(
        url.searchParams.get('includePermissions') === 'true'
          ? {
              ...page,
              entityPermissions: Object.fromEntries(
                page.data.map((testCase) => [
                  testCase.id,
                  permissionsFor(persona, ResourceEntity.TEST_CASE, testCase),
                ])
              ),
            }
          : page
      );
    })
  );

  return calls;
};

/**
 * GET /dataQuality/testSuites/search/list. `testSuiteType=basic|logical`
 * filters on `basic`; `includeEmptyTestSuites=false` drops suites with no tests.
 * Also answers GET /dataQuality/testSuites/name/:fqn from the same suites.
 */
export const serveTestSuites = (testSuites: TestSuite[]) => {
  const calls: URL[] = [];
  worker.use(
    http.get('/api/v1/dataQuality/testSuites/search/list', ({ request }) => {
      const url = new URL(request.url);
      if (isListPage(url)) {
        calls.push(url);
      }
      const type = url.searchParams.get('testSuiteType');
      const keepEmpty =
        url.searchParams.get('includeEmptyTestSuites') !== 'false';
      const keep: ((suite: TestSuite) => boolean)[] = [
        (suite) => nameMatches(suite, url.searchParams.get('q') ?? ''),
        (suite) => !type || Boolean(suite.basic) === (type === 'basic'),
        (suite) => keepEmpty || Boolean(suite.tests?.length),
      ];
      const rows = testSuites.filter((suite) =>
        keep.every((test) => test(suite))
      );

      return HttpResponse.json(offsetPage(rows, url));
    }),
    http.get('/api/v1/dataQuality/testSuites/name/:fqn', ({ params }) => {
      const suite = testSuites.find(
        (testSuite) => testSuite.fullyQualifiedName === params.fqn
      );

      return suite
        ? HttpResponse.json(suite)
        : HttpResponse.json({ message: 'not found' }, { status: 404 });
    })
  );

  return calls;
};

/** The incident list's exact-match filters: query param -> the field it matches. */
const INCIDENT_FILTERS: Record<
  string,
  (status: TestCaseResolutionStatus) => string | undefined
> = {
  testCaseResolutionStatusType: (status) => status.testCaseResolutionStatusType,
  testCaseFQN: (status) => status.testCaseReference?.fullyQualifiedName,
  assignee: (status) => status.testCaseResolutionStatusDetails?.assignee?.name,
};

/**
 * GET /dataQuality/testCases/testCaseIncidentStatus/search/list. `latest=true`
 * keeps the newest status of each incident (`stateId`); status, test case,
 * assignee (by name) and `originEntityFQN` (the test case's table) filters
 * apply. With `includePermissions=true` the persona's permissions on each
 * row's test case come back in `entityPermissions`, keyed by test case id, as
 * the incident listing answers; `testCases` supplies the owners its
 * conditional rules are evaluated against. Records every request.
 */
export const serveIncidents = (
  statuses: TestCaseResolutionStatus[],
  persona: Persona = ADMIN,
  testCases: TestCase[] = []
) => {
  const calls: URL[] = [];
  worker.use(
    http.get(
      '/api/v1/dataQuality/testCases/testCaseIncidentStatus/search/list',
      ({ request }) => {
        const url = new URL(request.url);
        calls.push(url);
        const origin = url.searchParams.get('originEntityFQN');
        const newest = new Map<string, TestCaseResolutionStatus>();
        for (const status of statuses) {
          const current = newest.get(status.stateId ?? '');
          if (!current || (status.timestamp ?? 0) > (current.timestamp ?? 0)) {
            newest.set(status.stateId ?? '', status);
          }
        }
        const candidates =
          url.searchParams.get('latest') === 'true'
            ? [...newest.values()]
            : statuses;
        const matchesParams = (status: TestCaseResolutionStatus) =>
          Object.entries(INCIDENT_FILTERS).every(([param, field]) => {
            const wanted = url.searchParams.get(param);

            return !wanted || field(status) === wanted;
          });
        const inOrigin = (status: TestCaseResolutionStatus) =>
          !origin ||
          Boolean(
            status.testCaseReference?.fullyQualifiedName?.startsWith(
              `${origin}.`
            )
          );
        const rows = candidates.filter(
          (status) => matchesParams(status) && inOrigin(status)
        );
        const page = offsetPage(rows, url);

        return HttpResponse.json(
          url.searchParams.get('includePermissions') === 'true'
            ? {
                ...page,
                entityPermissions: Object.fromEntries(
                  page.data.map(({ testCaseReference }) => [
                    testCaseReference?.id,
                    permissionsFor(
                      persona,
                      ResourceEntity.TEST_CASE,
                      testCases.find(({ id }) => id === testCaseReference?.id)
                    ),
                  ])
                ),
              }
            : page
        );
      }
    )
  );

  return calls;
};

/**
 * The assignee filter's options: POST /search/aggregate on the incident index,
 * one bucket per assignee with its latest record (`top_hits#top`), as
 * useIncidentAssignees reads it. Other aggregations fall through.
 */
export const serveIncidentAssignees = (assignees: EntityReference[]) =>
  worker.use(
    http.post('/api/v1/search/aggregate', async ({ request }) => {
      const body = (await request.clone().json()) as { index?: string };
      if (body.index !== 'testCaseResolutionStatus') {
        return undefined;
      }

      return HttpResponse.json({
        hits: { total: { value: 0 }, hits: [] },
        aggregations: {
          'sterms#testCaseResolutionStatusDetails.assignee.id': {
            buckets: assignees.map((assignee) => ({
              key: assignee.id,
              doc_count: 1,
              'top_hits#top': {
                hits: {
                  hits: [
                    {
                      _source: {
                        testCaseResolutionStatusDetails: { assignee },
                      },
                    },
                  ],
                },
              },
            })),
          },
        },
      });
    })
  );

const EMPTY_REPORT: DataQualityReport = { data: [], metadata: {} };

/**
 * GET /dataQuality/testSuites/dataQualityReport and its POST `/batch` form,
 * which the Data Quality pages use for their summary counts
 * (`src/rest/dataQualityReportBatcher.ts`). `answer` returns the report for one
 * request (`index`, `q`, `aggregationQuery`); by default every report is empty.
 * Records every request.
 */
export const serveDataQualityReport = (
  answer: (request: DataQualityReportRequest) => DataQualityReport = () =>
    EMPTY_REPORT
) => {
  const requests: DataQualityReportRequest[] = [];
  worker.use(
    http.get(
      '/api/v1/dataQuality/testSuites/dataQualityReport',
      ({ request }) => {
        const url = new URL(request.url);
        const one: DataQualityReportRequest = {
          key: '',
          q: url.searchParams.get('q') ?? '',
          index: url.searchParams.get('index') ?? '',
          aggregationQuery: url.searchParams.get('aggregationQuery') ?? '',
        };
        requests.push(one);

        return HttpResponse.json(answer(one));
      }
    ),
    http.post(
      '/api/v1/dataQuality/testSuites/dataQualityReport/batch',
      async ({ request }) => {
        const body = (await request.json()) as DataQualityReportBatchRequest;
        requests.push(...body.requests);

        return HttpResponse.json({
          results: body.requests.map((one) => ({
            key: one.key,
            report: answer(one),
          })),
        });
      }
    )
  );

  return requests;
};

/** What the table's profiler tabs load on mount, for a table with no profile yet. */
export const serveTableProfile = (table = makeTable()) => {
  const base = `/api/v1/tables/${table.fullyQualifiedName}`;
  worker.use(
    http.get(`${base}/tableProfile`, () => HttpResponse.json(EMPTY_LIST)),
    http.get(`${base}/systemProfile`, () => HttpResponse.json(EMPTY_LIST)),
    http.get(`${base}/tableProfile/latest`, () => HttpResponse.json(table))
  );
};

/**
 * Personas with exact grants, served with `servePersona`. Unlike the
 * Playwright policies, none inherits DataConsumer's ViewAll on every resource,
 * so each grants only what its name says plus the view grants its page needs.
 * The `/data-quality/*` routes are guarded by test suite view
 * (`AuthenticatedAppRouter.tsx`), so a test that opens them with a test case
 * persona adds `testSuite: [ViewBasic]`.
 */
export const persona = (
  name: string,
  i: number,
  allowedOn: Persona['allowedOn']
): Persona => ({
  user: {
    id: uid('0a8f0c1e', 0xd0 + i),
    name: `pw_${name}`,
    displayName: `PW ${name}`,
    fullyQualifiedName: `pw_${name}`,
    email: `pw_${name}@open-metadata.org`,
    isAdmin: false,
    isBot: false,
    teams: [],
    roles: [],
  },
  allowed: [],
  allowedOn,
});

const TABLE_TESTS_VIEW = [
  Operation.ViewBasic,
  Operation.ViewTests,
] satisfies Operation[];

export const TEST_CASE_VIEWER = persona('test_case_viewer', 6, {
  [ResourceEntity.TEST_CASE]: [Operation.ViewBasic],
  [ResourceEntity.TABLE]: TABLE_TESTS_VIEW,
});

export const TEST_CASE_CREATOR = persona('test_case_creator', 7, {
  [ResourceEntity.TEST_CASE]: [Operation.Create, Operation.ViewBasic],
  [ResourceEntity.TABLE]: TABLE_TESTS_VIEW,
});

export const TEST_CASE_DELETER = persona('test_case_deleter', 8, {
  [ResourceEntity.TEST_CASE]: [Operation.Delete, Operation.ViewBasic],
  [ResourceEntity.TABLE]: TABLE_TESTS_VIEW,
});

export const TEST_CASE_EDITOR = persona('test_case_editor', 9, {
  [ResourceEntity.TEST_CASE]: [Operation.EditAll, Operation.ViewAll],
  [ResourceEntity.TABLE]: TABLE_TESTS_VIEW,
});

export const TABLE_TESTS_CREATOR = persona('table_tests_creator', 10, {
  [ResourceEntity.TEST_CASE]: [Operation.ViewBasic],
  [ResourceEntity.TABLE]: [Operation.CreateTests, ...TABLE_TESTS_VIEW],
});

export const TABLE_TESTS_EDITOR = persona('table_tests_editor', 11, {
  [ResourceEntity.TEST_CASE]: [Operation.ViewBasic],
  [ResourceEntity.TABLE]: [Operation.EditTests, ...TABLE_TESTS_VIEW],
});

export const TABLE_TESTS_VIEWER = persona('table_tests_viewer', 12, {
  [ResourceEntity.TABLE]: TABLE_TESTS_VIEW,
  [ResourceEntity.TEST_SUITE]: [Operation.ViewBasic],
});

/** Manages test suites, and views test cases so the server lists a suite's rows. */
export const TEST_SUITE_MANAGER = persona('test_suite_manager', 13, {
  [ResourceEntity.TEST_SUITE]: [
    Operation.Create,
    Operation.EditAll,
    Operation.ViewAll,
  ],
  [ResourceEntity.TEST_CASE]: [Operation.ViewBasic],
});

/** Edits test suites but cannot delete them. */
export const TEST_SUITE_EDITOR = persona('test_suite_editor', 14, {
  [ResourceEntity.TEST_SUITE]: [Operation.EditAll, Operation.ViewAll],
});

/** A failed-rows sample as GET …/testCases/:id/failedRowsSample returns it. */
export const makeFailedRowsSample = (): TableData => ({
  columns: ['id', 'amount'],
  rows: [
    ['1', '-10'],
    ['2', '-20'],
  ],
});

/**
 * A suite pipeline of `testCase`'s table suite, as GET
 * /services/ingestionPipelines lists it: enabled, deployed and unscheduled.
 */
export const makeSuitePipeline = (
  testCase: TestCase,
  overrides: Partial<IngestionPipeline> = {}
): IngestionPipeline => ({
  id: uid('91be0000', 1),
  name: 'suite_pipeline',
  fullyQualifiedName: `${testCase.testSuite?.fullyQualifiedName}.suite_pipeline`,
  pipelineType: PipelineType.TestSuite,
  enabled: true,
  deployed: true,
  airflowConfig: {},
  sourceConfig: { config: {} },
  service: testCase.testSuite,
  pipelineStatuses: [],
  ...overrides,
});

/**
 * The ChangeDescription EntityRepository records for a PATCH: each changed
 * top-level field with its values as they are (`recordChange` without
 * `jsonValue`).
 */
const changeOf = (before: TestCase, after: TestCase): ChangeDescription => {
  const change: ChangeDescription = {
    fieldsAdded: [],
    fieldsUpdated: [],
    fieldsDeleted: [],
    previousVersion: before.version,
  };
  const fields = new Set([...Object.keys(before), ...Object.keys(after)]);
  for (const name of fields) {
    const oldValue = before[name as keyof TestCase];
    const newValue = after[name as keyof TestCase];
    if (
      name !== 'version' &&
      JSON.stringify(oldValue) !== JSON.stringify(newValue)
    ) {
      if (isUndefined(oldValue)) {
        change.fieldsAdded?.push({ name, newValue });
      } else if (isUndefined(newValue)) {
        change.fieldsDeleted?.push({ name, oldValue });
      } else {
        change.fieldsUpdated?.push({ name, oldValue, newValue });
      }
    }
  }

  return change;
};

export interface TestCasePageOptions {
  /** The open incident; its task can be read and transitioned. */
  incident?: TestCaseResolutionStatus;
  /** The stored failed-rows sample; 404 without one, as TestCaseResource answers. */
  failedRows?: TableData;
  /**
   * The runs the results list holds; by default the test case's latest result.
   * The list answers only the runs inside the request's `startTs`..`endTs`, so
   * a run the page should show is dated inside its range (by default the last
   * 30 days; `makeTestCase`'s own result is dated 2023 and falls outside it).
   */
  results?: TestCaseResult[];
  /** Merged into the definition GET /testDefinitions/:id returns. */
  testDefinition?: Partial<TestDefinition>;
  /** The suite pipelines GET /services/ingestionPipelines lists, or `error` for a 500. */
  pipelines?: IngestionPipeline[] | 'error';
}

const serverError = () =>
  HttpResponse.json(
    { code: 500, message: 'Internal Server Error' },
    { status: 500 }
  );

/**
 * Serves what the test case details page (`/test-case/:fqn`, and in AI mode
 * `/observability/test-case/:fqn`) reads: the test case, its definition and
 * results, its suite pipelines, the incident (with its task) when one is
 * given, the failed-rows sample when one is given, and what the parameter
 * edit form lists.
 *
 * Writes behave like the server's: a test case PATCH bumps the version by 0.1
 * and records the change, which the version history then lists; an incident
 * task transition moves the incident to the transition's status; a sample
 * DELETE removes the sample. Each request is recorded on the returned server.
 * The results list keeps only runs inside `startTs`..`endTs` and answers 500
 * while `failResults` is set.
 */
export const serveTestCasePage = (
  testCase: TestCase,
  {
    incident,
    failedRows,
    results = testCase.testCaseResult ? [testCase.testCaseResult] : [],
    testDefinition: definitionOverrides,
    pipelines = [],
  }: TestCasePageOptions = {}
) => {
  let storedIncident = incident;
  let storedSample = failedRows;
  const server = {
    incidentPatches: [] as PatchOperation[][],
    transitions: [] as ResolveTask[],
    sampleRequests: 0,
    deletedSamples: [] as string[],
    patches: [] as PatchOperation[][],
    resultRequests: [] as URL[],
    failResults: false,
  };
  const testDefinition: TestDefinition = {
    ...testCase.testDefinition,
    name: testCase.testDefinition.name ?? '',
    testPlatforms: [],
    parameterDefinition: [],
    ...definitionOverrides,
  };
  const incidentTask: Task | undefined = incident && {
    id: incident.stateId ?? '',
    taskId: 'TASK-00001',
    name: 'TASK-00001',
    category: TaskCategory.Incident,
    type: TaskType.IncidentResolution,
    status: TaskStatus.Open,
    createdBy: { id: ADMIN.user.id, type: 'user' },
  };
  const versions: TestCase[] = [
    {
      ...testCase,
      version: testCase.version ?? 0.1,
      incidentId: incident?.stateId,
    },
  ];
  const latest = () => versions[versions.length - 1];

  const entity = serveEntity('dataQuality/testCases', {
    ...latest(),
    id: testCase.id ?? '',
  });
  // The results tab's run details card reads the test case's table.
  serveEntity('tables', makeTable());
  worker.use(
    http.patch('/api/v1/dataQuality/testCases/:id', async ({ request }) => {
      const ops = (await request.json()) as PatchOperation[];
      server.patches.push(ops);
      const before = latest();
      const patched = applyPatch(deepClone(before), ops)
        .newDocument as TestCase;
      const version = Math.round(((before.version ?? 0.1) + 0.1) * 10) / 10;
      const next = {
        ...patched,
        version,
        changeDescription: changeOf(before, patched),
      };
      versions.push(next);
      entity.replace({ ...next, id: testCase.id ?? '' });

      return HttpResponse.json(next);
    }),
    http.get('/api/v1/dataQuality/testCases/:id/versions', () => {
      const history: EntityHistory = {
        entityType: 'testCase',
        versions: [...versions].reverse().map((entry) => JSON.stringify(entry)),
      };

      return HttpResponse.json(history);
    }),
    http.get(
      '/api/v1/dataQuality/testCases/:id/versions/:version',
      ({ params }) => {
        const entry = versions.find(
          ({ version }) => String(version) === params.version
        );

        return entry
          ? HttpResponse.json(entry)
          : HttpResponse.json({ code: 404 }, { status: 404 });
      }
    ),
    http.get('/api/v1/dataQuality/testDefinitions/:id', () =>
      HttpResponse.json(testDefinition)
    ),
    // What the parameter edit form lists: this definition, and no dimensions.
    http.get('/api/v1/dataQuality/testDefinitions', () =>
      HttpResponse.json({ data: [testDefinition], paging: { total: 1 } })
    ),
    http.get('/api/v1/dataQuality/dimensions', () =>
      HttpResponse.json(EMPTY_LIST)
    ),
    http.get(
      '/api/v1/dataQuality/testCases/testCaseResults/:fqn',
      ({ request }) => {
        const url = new URL(request.url);
        server.resultRequests.push(url);
        const startTs = Number(url.searchParams.get('startTs') ?? -Infinity);
        const endTs = Number(url.searchParams.get('endTs') ?? Infinity);
        const inRange = results.filter(
          ({ timestamp }) => timestamp >= startTs && timestamp <= endTs
        );

        return server.failResults
          ? serverError()
          : HttpResponse.json({
              data: inRange,
              paging: { total: inRange.length },
            });
      }
    ),
    http.get('/api/v1/services/ingestionPipelines', () =>
      pipelines === 'error'
        ? serverError()
        : HttpResponse.json({
            data: pipelines,
            paging: { total: pipelines.length },
          })
    ),
    http.get(
      '/api/v1/dataQuality/testCases/testCaseIncidentStatus/stateId/:stateId',
      () =>
        HttpResponse.json({
          data: storedIncident ? [storedIncident] : [],
          paging: { total: storedIncident ? 1 : 0 },
        })
    ),
    http.patch(
      '/api/v1/dataQuality/testCases/testCaseIncidentStatus/:id',
      async ({ request }) => {
        const ops = (await request.json()) as PatchOperation[];
        server.incidentPatches.push(ops);
        const severity = ops.find((op) => op.path === '/severity');
        if (storedIncident && severity && 'value' in severity) {
          storedIncident = {
            ...storedIncident,
            severity: severity.value as Severities,
          };
        }

        return HttpResponse.json(storedIncident);
      }
    ),
    // `/tasks/count` (the tab's task count) falls through to its own handler.
    http.get('/api/v1/tasks/:id', ({ params }) => {
      if (params.id === 'count') {
        return undefined;
      }

      return incidentTask
        ? HttpResponse.json(incidentTask)
        : HttpResponse.json({ code: 404 }, { status: 404 });
    }),
    // The task transition is mirrored into the incident's status
    // (IncidentTcrsSyncHandler).
    http.post('/api/v1/tasks/:id/resolve', async ({ request }) => {
      const transition = (await request.json()) as ResolveTask;
      server.transitions.push(transition);
      const status = TRANSITION_STATUS[transition.transitionId ?? ''];
      if (storedIncident && status) {
        storedIncident = {
          ...storedIncident,
          testCaseResolutionStatusType: status,
        };
      }

      return HttpResponse.json(incidentTask);
    }),
    http.get('/api/v1/dataQuality/testCases/:id/failedRowsSample', () => {
      server.sampleRequests++;

      return storedSample
        ? HttpResponse.json(storedSample)
        : HttpResponse.json({ code: 404 }, { status: 404 });
    }),
    http.delete(
      '/api/v1/dataQuality/testCases/:id/failedRowsSample',
      ({ params }) => {
        server.deletedSamples.push(String(params.id));
        storedSample = undefined;

        return HttpResponse.json(testCase);
      }
    )
  );

  return server;
};

/** The server holds every parameter value as a string (`"true"`, not `true`). */
const storedAsStrings = (testCase: TestCase): TestCase => ({
  ...testCase,
  parameterValues: testCase.parameterValues?.map(({ name, value }) => ({
    name,
    value: value === undefined ? value : String(value),
  })),
});

/**
 * POST, PATCH and DELETE /dataQuality/testCases. A created test case joins
 * `testCases`, so a list served from that array (`serveTestCases`) shows it; a
 * PATCH applies the JSON patch to it and a DELETE removes it, as
 * TestCaseResource does. Records each created body, each patch and each
 * DELETE's query string.
 */
export const serveTestCaseWrites = (
  testCases: TestCase[],
  definitions: TestDefinition[]
) => {
  const server = {
    created: [] as CreateTestCase[],
    patches: [] as PatchOperation[][],
    deletes: [] as string[],
  };
  worker.use(
    http.post('/api/v1/dataQuality/testCases', async ({ request }) => {
      const body = (await request.json()) as CreateTestCase;
      server.created.push(body);
      const entityFQN = body.entityLink
        .replace(/^<#E::table::/, '')
        .replace(/>$/, '')
        .replace('::columns::', '.');
      const definition = definitions.find(
        ({ fullyQualifiedName }) => fullyQualifiedName === body.testDefinition
      );
      const created: TestCase = storedAsStrings({
        ...body,
        id: uid('7e57ca5e', server.created.length),
        fullyQualifiedName: `${entityFQN}.${body.name}`,
        entityFQN,
        // The server resolves the dimension's name to its reference.
        dataQualityDimension: body.dataQualityDimension
          ? reference(
              { name: body.dataQualityDimension },
              'dataQualityDimension'
            )
          : undefined,
        testDefinition: reference(
          { ...definition, name: body.testDefinition },
          'testDefinition'
        ),
        testSuite: reference(makeBasicTestSuite(), 'testSuite'),
        testSuites: [makeBasicTestSuite()],
        deleted: false,
      });
      testCases.push(created);

      return HttpResponse.json(created, { status: 201 });
    }),
    http.patch(
      '/api/v1/dataQuality/testCases/:id',
      async ({ params, request }) => {
        const ops = (await request.json()) as PatchOperation[];
        server.patches.push(ops);
        const index = testCases.findIndex(({ id }) => id === params.id);
        testCases[index] = storedAsStrings(
          applyPatch(deepClone(testCases[index]), ops).newDocument
        );

        return HttpResponse.json(testCases[index]);
      }
    ),
    http.delete('/api/v1/dataQuality/testCases/:id', ({ params, request }) => {
      server.deletes.push(new URL(request.url).search);
      const index = testCases.findIndex(({ id }) => id === params.id);
      const [deleted] = testCases.splice(index, 1);

      return HttpResponse.json(deleted);
    })
  );

  return server;
};

/**
 * The test suite pipelines. GET /services/ingestionPipelines lists the
 * pipelines of the requested `testSuite`; POST creates one, which later lists
 * show, with its service resolved from `suites` as the server resolves the
 * reference; POST …/deploy/:id deploys it. Records each created body and each
 * deployed id.
 */
export const serveTestSuitePipelines = (
  suites: TestSuite[] = [],
  pipelines: IngestionPipeline[] = []
) => {
  const server = {
    created: [] as CreateIngestionPipeline[],
    deployed: [] as string[],
  };
  worker.use(
    http.get('/api/v1/services/ingestionPipelines', ({ request }) => {
      const url = new URL(request.url);
      const testSuite = url.searchParams.get('testSuite');
      const rows = pipelines.filter(
        (pipeline) =>
          !testSuite || pipeline.service?.fullyQualifiedName === testSuite
      );

      return HttpResponse.json(cursorPage(rows, url));
    }),
    http.post('/api/v1/services/ingestionPipelines', async ({ request }) => {
      const body = (await request.json()) as CreateIngestionPipeline;
      server.created.push(body);
      const suite = suites.find(({ id }) => id === body.service.id);
      const service = suite ? reference(suite, 'testSuite') : body.service;
      const created: IngestionPipeline = {
        ...body,
        domains: undefined,
        id: uid('919e11e0', server.created.length),
        fullyQualifiedName: `${service.fullyQualifiedName}.${body.name}`,
        service,
        deployed: false,
        enabled: true,
      };
      pipelines.push(created);

      return HttpResponse.json(created, { status: 201 });
    }),
    http.post(
      '/api/v1/services/ingestionPipelines/deploy/:id',
      ({ params }) => {
        server.deployed.push(String(params.id));

        return HttpResponse.json({ code: 200 });
      }
    )
  );

  return server;
};

/**
 * One group of open incidents as GET …/testCaseIncidentStatus/incidentGroups
 * returns it: a table group is keyed by FQN, any other by entity id.
 */
export const makeIncidentGroup = (
  groupBy: IncidentGroupBy,
  entity: Pick<
    TestCaseIncidentGroup,
    'id' | 'name' | 'fullyQualifiedName' | 'displayName'
  >,
  overrides: Partial<TestCaseIncidentGroup> = {}
): TestCaseIncidentGroup => ({
  ...entity,
  groupBy,
  incidentCount: 1,
  statusCounts: [
    {
      status: GroupStatusTypes.Assigned,
      count: overrides.incidentCount ?? 1,
    },
  ],
  firstSeen: RESULT_TIMESTAMP,
  lastSeen: RESULT_TIMESTAMP,
  ...overrides,
});

/** A table group's FQN, any other group's entity id. */
const incidentGroupKey = (group: TestCaseIncidentGroup) =>
  group.groupBy === IncidentGroupBy.Table ? group.fullyQualifiedName : group.id;

const GROUP_SEVERITY_RANK = (group: TestCaseIncidentGroup) =>
  group.severity ? Number(group.severity.replace('Severity', '')) : 6;

const GROUP_SORT: Record<
  string,
  (a: TestCaseIncidentGroup, b: TestCaseIncidentGroup) => number
> = {
  incidentCount: (a, b) => a.incidentCount - b.incidentCount,
  // Severity1 is the worst, so descending puts it first.
  severity: (a, b) => GROUP_SEVERITY_RANK(b) - GROUP_SEVERITY_RANK(a),
  lastSeen: (a, b) => (a.lastSeen ?? 0) - (b.lastSeen ?? 0),
};

/**
 * The grouped incident listing. GET …/incidentGroups answers the groups of
 * the requested `groupBy`, narrowed by the repeatable `status` (a status the
 * group counts) and `severity` (`none` is no severity) params and by `group`
 * (a table group's FQN, any other's id), ordered by `sortField`/`sortType`
 * (incident count by default) and paged by `page`/`limit`. GET
 * …/testCaseIncidentStatus lists a group's incidents: those of `testCases`
 * matching `originEntityFQN` (the test case's table), `testDefinition`,
 * `testCaseFQN`, the `severity` list and the `testCaseResolutionStatusType`
 * list. Records every request of both. Register it after `serveTestCasePage`,
 * whose `/dataQuality/testCases/:id` read also matches the incident list.
 */
export const serveIncidentGroups = (
  groups: TestCaseIncidentGroup[],
  incidents: TestCaseResolutionStatus[] = [],
  testCases: TestCase[] = []
) => {
  const server = { groupRequests: [] as URL[], incidentRequests: [] as URL[] };
  const testCaseOf = (incident: TestCaseResolutionStatus) =>
    testCases.find(({ id }) => id === incident.testCaseReference?.id);
  worker.use(
    http.get(
      '/api/v1/dataQuality/testCases/testCaseIncidentStatus/incidentGroups',
      ({ request }) => {
        const url = new URL(request.url);
        server.groupRequests.push(url);
        const params = url.searchParams;
        const statuses = params.getAll('status');
        const severities = params.getAll('severity');
        const key = params.get('group');
        const keep: ((group: TestCaseIncidentGroup) => boolean)[] = [
          (group) => group.groupBy === params.get('groupBy'),
          (group) =>
            !statuses.length ||
            Boolean(
              group.statusCounts?.some(({ status }) =>
                statuses.includes(status)
              )
            ),
          (group) =>
            !severities.length || severities.includes(group.severity ?? 'none'),
          (group) => key === null || incidentGroupKey(group) === key,
        ];
        const rows = groups.filter((group) =>
          keep.every((test) => test(group))
        );
        rows.sort(GROUP_SORT[params.get('sortField') ?? 'incidentCount']);
        if (params.get('sortType') !== 'asc') {
          rows.reverse();
        }
        const limit = Number(params.get('limit') ?? 10);
        const start = (Number(params.get('page') ?? 1) - 1) * limit;

        return HttpResponse.json({
          data: rows.slice(start, start + limit),
          paging: { total: rows.length },
        });
      }
    ),
    http.get(
      '/api/v1/dataQuality/testCases/testCaseIncidentStatus',
      ({ request }) => {
        const url = new URL(request.url);
        server.incidentRequests.push(url);
        const params = url.searchParams;
        const matches = (value: string | undefined, param: string) =>
          !params.has(param) || value === params.get(param);
        const inList = (value: string | undefined, param: string) =>
          !params.has(param) || csv(url, param).includes(value ?? 'none');
        const keep: ((incident: TestCaseResolutionStatus) => boolean)[] = [
          (incident) =>
            matches(testCaseOf(incident)?.entityFQN, 'originEntityFQN'),
          (incident) =>
            matches(
              testCaseOf(incident)?.testDefinition.fullyQualifiedName,
              'testDefinition'
            ),
          (incident) =>
            matches(testCaseOf(incident)?.fullyQualifiedName, 'testCaseFQN'),
          (incident) => inList(incident.severity, 'severity'),
          (incident) =>
            inList(
              incident.testCaseResolutionStatusType,
              'testCaseResolutionStatusType'
            ),
        ];
        const rows = incidents.filter((incident) =>
          keep.every((test) => test(incident))
        );

        return HttpResponse.json({
          data: rows,
          paging: { total: rows.length },
        });
      }
    )
  );

  return server;
};

/**
 * A reload: unmounts the app and drops every cached query, so `mount` starts
 * the page from its URL alone.
 */
export const remount = async (mount: () => Promise<unknown>) => {
  await cleanup();
  queryClient.clear();
  await mount();
};
