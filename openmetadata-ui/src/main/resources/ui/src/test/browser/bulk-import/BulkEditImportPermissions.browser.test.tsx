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
/**
 * playwright/e2e/Features/BulkEditImportPermissions.spec.ts: EntityImportRouter
 * opens a bulk edit or import page only when the entity's permission has
 * EditAll, and sends everyone else to 404. A role with EditAll on glossaries,
 * terms, tables, databases, schemas and database services reaches all twelve
 * pages; Data Consumer, Data Steward and a ViewAll-only user reach none. Real
 * routes and permission checks; only the network is mocked. Each persona
 * mirrors the policy the spec created. That the server resolves those
 * policies to these grants on each type has no Java IT, so the spec's tests
 * stay in Playwright.
 */
import { http, HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { page } from 'vitest/browser';
import { Operation } from '../../../generated/entity/policies/policy';
import '../entity-matrix/entityMatrix';
import {
  csvOf,
  ENTITY_UPDATED,
  pushSocket,
  RECURSIVE_HEADER,
  serveCsvExport,
  serveCsvImport,
  TABLE_HEADER,
} from '../fixtures/csvImport';
import {
  DATA_CONSUMER,
  DATA_STEWARD,
  permissionsFor,
  Persona,
  servePersona,
} from '../fixtures/personas';
import { worker } from '../msw';
import { currentUrl, renderApp } from '../renderWithApp';
import { scaled, suiteTimeout } from '../timeouts';
import { withCsvJobs } from './bulkImport';

/** glossaryCsvDocumentation.json's headers. */
const GLOSSARY_HEADER = [
  'parent',
  'name*',
  'displayName',
  'description',
  'synonyms',
  'relatedTerms',
  'references',
  'tags',
  'reviewers',
  'owner',
  'glossaryStatus',
  'color',
  'iconURL',
  'domains',
  'extension',
];

/** Each entity type the spec opens, the endpoint it is read from, and its CSV header. */
const ENTITIES = [
  {
    type: 'glossary',
    endpoint: 'glossaries',
    fqn: 'pw_glossary',
    header: GLOSSARY_HEADER,
  },
  {
    type: 'glossaryTerm',
    endpoint: 'glossaryTerms',
    fqn: 'pw_glossary.pw_term',
    header: GLOSSARY_HEADER,
  },
  {
    type: 'table',
    endpoint: 'tables',
    fqn: 'pw_service.pw_db.pw_schema.pw_table',
    header: TABLE_HEADER,
  },
  {
    type: 'database',
    endpoint: 'databases',
    fqn: 'pw_service.pw_db',
    header: RECURSIVE_HEADER,
  },
  {
    type: 'databaseSchema',
    endpoint: 'databaseSchemas',
    fqn: 'pw_service.pw_db.pw_schema',
    header: RECURSIVE_HEADER,
  },
  {
    type: 'databaseService',
    endpoint: 'services/databaseServices',
    fqn: 'pw_service',
    header: RECURSIVE_HEADER,
  },
];

type Target = (typeof ENTITIES)[number];

/** The spec's editor role: EditAll and friends on the six types, ViewAll on all. */
const BULK_EDITOR: Persona = {
  user: DATA_CONSUMER.user,
  allowed: [Operation.ViewAll],
  allowedOn: Object.fromEntries(
    ENTITIES.map(({ type }) => [
      type,
      [
        Operation.ViewAll,
        Operation.ViewBasic,
        Operation.Create,
        Operation.EditAll,
        Operation.Delete,
      ],
    ])
  ),
};

const VIEW_ONLY: Persona = {
  user: DATA_CONSUMER.user,
  allowed: [Operation.ViewAll],
};

/**
 * What `target`'s bulk pages read: the entity by name, the CSV documentation
 * and job list, and (for bulk edit) an export of the entity's one row.
 */
const serveTarget = ({ endpoint, fqn, header }: Target) => {
  const socket = pushSocket();
  serveCsvImport(header, () => ENTITY_UPDATED, socket);
  serveCsvExport(socket, () =>
    csvOf(header, [header.map((column) => (column === 'name*' ? 'pw' : ''))])
  );
  worker.use(
    http.get(`/api/v1/${endpoint}/name/:fqn`, () =>
      HttpResponse.json({
        id: '7c2e3f90-0000-4000-8000-000000000911',
        name: fqn.split('.').pop(),
        fullyQualifiedName: fqn,
      })
    )
  );

  return withCsvJobs(socket);
};

const ROUTES = ENTITIES.flatMap((target) =>
  (['edit', 'import'] as const).map((kind) => ({
    target,
    kind,
    url: `/bulk/${kind}/${target.type}/${encodeURIComponent(target.fqn)}`,
  }))
);

describe.each<{ label: string; who: Persona; allowed: boolean }>([
  { label: 'an editor with EditAll', who: BULK_EDITOR, allowed: true },
  { label: 'Data Consumer', who: DATA_CONSUMER, allowed: false },
  { label: 'Data Steward', who: DATA_STEWARD, allowed: false },
  { label: 'a view-only user', who: VIEW_ONLY, allowed: false },
])(
  'Bulk pages for $label (open: $allowed)',
  suiteTimeout(120_000),
  ({ who, allowed }) => {
    test.each(ROUTES)(
      'bulk $kind of $target.type',
      async ({ target, kind, url }) => {
        servePersona(who);
        const wrap = serveTarget(target);
        // The router also sends a page to /404 when its permission lookup
        // fails, so answer the lookup here and record the EditAll access it
        // gave: the 404 must follow a lookup that answered notAllow.
        const answered: Array<{ lookup: string; editAll: string }> = [];
        worker.use(
          http.get('/api/v1/permissions/:resource/name/:fqn', ({ params }) => {
            const body = permissionsFor(who, String(params.resource), {
              owners: [],
            });
            answered.push({
              lookup: `${params.resource}/${params.fqn}`,
              editAll:
                body.permissions.find(
                  ({ operation }) => operation === Operation.EditAll
                )?.access ?? '',
            });

            return HttpResponse.json(body);
          })
        );
        await renderApp(url, who.user, { wrap });

        if (allowed) {
          await expect
            .element(
              kind === 'import'
                ? page.getByTestId('upload-file-widget')
                : page.getByCSS('.rdg-header-row'),
              { timeout: scaled(60_000) }
            )
            .toBeVisible();

          expect(currentUrl()).toBe(url);
        } else {
          await expect
            .poll(currentUrl, { timeout: scaled(60_000) })
            .toBe('/404');
        }

        expect(answered).toContainEqual({
          lookup: `${target.type}/${target.fqn}`,
          editAll: allowed ? 'allow' : 'notAllow',
        });
      }
    );
  }
);
