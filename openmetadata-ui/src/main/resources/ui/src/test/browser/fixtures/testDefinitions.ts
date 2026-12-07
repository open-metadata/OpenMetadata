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
import { http, HttpResponse } from 'msw';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { Operation } from '../../../generated/entity/policies/policy';
import {
  EntityType,
  ProviderType,
  TestDefinition,
  TestPlatform,
} from '../../../generated/tests/testDefinition';
import { worker } from '../msw';
import { persona } from './dataQuality';
import { named } from './entities';
import { cursorPage } from './paging';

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
  const sortKey = SORT_KEYS[url.searchParams.get('sortField') ?? 'displayName'];
  const direction = url.searchParams.get('sortOrder') === 'desc' ? -1 : 1;

  const keep: ((definition: TestDefinition) => boolean)[] = [
    (definition) => !q || searchable(definition).includes(q),
    (definition) => !entityType || definition.entityType === entityType,
    (definition) =>
      !testPlatform ||
      definition.testPlatforms.some((platform) => platform === testPlatform),
  ];

  return definitions
    .filter((definition) => keep.every((test) => test(definition)))
    .sort((a, b) => direction * sortKey(a).localeCompare(sortKey(b)));
};

/**
 * The Test Library endpoints: the cursor-paged list (filters `q`,
 * `entityType`, `testPlatform`, ordered by `sortField`/`sortOrder` as the
 * server does), PATCH by id and DELETE by name, which change what later list
 * requests return. Records each list request, patch and deleted FQN.
 */
export const serveTestDefinitions = (definitions: TestDefinition[]) => {
  let stored = definitions.map((definition) => deepClone(definition));
  const server = {
    calls: [] as URL[],
    patches: [] as PatchOperation[][],
    deleted: [] as string[],
  };
  worker.use(
    http.get(TEST_DEFINITIONS_PATH, ({ request }) => {
      const url = new URL(request.url);
      server.calls.push(url);

      return HttpResponse.json(cursorPage(listed(stored, url), url));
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
      HttpResponse.json({ data: [], paging: { total: 0 } })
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
