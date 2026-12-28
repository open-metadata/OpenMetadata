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
import { http, HttpResponse } from 'msw';
import { ResourceEntity } from '../../../enums/permissions.enum';
import { Operation } from '../../../generated/entity/policies/policy';
import { User } from '../../../generated/entity/teams/user';
import { EntityReference } from '../../../generated/type/entityReference';
import { worker } from '../msw';
import { ADMIN_USER } from './user';

/**
 * A persona is what the server would answer for a signed-in user: the user
 * itself and the operations its roles allow. Operations come from the seeded
 * policies in openmetadata-service/src/main/resources/json/data/, so a test
 * renders exactly the controls that user would get.
 */
export interface Persona {
  user: User;
  /** Unconditional allow rules on every resource. */
  allowed: Operation[];
  /** Unconditional allow rules that name one resource (e.g. `task`). */
  allowedOn?: Record<string, Operation[]>;
  /** Allow rules with an `isOwner()` condition. */
  ifOwner?: Operation[];
  /** Allow rules with a `noOwner()` condition, by the resource they name. */
  ifNoOwnerOn?: Record<string, Operation[]>;
  /** Unconditional deny rules on every resource; a deny beats any allow and
   *  covers what it subsumes (EditAll denies EditTier). */
  denied?: Operation[];
  /** Unconditional deny rules that name one resource (e.g. `ingestionPipeline`). */
  deniedOn?: Record<string, Operation[]>;
}

/**
 * A user with `isAdmin`: PolicyEvaluator answers every operation `allow`
 * without consulting any policy.
 */
export const ADMIN: Persona = {
  user: ADMIN_USER,
  allowed: [],
};

/**
 * DataSteward role (DataStewardPolicy) plus what every user inherits from the
 * Organization team (DataConsumer role, OrganizationPolicy), for a user who
 * does not own the entity.
 */
export const DATA_STEWARD: Persona = {
  user: {
    id: '0a8f0c1e-0000-4000-8000-0000000000d5',
    name: 'pw_data_steward',
    displayName: 'PW Data Steward',
    fullyQualifiedName: 'pw_data_steward',
    email: 'pw_data_steward@open-metadata.org',
    isAdmin: false,
    isBot: false,
    teams: [],
    roles: [
      {
        id: '0a8f0c1e-0000-4000-8000-0000000000e1',
        type: 'role',
        name: 'DataSteward',
      },
    ],
  },
  allowed: [
    Operation.ViewAll,
    Operation.EditDescription,
    Operation.EditDisplayName,
    Operation.EditLineage,
    Operation.EditOwners,
    Operation.EditTags,
    Operation.EditTier,
    Operation.EditGlossaryTerms,
    Operation.EditCertification,
    Operation.Trigger,
    Operation.CollaborateAll,
  ],
};

/** The resources OrganizationPolicy-NoOwner-Rule names in the seed. */
export const CLAIMABLE_DATA_ASSETS = [
  'apiCollection',
  'apiEndpoint',
  'chart',
  'container',
  'dashboard',
  'dashboardDataModel',
  'database',
  'databaseSchema',
  'directory',
  'file',
  'llmModel',
  'mcpServer',
  'metric',
  'mlmodel',
  'pipeline',
  'query',
  'report',
  'searchIndex',
  'spreadsheet',
  'storedProcedure',
  'table',
  'topic',
  'worksheet',
];

/**
 * DataConsumer role (DataConsumerPolicy, TaskAuthorPolicy) plus
 * OrganizationPolicy, which every user inherits, for a user who does not own
 * the entity. TaskAuthorPolicy is left out: each of its rules is conditional
 * on the task's filer/assignee, so it never allows anything on a data asset.
 */
export const DATA_CONSUMER: Persona = {
  user: {
    id: '0a8f0c1e-0000-4000-8000-0000000000c5',
    name: 'pw_data_consumer',
    displayName: 'PW Data Consumer',
    fullyQualifiedName: 'pw_data_consumer',
    email: 'pw_data_consumer@open-metadata.org',
    isAdmin: false,
    isBot: false,
    teams: [],
    roles: [
      {
        id: '0a8f0c1e-0000-4000-8000-0000000000e2',
        type: 'role',
        name: 'DataConsumer',
      },
    ],
  },
  allowed: [
    Operation.ViewAll,
    Operation.EditDescription,
    Operation.EditTags,
    Operation.EditGlossaryTerms,
    Operation.EditTier,
    Operation.EditCertification,
    Operation.CreateTask,
    Operation.EditTask,
    Operation.ExecuteSparqlQuery,
    Operation.CollaborateAll,
  ],
  allowedOn: {
    task: [Operation.Create],
    conversation: [Operation.Create],
    contextMemory: [Operation.Create],
  },
  ifOwner: [Operation.All],
  ifNoOwnerOn: Object.fromEntries(
    CLAIMABLE_DATA_ASSETS.map((resource) => [resource, [Operation.EditOwners]])
  ),
};

/** Operations an allow rule must name; `All` does not grant them (CompiledRule). */
const EXPLICIT_ONLY = new Set([
  Operation.Impersonate,
  Operation.ExecuteSparqlQuery,
]);

/**
 * Mirrors CompiledRule.matchOperation: `All` matches every operation, `ViewAll`
 * every View* and `EditAll` every Edit* one. Unmatched operations come back
 * `notAllow`, not `deny`; `deny` only results from an explicit deny rule.
 */
/** The rules that match `operation` by subsumption: All, and ViewAll, EditAll or CollaborateAll. */
const subsumersOf = (operation: Operation): Operation[] => {
  if (operation.startsWith('View')) {
    return [Operation.All, Operation.ViewAll, operation];
  }

  if (operation.startsWith('Edit')) {
    return [Operation.All, Operation.EditAll, operation];
  }

  if (operation === Operation.Comment || operation === Operation.Suggest) {
    return [Operation.All, Operation.CollaborateAll, operation];
  }

  return [Operation.All, operation];
};

const grantedBy = (operation: Operation): Operation[] =>
  EXPLICIT_ONLY.has(operation) ? [operation] : subsumersOf(operation);

/**
 * Deny rules subsume too, and only Impersonate is exempt
 * (EXPLICIT_GRANT_ONLY_OPERATIONS): a deny on All still denies
 * ExecuteSparqlQuery, which an allow on All does not grant.
 */
const deniedBy = (operation: Operation): Operation[] =>
  operation === Operation.Impersonate ? [operation] : subsumersOf(operation);

const isAllowed = (allowed: Operation[], operation: Operation) =>
  grantedBy(operation).some((grant) => allowed.includes(grant));

const isDenied = (denied: Operation[], operation: Operation) =>
  deniedBy(operation).some((deny) => denied.includes(deny));

/**
 * The entity a lookup is about. Without one (the resource-level lookups) the
 * server cannot evaluate a condition, so a conditional rule answers
 * `conditionalAllow`; with one, PolicyEvaluator evaluates it against the
 * entity's owners and answers `allow` or leaves `notAllow`.
 */
type Owned = { owners?: EntityReference[] };

/**
 * The conditional grants whose condition holds. Without an entity every one
 * may hold. `isOwner()` is checked against user owners only: these personas
 * belong to no team. Resource names match ignoring case, as in
 * CompiledRule.matchResource.
 */
const conditionalGrants = (
  { user, ifOwner = [], ifNoOwnerOn = {} }: Persona,
  resource: string,
  entity?: Owned
) => {
  const ifNoOwner =
    Object.entries(ifNoOwnerOn).find(
      ([name]) => name.toLowerCase() === resource.toLowerCase()
    )?.[1] ?? [];
  if (!entity) {
    return [...ifOwner, ...ifNoOwner];
  }
  const owners = entity.owners ?? [];

  return [
    ...(owners.some((owner) => owner.id === user.id) ? ifOwner : []),
    ...(owners.length === 0 ? ifNoOwner : []),
  ];
};

const accessFor = (
  persona: Persona,
  resource: string,
  operation: Operation,
  entity?: Owned
) => {
  if (persona.user.isAdmin) {
    return 'allow';
  }
  if (
    isDenied(
      [...(persona.denied ?? []), ...(persona.deniedOn?.[resource] ?? [])],
      operation
    )
  ) {
    return 'deny';
  }
  const unconditional = [
    ...persona.allowed,
    ...(persona.allowedOn?.[resource] ?? []),
  ];

  if (isAllowed(unconditional, operation)) {
    return 'allow';
  }
  if (isAllowed(conditionalGrants(persona, resource, entity), operation)) {
    return entity ? 'allow' : 'conditionalAllow';
  }

  return 'notAllow';
};

/** What the server answers for one resource, or one entity of it. */
export const permissionsFor = (
  persona: Persona,
  resource: string,
  entity?: Owned
) => ({
  resource,
  permissions: Object.values(Operation).map((operation) => ({
    operation,
    access: accessFor(persona, resource, operation, entity),
  })),
});

/** One entity-level permission lookup: by name (`fqn`) or by `id`. */
export interface PermissionLookup {
  resource: string;
  id?: string;
  fqn?: string;
}

/**
 * Answers every permission lookup the app makes as the persona's server would.
 * `entity` resolves the entity a lookup is about: lookups by id or name
 * evaluate the persona's conditional rules against its owners at request time.
 * A page with one entity can ignore the lookup; a list resolves each row.
 */
export const servePersona = (
  persona: Persona,
  entity: (lookup: PermissionLookup) => Owned = () => ({ owners: [] })
) => {
  worker.use(
    http.get('/api/v1/permissions', () =>
      HttpResponse.json({
        data: Object.values(ResourceEntity).map((resource) =>
          permissionsFor(persona, resource)
        ),
      })
    ),
    http.get('/api/v1/permissions/:resource/name/:fqn', ({ params }) => {
      const resource = String(params.resource);

      return HttpResponse.json(
        permissionsFor(
          persona,
          resource,
          entity({ resource, fqn: String(params.fqn) })
        )
      );
    }),
    http.get('/api/v1/permissions/:resource/:id', ({ params }) => {
      const resource = String(params.resource);

      return HttpResponse.json(
        permissionsFor(
          persona,
          resource,
          entity({ resource, id: String(params.id) })
        )
      );
    }),
    http.get('/api/v1/permissions/:resource', ({ params }) =>
      HttpResponse.json(permissionsFor(persona, String(params.resource)))
    )
  );
};

/**
 * The operations playwright/e2e/Features/Permissions/EntityPermissions.spec.ts
 * allows or denies in one rule, next to a ViewAll allow.
 */
export const ENTITY_OPERATIONS = [
  Operation.EditDescription,
  Operation.EditOwners,
  Operation.EditTier,
  Operation.EditDisplayName,
  Operation.EditTags,
  Operation.EditGlossaryTerms,
  Operation.EditCustomFields,
  Operation.Delete,
  Operation.ViewQueries,
  Operation.ViewSampleData,
  Operation.ViewDataProfile,
  Operation.ViewTests,
  Operation.ViewUsage,
  Operation.EditQueries,
  Operation.EditDataProfile,
  Operation.EditSampleData,
  Operation.EditTests,
  Operation.EditStatus,
  Operation.EditLineage,
];

/** A user whose only role allows ViewAll and every entity operation. */
export const ALLOWED_EVERY_OPERATION: Persona = {
  user: DATA_CONSUMER.user,
  allowed: [Operation.ViewAll, ...ENTITY_OPERATIONS],
};

/**
 * A user whose role allows ViewAll and denies every entity operation; the deny
 * beats ViewAll, so the View* operations in the list are closed too. They
 * comment and suggest, which every user may through the Organization team.
 */
export const DENIED_EVERY_OPERATION: Persona = {
  user: DATA_CONSUMER.user,
  allowed: [Operation.ViewAll, Operation.CollaborateAll],
  denied: ENTITY_OPERATIONS,
};
