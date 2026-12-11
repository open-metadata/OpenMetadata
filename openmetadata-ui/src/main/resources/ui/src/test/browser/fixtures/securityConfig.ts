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
import { Role } from '../../../generated/entity/teams/role';
import { worker } from '../msw';

export const AUTHORIZER_CONFIG = {
  className: 'org.openmetadata.service.security.DefaultAuthorizer',
  containerRequestFilter: 'org.openmetadata.service.security.JwtFilter',
  adminPrincipals: ['admin'],
  principalDomain: 'open-metadata.org',
  enforcePrincipalDomain: false,
  enableSecureSocketConnection: false,
};

export interface SecurityConfig {
  authenticationConfiguration: Record<string, unknown>;
  authorizerConfiguration: typeof AUTHORIZER_CONFIG;
}

export interface SecurityWrites {
  puts: SecurityConfig[];
  patches: Operation[][];
  validations: SecurityConfig[];
  roleSearches: string[];
  current: () => SecurityConfig;
}

const ROLES: Role[] = [
  {
    id: 'role-data-consumer',
    name: 'DataConsumer',
    displayName: 'Data Consumer',
    fullyQualifiedName: 'DataConsumer',
    policies: [],
  },
  {
    id: 'role-data-steward',
    name: 'DataSteward',
    displayName: 'Data Steward',
    fullyQualifiedName: 'DataSteward',
    policies: [],
  },
];

/** What `/system/security/validate` answers when every check passes. */
export const VALIDATION_PASSED = {
  status: 'success',
  message: 'ok',
  results: [],
  errors: [],
};

/**
 * The security configuration as the server keeps it: PUT stores and returns
 * it, a JSON Patch applies to it (204). Validation answers `validation`
 * (every check passes by default) and records the configuration it was sent.
 */
export const serveSecurityConfig = (
  initial: SecurityConfig,
  validation: Record<string, unknown> = VALIDATION_PASSED
): SecurityWrites => {
  let current = structuredClone(initial);
  const writes: SecurityWrites = {
    puts: [],
    patches: [],
    validations: [],
    roleSearches: [],
    current: () => current,
  };
  worker.use(
    http.get('/api/v1/system/security/config', () =>
      HttpResponse.json(current)
    ),
    http.put('/api/v1/system/security/config', async ({ request }) => {
      current = (await request.json()) as SecurityConfig;
      writes.puts.push(current);

      return HttpResponse.json(current);
    }),
    http.patch('/api/v1/system/security/config', async ({ request }) => {
      const ops = (await request.json()) as Operation[];
      writes.patches.push(ops);
      current = applyPatch(structuredClone(current), ops).newDocument;

      return new HttpResponse(null, { status: 204 });
    }),
    http.post('/api/v1/system/security/validate', async ({ request }) => {
      writes.validations.push((await request.json()) as SecurityConfig);

      return HttpResponse.json(validation);
    }),
    http.get('/api/v1/roles/search', ({ request }) => {
      const q = new URL(request.url).searchParams.get('q')?.toLowerCase();
      if (q) {
        writes.roleSearches.push(q);
      }
      const data = ROLES.filter(
        ({ name }) => !q || name.toLowerCase().includes(q)
      );

      return HttpResponse.json({ data, paging: { total: data.length } });
    })
  );

  return writes;
};

const TEST_LOGIN = '/api/v1/system/security/test-login';

export interface TestLoginResponses {
  start?: Record<string, unknown>;
  credentials?: Record<string, unknown>;
  validateToken?: Record<string, unknown>;
}

export interface TestLoginRequests {
  starts: unknown[];
  credentials: unknown[];
  tokenValidations: unknown[];
}

/**
 * The server side of Test Login: each endpoint answers the given response and
 * records the body the page sent. An endpoint without a response is not served,
 * so a request to it fails the test.
 */
export const serveTestLogin = (
  responses: TestLoginResponses
): TestLoginRequests => {
  const requests: TestLoginRequests = {
    starts: [],
    credentials: [],
    tokenValidations: [],
  };
  const endpoints = [
    { path: 'start', response: responses.start, log: requests.starts },
    {
      path: 'credentials',
      response: responses.credentials,
      log: requests.credentials,
    },
    {
      path: 'validate-token',
      response: responses.validateToken,
      log: requests.tokenValidations,
    },
  ];
  endpoints
    .filter(({ response }) => response)
    .forEach(({ path, response, log }) =>
      worker.use(
        http.post(`${TEST_LOGIN}/${path}`, async ({ request }) => {
          log.push(await request.json());

          return HttpResponse.json(response);
        })
      )
    );

  return requests;
};
