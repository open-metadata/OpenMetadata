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
import { omit } from 'lodash';
import { http, HttpResponse } from 'msw';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { CreateTestDefinition } from '../../../generated/api/tests/createTestDefinition';
import { Operation } from '../../../generated/entity/policies/policy';
import {
  EntityType,
  ProviderType,
  TestDefinition,
  TestPlatform,
} from '../../../generated/tests/testDefinition';
import { worker } from '../msw';
import { persona } from './dataQuality';
import { named, uid } from './entities';
import { cursorPage } from './paging';
import { ADMIN, permissionsFor, Persona } from './personas';

const TEST_DEFINITIONS_PATH = '/api/v1/dataQuality/testDefinitions';

/** A user-provided TABLE definition on OpenMetadata, enabled. */
export const makeTestDefinition = (
  i: number,
  overrides: Partial<TestDefinition> = {}
): TestDefinition => ({
  ...named('test_definition', i),
  description: `Rule ${i}`,
  entityType: EntityType.Table,
  testPlatforms: [TestPlatform.OpenMetadata],
  provider: ProviderType.User,
  enabled: true,
  parameterDefinition: [],
  ...overrides,
});

const displayNameOf = (definition: TestDefinition) =>
  (definition.displayName || definition.name).toLowerCase();

/** The orderings TestDefinitionDAO offers through `sortField`. */
const SORT_KEYS: Record<string, (definition: TestDefinition) => string> = {
  displayName: displayNameOf,
  entityType: (definition) => definition.entityType ?? '',
  testPlatforms: (definition) => definition.testPlatforms.join(','),
};

/** The `q` search spans what the listing shows, as `testDefinitionSearch` does. */
const searchable = (definition: TestDefinition) =>
  [
    definition.name,
    definition.displayName,
    definition.description,
    definition.entityType,
    ...definition.testPlatforms,
  ]
    .join(' ')
    .toLowerCase();

const listed = (definitions: TestDefinition[], url: URL) => {
  const q = url.searchParams.get('q')?.toLowerCase();
  const entityType = url.searchParams.get('entityType')?.toUpperCase();
  const testPlatform = url.searchParams.get('testPlatform');
  const dataType = url.searchParams.get('supportedDataType');
  const service = url.searchParams.get('supportedService');
  const sortKey = SORT_KEYS[url.searchParams.get('sortField') ?? 'displayName'];
  const direction = url.searchParams.get('sortOrder') === 'desc' ? -1 : 1;

  const keep: ((definition: TestDefinition) => boolean)[] = [
    (definition) => !q || searchable(definition).includes(q),
    (definition) => !entityType || definition.entityType === entityType,
    (definition) =>
      !testPlatform ||
      definition.testPlatforms.some((platform) => platform === testPlatform),
    // TestDefinitionDAO keeps a definition with no data types or services listed.
    (definition) =>
      !dataType ||
      !definition.supportedDataTypes?.length ||
      definition.supportedDataTypes.some((type) => type === dataType),
    (definition) =>
      !service ||
      !definition.supportedServices?.length ||
      definition.supportedServices.includes(service),
  ];

  return definitions
    .filter((definition) => keep.every((test) => test(definition)))
    .sort((a, b) => direction * sortKey(a).localeCompare(sortKey(b)));
};

/** The definitions the server seeds (`json/data/tests`), each given an id. */
export const SEEDED_TEST_DEFINITIONS: TestDefinition[] = Object.values(
  import.meta.glob<TestDefinition>(
    '../../../../../../../../../openmetadata-service/src/main/resources/json/data/tests/*.json',
    { eager: true, import: 'default' }
  )
).map((definition, i) => ({ ...definition, id: uid('5eed0000', i + 1) }));

/** A dimension the edit form offers, as Settings > Data Quality lists it. */
export const ACCURACY_DIMENSION = {
  id: uid('d1e00000', 1),
  name: 'Accuracy',
  displayName: 'Accuracy',
  fullyQualifiedName: 'Accuracy',
};

/**
 * The Test Library endpoints: the cursor-paged list (filters `q`,
 * `entityType`, `testPlatform`, `supportedDataType`, `supportedService`, ordered by `sortField`/`sortOrder` as the
 * server does), GET, POST and PATCH by id and DELETE by name, which change what later
 * list requests return. With `includePermissions=true` each listed row's
 * permissions for `persona` come back in `entityPermissions`, keyed by id.
 * Records each list request, created body, patch and deleted FQN.
 */
export const serveTestDefinitions = (
  definitions: TestDefinition[],
  persona: Persona = ADMIN
) => {
  let stored = definitions.map((definition) => deepClone(definition));
  const server = {
    calls: [] as URL[],
    created: [] as CreateTestDefinition[],
    patches: [] as PatchOperation[][],
    deleted: [] as string[],
  };
  worker.use(
    http.get(TEST_DEFINITIONS_PATH, ({ request }) => {
      const url = new URL(request.url);
      server.calls.push(url);

      const page = cursorPage(listed(stored, url), url);

      return HttpResponse.json(
        url.searchParams.get('includePermissions') === 'true'
          ? {
              ...page,
              entityPermissions: Object.fromEntries(
                page.data.map((definition) => [
                  definition.id,
                  permissionsFor(
                    persona,
                    ResourceEntity.TEST_DEFINITION,
                    definition
                  ),
                ])
              ),
            }
          : page
      );
    }),
    http.get(`${TEST_DEFINITIONS_PATH}/:id`, ({ params }) => {
      const definition = stored.find(({ id }) => id === params.id);

      return definition
        ? HttpResponse.json(definition)
        : HttpResponse.json({ code: 404 }, { status: 404 });
    }),
    http.post(TEST_DEFINITIONS_PATH, async ({ request }) => {
      const body = (await request.json()) as CreateTestDefinition;
      server.created.push(body);
      const created: TestDefinition = {
        // The server resolves domain FQNs to references; the form sends none.
        ...omit(body, 'domains'),
        id: uid('c0ea7ed0', server.created.length),
        fullyQualifiedName: body.name,
        provider: ProviderType.User,
        enabled: true,
      };
      stored = [...stored, created];

      return HttpResponse.json(created, { status: 201 });
    }),
    http.patch(`${TEST_DEFINITIONS_PATH}/:id`, async ({ params, request }) => {
      const ops = (await request.json()) as PatchOperation[];
      server.patches.push(ops);
      stored = stored.map((definition) =>
        definition.id === params.id
          ? applyPatch(deepClone(definition), ops).newDocument
          : definition
      );

      return HttpResponse.json(
        stored.find((definition) => definition.id === params.id)
      );
    }),
    // The edit form lists the dimensions a definition can be classified under.
    http.get('/api/v1/dataQuality/dimensions', () =>
      HttpResponse.json({ data: [ACCURACY_DIMENSION], paging: { total: 1 } })
    ),
    http.delete(`${TEST_DEFINITIONS_PATH}/name/:fqn`, ({ params }) => {
      server.deleted.push(String(params.fqn));
      stored = stored.filter(
        (definition) => definition.fullyQualifiedName !== params.fqn
      );

      return HttpResponse.json({});
    })
  );

  return server;
};

export const TEST_DEFINITION_VIEWER = persona('test_definition_viewer', 15, {
  [ResourceEntity.TEST_DEFINITION]: [Operation.ViewAll],
});

export const TEST_DEFINITION_EDITOR = persona('test_definition_editor', 16, {
  [ResourceEntity.TEST_DEFINITION]: [Operation.ViewAll, Operation.EditAll],
});
