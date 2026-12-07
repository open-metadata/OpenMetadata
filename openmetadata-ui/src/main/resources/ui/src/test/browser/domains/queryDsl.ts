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
 * Evaluates the Elasticsearch query DSL the Domains pages send as
 * `query_filter` against plain documents: `bool` (`must`, `filter`, `should`,
 * `must_not`, `minimum_should_match`), `term`, `terms`, `prefix`, `match`,
 * `exists` and `match_all`. A field path such as `domains.fullyQualifiedName`
 * collects every value under it, through arrays, as Elasticsearch flattens
 * object arrays. Any other clause throws, so a new filter shape fails loudly
 * instead of matching everything.
 */
type Clause = Record<string, unknown>;
type Doc = Record<string, unknown>;

const valuesAt = (doc: unknown, path: string[]): unknown[] => {
  if (Array.isArray(doc)) {
    return doc.flatMap((item) => valuesAt(item, path));
  }
  if (path.length === 0) {
    return doc === undefined || doc === null ? [] : [doc];
  }

  return doc && typeof doc === 'object'
    ? valuesAt((doc as Doc)[path[0]], path.slice(1))
    : [];
};

const at = (doc: Doc, field: string) =>
  valuesAt(doc, field.replace(/\.keyword$/, '').split('.')).map(String);

const single = (clause: unknown) => Object.entries(clause as Clause)[0];

const valueOf = (spec: unknown) =>
  String(
    spec && typeof spec === 'object' && 'value' in (spec as Clause)
      ? (spec as Clause).value
      : spec
  );

const list = (clauses: unknown): unknown[] => {
  if (clauses === undefined) {
    return [];
  }

  return Array.isArray(clauses) ? clauses : [clauses];
};

type Matcher = (doc: Doc, clause: unknown) => boolean;

/** With no `must` or `filter`, a `should` needs one match, as in Elasticsearch. */
const minimumShouldMatch = (bool: Clause, should: unknown[]) => {
  if (bool.minimum_should_match !== undefined) {
    return Number(bool.minimum_should_match);
  }

  return should.length && !bool.must && !bool.filter ? 1 : 0;
};

const matchesBool = (doc: Doc, bool: Clause, match: Matcher): boolean => {
  const should = list(bool.should);

  return (
    [...list(bool.must), ...list(bool.filter)].every((c) => match(doc, c)) &&
    !list(bool.must_not).some((c) => match(doc, c)) &&
    should.filter((c) => match(doc, c)).length >=
      minimumShouldMatch(bool, should)
  );
};

/** A leaf clause (term, match, terms, prefix, exists); undefined for any other kind. */
const matchesLeaf = (
  doc: Doc,
  kind: string,
  spec: unknown
): boolean | undefined => {
  const [field, value] =
    spec && typeof spec === 'object' ? single(spec) : ['', undefined];

  switch (kind) {
    case 'term':
    case 'match':
      return at(doc, field).includes(valueOf(value));
    case 'terms':
      return at(doc, field).some((v) =>
        (value as unknown[]).map(String).includes(v)
      );
    case 'prefix':
      return at(doc, field).some((v) => v.startsWith(valueOf(value)));
    case 'exists':
      return at(doc, String((spec as Clause).field)).length > 0;
    default:
      return undefined;
  }
};

export const matches = (doc: Doc, clause: unknown): boolean => {
  const [kind, spec] = single(clause);

  if (kind === 'bool') {
    return matchesBool(doc, spec as Clause, matches);
  }
  if (kind === 'match_all') {
    return true;
  }
  // Fields keep their full path here, so a nested query is its inner query.
  if (kind === 'nested') {
    return matches(doc, (spec as Clause).query);
  }
  const leaf = matchesLeaf(doc, kind, spec);
  if (leaf === undefined) {
    throw new Error(`queryDsl: unsupported clause ${JSON.stringify(clause)}`);
  }

  return leaf;
};

/** The documents `query_filter` selects; no filter selects them all. */
export const filterDocs = <T extends object>(
  docs: T[],
  queryFilter: string
) => {
  if (!queryFilter) {
    return docs;
  }
  const parsed = JSON.parse(queryFilter) as Clause;
  const query = (parsed.query as Clause | undefined) ?? parsed;

  return docs.filter((doc) => matches(doc as Doc, query));
};
