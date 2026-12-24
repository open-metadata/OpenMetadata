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
 * Evaluates the Elasticsearch query DSL the advanced search sends against one
 * document, for the clauses its custom-property rules produce. The fields it
 * reads follow the `customPropertiesTyped` mapping (dashboard_index_mapping.json):
 * `stringValue`, `name` and the ref fields are keywords, `textValue` is text,
 * `longValue`/`doubleValue`/`start`/`end` are numbers. An unknown clause
 * throws, so a new query shape fails the test instead of matching everything.
 */
type Clause = Record<string, unknown>;
type Doc = Record<string, unknown>;
/** Evaluates a sub-clause; passed down so the handlers can recurse. */
type Matches = (clause: Clause, doc: Doc) => boolean;

const valuesAt = (doc: Doc, field: string): unknown[] => {
  const value = doc[field];
  if (value === undefined || value === null) {
    return [];
  }

  return Array.isArray(value) ? value : [value];
};

const list = (value: unknown): Clause[] => {
  if (value === undefined) {
    return [];
  }

  return Array.isArray(value) ? value : [value as Clause];
};

const entry = (body: unknown): [string, unknown] =>
  Object.entries(body as Clause)[0];

const isObject = (body: unknown): body is Clause =>
  typeof body === 'object' && body !== null;

const caseless = (body: unknown) =>
  isObject(body) && body.case_insensitive === true;

/** A clause's value: `{ value }` / `{ query }` when an object, else itself. */
const scalar = (body: unknown, key: string) =>
  isObject(body) && key in body ? body[key] : body;

const same = (a: unknown, b: unknown, ignoreCase: boolean) =>
  ignoreCase
    ? String(a).toLowerCase() === String(b).toLowerCase()
    : String(a) === String(b);

const GLOB: Record<string, string> = { '*': '.*', '?': '.' };

const globToRegex = (glob: string) =>
  glob
    .split('')
    .map((c) => GLOB[c] ?? c.replace(/[.+^${}()|[\]\\]/g, '\\$&'))
    .join('');

/** Lucene's wildcard and regexp both match the whole term. */
const wholeTerm = (source: string, spec: unknown) =>
  new RegExp(`^(?:${source})$`, caseless(spec) ? 'i' : '');

/** `om_analyzer` lowercases and splits on non-word characters. */
const tokens = (text: unknown) =>
  String(text)
    .toLowerCase()
    .split(/[^a-z0-9]+/)
    .filter(Boolean);

/** Numbers compare as numbers; a keyword compares as text, as Lucene does. */
const compare = (value: unknown, bound: unknown) =>
  typeof value === 'number'
    ? value - Number(bound)
    : String(value).localeCompare(String(bound));

const RANGE_TESTS: Record<string, (c: number) => boolean> = {
  gte: (c) => c >= 0,
  gt: (c) => c > 0,
  lte: (c) => c <= 0,
  lt: (c) => c < 0,
};

const inRange = (value: unknown, bounds: Clause) =>
  Object.entries(RANGE_TESTS).every(
    ([key, test]) =>
      bounds[key] === undefined || test(compare(value, bounds[key]))
  );

/** A `field: spec` clause matches when any of the field's values does. */
const onField =
  (test: (value: unknown, spec: unknown) => boolean) =>
  (body: unknown, doc: Doc) => {
    const [field, spec] = entry(body);

    return valuesAt(doc, field).some((value) => test(value, spec));
  };

const matchesBool = (bool: Clause, doc: Doc, matches: Matches) => {
  const must = [...list(bool.must), ...list(bool.filter)];
  const should = list(bool.should);
  // A bool with must/filter treats should as optional unless told otherwise.
  const shouldIsOptional =
    must.length > 0 && bool.minimum_should_match === undefined;
  const shouldHolds =
    should.length === 0 ||
    shouldIsOptional ||
    should.some((c) => matches(c, doc));

  return (
    must.every((c) => matches(c, doc)) &&
    list(bool.must_not).every((c) => !matches(c, doc)) &&
    shouldHolds
  );
};

const matchesNested = (
  nested: { path: string; query: Clause },
  doc: Doc,
  matches: Matches
) =>
  valuesAt(doc, nested.path).some((item) =>
    matches(
      nested.query,
      Object.fromEntries(
        Object.entries(item as Doc).map(([k, v]) => [`${nested.path}.${k}`, v])
      )
    )
  );

const CLAUSES: Record<
  string,
  (body: unknown, doc: Doc, matches: Matches) => boolean
> = {
  query: (body, doc, matches) => matches(body as Clause, doc),
  match_all: () => true,
  bool: (body, doc, matches) => matchesBool(body as Clause, doc, matches),
  nested: (body, doc, matches) =>
    matchesNested(body as { path: string; query: Clause }, doc, matches),
  exists: (body, doc) =>
    valuesAt(doc, (body as { field: string }).field).length > 0,
  term: onField((value, spec) =>
    same(value, scalar(spec, 'value'), caseless(spec))
  ),
  terms: onField((value, wanted) =>
    (wanted as unknown[]).some((w) => same(value, w, false))
  ),
  wildcard: onField((value, spec) =>
    wholeTerm(globToRegex(String(scalar(spec, 'value'))), spec).test(
      String(value)
    )
  ),
  regexp: onField((value, spec) =>
    wholeTerm(String(scalar(spec, 'value')), spec).test(String(value))
  ),
  // A match on analyzed text: any query token among the value's tokens.
  match: onField((value, spec) =>
    tokens(scalar(spec, 'query')).some((t) => tokens(value).includes(t))
  ),
  range: onField((value, bounds) => inRange(value, bounds as Clause)),
};

export function matchesQuery(clause: Clause, doc: Doc): boolean {
  const [kind, body] = entry(clause);
  const evaluate = CLAUSES[kind];
  if (!evaluate) {
    throw new Error(`searchDsl: unsupported clause "${kind}"`);
  }

  return evaluate(body, doc, matchesQuery);
}
