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
import { expect } from 'vitest';
import { page } from 'vitest/browser';
import { EntityType } from '../../../enums/entity.enum';
import { Persona } from '../../../generated/entity/teams/persona';
import { User } from '../../../generated/entity/teams/user';
import {
  CacheState,
  ContextRule,
  ContextSection,
  PersonaContextDefinition,
} from '../../../generated/type/personaContextDefinition';
import { uid } from '../fixtures/entities';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { renderWithToasts } from '../session';
import { scaled } from '../timeouts';

export const PERSONA: Persona = {
  id: uid('5a1c0e00', 1),
  name: 'pw_ai_persona',
  fullyQualifiedName: 'pw_ai_persona',
  displayName: 'PW AI Persona',
  version: 0.2,
  description: '',
  users: [],
};

export const RULE_ID = '33333333-3333-4333-8333-333333333333';
export const CREATED_RULE_ID = '44444444-4444-4444-8444-444444444444';

export const PROBE_RULE: ContextRule = {
  entityType: EntityType.TABLE,
  id: RULE_ID,
  matchedCount: 142,
  maxAssets: 50,
  name: 'Probe rule',
  sections: [ContextSection.Description],
};

export const MARKDOWN = `---
persona: "Business Analyst"
generated_at: "2026-07-10T14:07:00Z"
rules: 1
budget: 400000
tokens_est: 128
---
# Persona context: Business Analyst
## Rule: Semantic layer tables
### Table: ecommerce.public.semantic.dim_customer
One row per customer.`;

export interface PersonaContextDocument {
  bytes: number;
  cacheState: CacheState;
  entitiesIncluded: number;
  generatedAt: number;
  markdown: string;
  tokensEst: number;
  truncated: boolean;
  truncatedCount: number;
}

export const createDocument = (
  markdown = MARKDOWN
): PersonaContextDocument => ({
  bytes: new TextEncoder().encode(markdown).length,
  cacheState: CacheState.Fresh,
  entitiesIncluded: 1,
  generatedAt: Date.now(),
  markdown,
  tokensEst: Math.ceil(markdown.length / 4),
  truncated: false,
  truncatedCount: 0,
});

/** Matched counts and sample names the rule preview answers per entity type. */
const PREVIEW_BY_TYPE: Record<string, { count: number; samples: string[] }> = {
  [EntityType.GLOSSARY_TERM]: {
    count: 143,
    samples: ['Customer Lifetime Value', 'Churn Rate', 'ARR'],
  },
  [EntityType.KNOWLEDGE_PAGE]: {
    count: 18,
    samples: ['Building your first KPI dashboard', 'Metric governance 101'],
  },
  [EntityType.METRIC]: {
    count: 27,
    samples: ['Monthly Active Accounts', 'Net Revenue Retention'],
  },
};

export interface ContextServer {
  /** The definition as the server holds it now. */
  current: () => PersonaContextDefinition;
  /** Every write the page sent, in order. */
  writes: { method: string; path: string; body: unknown }[];
  /** How many times the document was read. */
  documentReads: () => number;
  /** How many times a rebuild of the document was asked for. */
  refreshes: () => number;
}

export interface ContextOptions {
  /** Every write answers 500 "Injected failure". */
  failWrites?: boolean;
  /** A GET after a write that left the cache generating reports it fresh. */
  resolveGenerating?: boolean;
  /** Overrides what GET /aiContext answers (not what writes return). */
  getDefinition?: PersonaContextDefinition;
  /** Answers each document read; the default is `createDocument()`. */
  document?: (read: number) => Response | PersonaContextDocument;
  /** The persona's version history. */
  versions?: string[];
}

/**
 * The persona's AI-context API the way PersonaResource answers it: the
 * definition, rule create/update/delete returning the new definition, the rule
 * preview counting matches per entity type, and the compiled document.
 */
export const servePersonaContext = (
  rules: ContextRule[],
  options: ContextOptions = {}
): ContextServer => {
  const base = `/api/v1/personas/${PERSONA.id}/aiContext`;
  let definition: PersonaContextDefinition = {
    cacheState: CacheState.Fresh,
    cacheTtlMinutes: 30,
    characterBudget: 400000,
    enabled: true,
    lastGeneratedAt: Date.now(),
    rules,
  };
  let documentReads = 0;
  let refreshes = 0;
  const writes: ContextServer['writes'] = [];
  const write = async (request: Request, apply: (body: never) => void) => {
    const body = request.method === 'DELETE' ? undefined : await request.json();
    writes.push({
      method: request.method,
      path: new URL(request.url).pathname,
      body,
    });
    if (options.failWrites) {
      return HttpResponse.json(
        { code: 500, message: 'Injected failure' },
        { status: 500 }
      );
    }
    apply(body as never);

    return HttpResponse.json(definition);
  };

  worker.use(
    http.get('/api/v1/personas/name/:fqn', () => HttpResponse.json(PERSONA)),
    http.get(`/api/v1/personas/${PERSONA.id}/versions`, () =>
      HttpResponse.json({
        entityType: 'persona',
        versions: options.versions ?? [],
      })
    ),
    http.get(base, () => {
      if (
        options.resolveGenerating &&
        definition.cacheState === CacheState.Generating
      ) {
        definition = { ...definition, cacheState: CacheState.Fresh };
      }

      return HttpResponse.json(options.getDefinition ?? definition);
    }),
    http.put(base, ({ request }) =>
      write(request, (settings: Partial<PersonaContextDefinition>) => {
        definition = { ...definition, ...settings };
      })
    ),
    http.post(`${base}/rules/preview`, async ({ request }) => {
      const rule = (await request.json()) as ContextRule;
      const preview = PREVIEW_BY_TYPE[rule.entityType] ?? {
        count: 142,
        samples: ['dim_customer', 'fact_orders', 'dim_product'],
      };

      return HttpResponse.json({
        matchedCount: preview.count,
        sampleNames: preview.samples,
      });
    }),
    http.post(`${base}/rules`, ({ request }) =>
      write(request, (rule: ContextRule) => {
        definition = {
          ...definition,
          cacheState: CacheState.Generating,
          rules: [
            ...(definition.rules ?? []),
            { ...rule, id: CREATED_RULE_ID, matchedCount: 18 },
          ],
        };
      })
    ),
    http.put(`${base}/rules/:ruleId`, ({ params, request }) =>
      write(request, (rule: ContextRule) => {
        definition = {
          ...definition,
          rules: (definition.rules ?? []).map((current) =>
            current.id === params.ruleId
              ? { ...rule, id: String(params.ruleId), matchedCount: 142 }
              : current
          ),
        };
      })
    ),
    http.delete(`${base}/rules/:ruleId`, ({ params, request }) =>
      write(request, () => {
        definition = {
          ...definition,
          rules: (definition.rules ?? []).filter(
            ({ id }) => id !== params.ruleId
          ),
        };
      })
    ),
    http.get(`${base}/document`, () => {
      documentReads++;
      const answer = options.document?.(documentReads) ?? createDocument();

      return answer instanceof Response ? answer : HttpResponse.json(answer);
    }),
    http.post(`${base}/document\\:refresh`, () => {
      refreshes++;

      return HttpResponse.json(createDocument());
    }),
    // A version restore: the whole contextDefinition replaced in one op.
    http.patch(`/api/v1/personas/${PERSONA.id}`, async ({ request }) => {
      const ops = (await request.json()) as {
        op: string;
        path: string;
        value?: PersonaContextDefinition;
      }[];
      writes.push({
        method: 'PATCH',
        path: new URL(request.url).pathname,
        body: ops,
      });
      const restored = ops.find((o) => o.path === '/contextDefinition');
      definition = {
        ...definition,
        rules: restored?.value?.rules ?? [],
      };

      return HttpResponse.json(PERSONA);
    }),
    // Rule-builder lookups: no custom properties unless a test serves some.
    http.get('/api/v1/metadata/types/customProperties', () =>
      HttpResponse.json({})
    ),
    http.get('/api/v1/search/query', () =>
      HttpResponse.json({ hits: { total: { value: 0 }, hits: [] } })
    ),
    // A condition's value suggestions (Owners by default): none.
    http.get('/api/v1/search/aggregate', ({ request }) =>
      HttpResponse.json({
        hits: { total: { value: 0 }, hits: [] },
        aggregations: {
          [`sterms#${new URL(request.url).searchParams.get('field')}`]: {
            buckets: [],
          },
        },
      })
    ),
    http.get('/api/v1/tags', () => HttpResponse.json(EMPTY_LIST))
  );

  return {
    current: () => definition,
    writes,
    documentReads: () => documentReads,
    refreshes: () => refreshes,
  };
};

/** The writes to `suffix` (e.g. `/rules`) with `method`. */
export const writesTo = (server: ContextServer, method: string, suffix = '') =>
  server.writes.filter(
    (w) =>
      w.method === method &&
      w.path === `/api/v1/personas/${PERSONA.id}/aiContext${suffix}`
  );

/** Opens the persona's AI context page, as the AI Context list's Rules link does. */
export const openPersonaContext = async (user?: User) => {
  await renderWithToasts(
    `/context-center/ai-context/${PERSONA.fullyQualifiedName}`,
    user
  );
  await expect
    .element(page.getByTestId('persona-ai-context'), {
      timeout: scaled(60_000),
    })
    .toBeVisible();
  await networkIdle();
};

export const NEXT_PAGE_CURSOR = 'next-page-cursor';
const PREVIOUS_PAGE_CURSOR = 'previous-page-cursor';

export interface PersonaListServer {
  /** The query of every persona-list read, in order. */
  personaReads: URLSearchParams[];
  /** The query of every cache-status read, in order. */
  statusReads: URLSearchParams[];
}

/**
 * The AI Context persona table's two reads, `GET /personas` and
 * `GET /personas/aiContext/status`, paged by the same cursor: page one answers
 * `after: next-page-cursor`, which reads `pages[1]`. `total` is what paging
 * reports, so a few rows can stand for more than one page.
 */
export const servePersonaList = (
  pages: Persona[][],
  total = pages.flat().length
): PersonaListServer => {
  const server: PersonaListServer = { personaReads: [], statusReads: [] };
  const pageOf = (params: URLSearchParams) =>
    params.get('after') === NEXT_PAGE_CURSOR ? 1 : 0;

  worker.use(
    http.get('/api/v1/personas', ({ request }) => {
      const params = new URL(request.url).searchParams;
      server.personaReads.push(params);
      const index = pageOf(params);

      return HttpResponse.json({
        data: pages[index],
        paging:
          index === 0 && pages.length > 1
            ? { after: NEXT_PAGE_CURSOR, total }
            : { before: PREVIOUS_PAGE_CURSOR, total },
      });
    }),
    http.get('/api/v1/personas/aiContext/status', ({ request }) => {
      const params = new URL(request.url).searchParams;
      server.statusReads.push(params);

      return HttpResponse.json({ data: [], paging: { total } });
    })
  );

  return server;
};
