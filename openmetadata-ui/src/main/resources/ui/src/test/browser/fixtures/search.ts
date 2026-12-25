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
import { escapeRegExp } from 'lodash';
import { http, HttpResponse } from 'msw';
import { worker } from '../msw';

/** Any entity-shaped document; generated entity types fit as they are. */
type Doc = {
  id?: string;
  name: string;
  displayName?: string;
  fullyQualifiedName?: string;
};

/** Index alias as the UI sends it (`SearchIndex`, e.g. `user`, `team`) → documents. */
export type SearchCorpus = Partial<Record<string, Doc[]>>;

const matches = (doc: Doc, q: string) => {
  // The UI wraps the text in `*` and backslash-escapes Elasticsearch's
  // reserved characters (`-`, `/`, ...); the index reads those literally.
  const term = q
    .replace(/\\([\s\S])|\*/g, (_, escaped?: string) => escaped ?? '')
    .toLowerCase();

  return (
    !term ||
    doc.name.toLowerCase().includes(term) ||
    (doc.fullyQualifiedName ?? '').toLowerCase().includes(term) ||
    (doc.displayName ?? '').toLowerCase().includes(term)
  );
};

const asList = (value: unknown): unknown[] =>
  Array.isArray(value)
    ? value
    : [value].filter((v) => v !== undefined && v !== null);

/**
 * The values a document holds at `field` (dot path, arrays flattened), as a
 * keyword field indexes them; a trailing `.keyword` names the same values.
 */
export const valuesAt = (doc: unknown, field: string): string[] =>
  field
    .replace(/\.keyword$/, '')
    .split('.')
    .reduce<unknown[]>(
      (values, key) =>
        values.flatMap((value) =>
          asList((value as Record<string, unknown>)[key])
        ),
      [doc]
    )
    .filter((value) => typeof value !== 'object')
    .map(String);

type BoolClause = { must?: unknown; should?: unknown; must_not?: unknown };

/**
 * A `wildcard` pattern as a regular expression: `*` any run, `?` one
 * character, and a backslash makes the next character literal (a trailing
 * one is itself literal), as Elasticsearch reads it.
 */
const wildcardPattern = (pattern: string) =>
  new RegExp(
    `^${pattern.replace(
      /\\([\s\S])|[*?]|[^\\*?]+|\\/g,
      (token, escaped?: string) => {
        if (escaped !== undefined) {
          return escapeRegExp(escaped);
        }
        if (token === '*') {
          return '.*';
        }

        return token === '?' ? '.' : escapeRegExp(token);
      }
    )}$`,
    'i'
  );

/** `bool` semantics over `matches`, the clause matcher it recurses into. */
const matchesBool = (
  bool: BoolClause,
  matches: (clause: unknown) => boolean
): boolean => {
  const should = asList(bool.should);

  return (
    asList(bool.must).every(matches) &&
    (should.length === 0 || should.some(matches)) &&
    !asList(bool.must_not).some(matches)
  );
};

const matchesText = (
  doc: unknown,
  clause: Record<string, unknown>,
  isPrefix: boolean
): boolean =>
  Object.entries(clause).every(([field, value]) => {
    const wanted = String(value).toLowerCase();

    return valuesAt(doc, field)
      .map((held) => held.toLowerCase())
      .some((held) => (isPrefix ? held.startsWith(wanted) : held === wanted));
  });

/** The clause inside a `nested` one; the documents here hold their objects as they are. */
const unnested = (clause: unknown): unknown =>
  (Object(clause) as { nested?: { query: unknown } }).nested?.query ?? clause;

/** A `terms` clause as the `bool` of `term` clauses it stands for; any other clause as it is. */
const termsAsTerm = (clause: unknown): unknown => {
  const { terms } = Object(clause) as { terms?: Record<string, string[]> };

  return terms
    ? {
        bool: {
          must: Object.entries(terms).map(([field, values]) => ({
            bool: {
              should: values.map((value) => ({ term: { [field]: value } })),
            },
          })),
        },
      }
    : clause;
};

/**
 * Whether `doc` matches a query clause of the shapes Explore sends: `bool`
 * (must / should / must_not), `term`, `terms`, `match` (on keyword and boolean fields,
 * where it is a `term`), `prefix`, `wildcard`, `exists`, `ids` and `nested`
 * (around one of them). Terms,
 * prefixes and wildcards compare case-insensitively, as the index's lowercase
 * keyword normalizer does. No clause matches everything; any other shape
 * throws, so a test never passes on a filter this matcher cannot read.
 */
export const matchesClause = (doc: unknown, clause: unknown): boolean => {
  const { term, match, prefix, wildcard, exists, ids, bool } = Object(
    termsAsTerm(unnested(clause))
  ) as {
    term?: Record<string, unknown>;
    match?: Record<string, unknown>;
    prefix?: Record<string, string>;
    wildcard?: Record<string, string | { value: string }>;
    exists?: { field: string };
    ids?: { values: string[] };
    bool?: BoolClause;
  };
  const textClause = term ?? match ?? prefix;
  if (textClause) {
    return matchesText(doc, textClause, Boolean(prefix));
  }
  if (wildcard) {
    return Object.entries(wildcard).every(([field, pattern]) => {
      const regex = wildcardPattern(
        typeof pattern === 'string' ? pattern : pattern.value
      );

      return valuesAt(doc, field).some((held) => regex.test(held));
    });
  }
  if (exists) {
    return valuesAt(doc, exists.field).length > 0;
  }
  if (ids) {
    return ids.values.includes(String((doc as { id?: string }).id));
  }
  if (bool) {
    return matchesBool(bool, (c) => matchesClause(doc, c));
  }
  if (clause && Object.keys(clause).length > 0) {
    throw new Error(`Unsupported query clause: ${JSON.stringify(clause)}`);
  }

  return true;
};

/** Whether `doc` matches a serialized `{ query }` filter, as `query_filter` carries it. */
export const matchesQueryFilter = (doc: unknown, filter: string | null) =>
  matchesClause(doc, JSON.parse(filter || '{}').query);

/** A terms bucket as the search API serializes it. */
export interface TermsBucket {
  key: string;
  doc_count: number;
  [aggregation: string]: unknown;
}

/**
 * Answers `GET /api/v1/search/query` like Elasticsearch does for the pickers:
 * filters the index's documents by `q` and wraps them in hits. Indexes not in
 * the corpus return no hits. `aggregations` answers each request's terms
 * aggregations (field → buckets), as Explore's tree and counts read them.
 * With `applyQueryFilter`, hits are also narrowed by each request's
 * `query_filter` (`matchesQueryFilter`), so a result only follows a filter
 * the page actually sent.
 */
export const serveSearch = (
  corpus: SearchCorpus,
  aggregations?: (params: URLSearchParams) => Record<string, TermsBucket[]>,
  { applyQueryFilter = false }: { applyQueryFilter?: boolean } = {}
) => {
  const queries: URLSearchParams[] = [];

  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      queries.push(params);
      // A comma-separated index (e.g. `user_search_index,team_search_index`)
      // searches each one.
      const docs = (params.get('index') ?? '')
        .split(',')
        .flatMap((index) => corpus[index.replace(/_search_index$/, '')] ?? [])
        .filter((doc) => matches(doc, params.get('q') ?? ''))
        .filter(
          (doc) =>
            !applyQueryFilter ||
            matchesQueryFilter(doc, params.get('query_filter'))
        );

      return HttpResponse.json({
        hits: {
          total: { value: docs.length },
          hits: docs.map((doc) => ({
            _index: params.get('index'),
            _id: doc.id,
            _source: doc,
          })),
        },
        aggregations: Object.fromEntries(
          Object.entries(aggregations?.(params) ?? {}).map(
            ([field, buckets]) => [`sterms#${field}`, { buckets }]
          )
        ),
      });
    })
  );

  return queries;
};

/** The `wildcard` clauses of a search's `query_filter`, by field. */
export const queryFilterWildcards = (url: URL): Record<string, string> => {
  const found: Record<string, string> = {};
  const walk = (node: unknown) => {
    if (Array.isArray(node)) {
      node.forEach(walk);
    } else if (node && typeof node === 'object') {
      Object.entries(node).forEach(([key, value]) => {
        if (key === 'wildcard') {
          Object.assign(found, value);
        } else {
          walk(value);
        }
      });
    }
  };
  walk(JSON.parse(url.searchParams.get('query_filter') ?? '{}'));

  return found;
};

/**
 * GET /search/query answered the way the index answers a page's name search:
 * each `*term*` wildcard in `query_filter` matches a document's name or
 * display name in any case, as the keyword fields' lowercase normalizer
 * does. Given a corpus, each request searches only its `index`'s documents.
 * Returns every request, so a test can check the query the page sent.
 */
export const serveWildcardSearch = (docs: Doc[] | SearchCorpus) => {
  const calls: URL[] = [];
  worker.use(
    http.get('/api/v1/search/query', ({ request }) => {
      const url = new URL(request.url);
      calls.push(url);
      const terms = Object.values(queryFilterWildcards(url)).map((value) =>
        value.replaceAll('*', '').toLowerCase()
      );
      const indexDocs = Array.isArray(docs)
        ? docs
        : docs[url.searchParams.get('index') ?? ''] ?? [];
      const hits = indexDocs.filter((doc) =>
        terms.some((term) =>
          [doc.name, doc.displayName ?? ''].some((value) =>
            value.toLowerCase().includes(term)
          )
        )
      );

      return HttpResponse.json({
        hits: {
          total: { value: hits.length, relation: 'eq' },
          hits: hits.map((source, i) => ({
            _index: url.searchParams.get('index'),
            _id: String(i),
            _source: source,
          })),
        },
        aggregations: {},
      });
    })
  );

  return calls;
};
