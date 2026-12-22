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
import { deepClone } from 'fast-json-patch';
import { http, HttpResponse } from 'msw';
import { UpdateColumn } from '../../../generated/api/data/updateColumn';
import {
  Column,
  DataType,
  Table,
  TableType,
} from '../../../generated/entity/data/table';
import { Paging } from '../../../generated/type/paging';
import { worker } from '../msw';

export const TABLE_FQN = 'sample_data.ecommerce_db.shopify.orders';

/** Typed against the generated model: a schema change breaks compilation here. */
export const makeColumn = (
  index: number,
  overrides: Partial<Column> = {}
): Column => ({
  name: `order_col_${String(index).padStart(3, '0')}`,
  fullyQualifiedName: `${TABLE_FQN}.order_col_${String(index).padStart(
    3,
    '0'
  )}`,
  dataType: index % 3 === 0 ? DataType.Varchar : DataType.Bigint,
  dataTypeDisplay: index % 3 === 0 ? 'varchar(255)' : 'bigint',
  description: `Column number ${index}`,
  ordinalPosition: index,
  tags: [],
  ...overrides,
});

export const ALL_COLUMNS: Column[] = Array.from({ length: 120 }, (_, i) =>
  makeColumn(i + 1)
);

export const makeTable = (overrides: Partial<Table> = {}): Table => ({
  id: '8f6b4c2e-1d1a-4c55-9a43-2f4f0f2d9a11',
  name: 'orders',
  fullyQualifiedName: TABLE_FQN,
  tableType: TableType.Regular,
  columns: ALL_COLUMNS.slice(0, 15),
  deleted: false,
  ...overrides,
});

/**
 * Mirrors ChildFieldPageReader (openmetadata-service): offset paging encoded
 * as string cursors — before/after are offsets, null at either end. Getting
 * this wrong is exactly the drift a recorded-fixture contract check prevents
 * (the first POC draft used {offset, limit} and the Next button stayed disabled).
 */
export const pageOf = <C>(
  columns: C[],
  { offset, limit }: { offset: number; limit: number }
): { data: C[]; paging: Paging } => {
  const total = columns.length;
  const toIndex = Math.min(offset + limit, total);

  return {
    data: columns.slice(offset, toIndex),
    paging: {
      before: offset > 0 ? String(Math.max(0, offset - limit)) : undefined,
      after: toIndex < total ? String(toIndex) : undefined,
      total,
    },
  };
};

/**
 * What the column endpoints read and write. Table and data-model columns fit,
 * and so do a topic's schema fields, which the page lists and edits the same way.
 */
export interface ColumnLike {
  name: string;
  fullyQualifiedName?: string;
  displayName?: string;
  description?: string;
  tags?: { tagFQN: string }[];
  extension?: unknown;
  children?: ColumnLike[];
}

/** The columns of one entity as the server holds them, and each column write. */
export interface ColumnServer<C extends ColumnLike = Column> {
  current: () => C[];
  /** Each `GET /{parent}/name/{fqn}/columns` list read's query, in order. */
  lists: URLSearchParams[];
  /** Each `GET /columns/name/{fqn}` the page sent (the column detail panel's read). */
  reads: string[];
  /** Each column search's query (`q`, `tags`, `glossaryTerms`, paging). */
  searches: URLSearchParams[];
  /** Each `PUT /columns/name/{fqn}` the page sent, in order. */
  updates: { fqn: string; body: UpdateColumn }[];
}

/** Depth-first: a nested column is addressed by its own FQN too. */
const flatten = (columns: ColumnLike[]): ColumnLike[] =>
  columns.flatMap((column) => [column, ...flatten(column.children ?? [])]);

/** A column or one of its descendants carries one of `fqns`. */
const carries = (column: ColumnLike, fqns: string[]): boolean =>
  flatten([column]).some((c) =>
    (c.tags ?? []).some((tag) => fqns.includes(tag.tagFQN))
  );

/** A column or one of its descendants has (or lacks) a non-blank description. */
const carriesDescription = (column: ColumnLike, described: boolean): boolean =>
  flatten([column]).some((c) => Boolean(c.description?.trim()) === described);

/**
 * TableRepository's column search: top-level columns whose name contains `q`
 * and which (or whose descendants) carry one of `tags` and one of
 * `glossaryTerms`, and have (`hasDescription=true`) or lack (`false`) a description;
 * the total counts every match, not a page.
 */
const searchColumns = <C extends ColumnLike>(
  columns: C[],
  params: URLSearchParams
) => {
  const q = (params.get('q') ?? '').toLowerCase();
  const filters = ['tags', 'glossaryTerms']
    .map((key) => params.get(key)?.split(',').filter(Boolean) ?? [])
    .filter((fqns) => fqns.length > 0);
  const hasDescription = params.get('hasDescription');

  return columns.filter(
    (column) =>
      column.name.toLowerCase().includes(q) &&
      filters.every((fqns) => carries(column, fqns)) &&
      (hasDescription === null ||
        carriesDescription(column, hasDescription === 'true'))
  );
};

/** Where the columns live: their own list, or the entity that holds them. */
export interface ColumnStore<C extends ColumnLike = Column> {
  read: () => C[];
  write: (columns: C[]) => void;
}

const ownStore = <C extends ColumnLike>(columns: C[]): ColumnStore<C> => {
  let stored: C[] = deepClone(columns);

  return { read: () => stored, write: (next) => (stored = next) };
};

/**
 * Serves `/api/v1/<parent>/name/:fqn/columns` (paged like ChildFieldPageReader)
 * and its `/search`, `GET /api/v1/columns/name/:fqn` (any column, nested ones included) and
 * `PUT /api/v1/columns/name/:fqn`, which updates only the fields sent and
 * clears a blank displayName/description (ColumnRepository.updateColumn);
 * custom property values arrive in `extension`.
 * Pass a `store` to keep the columns inside an entity the page also PATCHes.
 */
export const serveColumns = <C extends ColumnLike = Column>(
  parent: string,
  columns: C[],
  store: ColumnStore<C> = ownStore(columns)
): ColumnServer<C> => {
  const server: ColumnServer<C> = {
    current: store.read,
    lists: [],
    reads: [],
    searches: [],
    updates: [],
  };
  const blankToUndefined = (value?: string) =>
    value === undefined || value.trim() ? value : undefined;

  worker.use(
    http.get(`/api/v1/${parent}/name/:fqn/columns`, ({ request }) => {
      const params = new URL(request.url).searchParams;
      server.lists.push(params);

      return HttpResponse.json(
        pageOf(store.read(), {
          offset: Number(params.get('offset') ?? 0),
          limit: Number(params.get('limit') ?? 50),
        })
      );
    }),
    http.get(`/api/v1/${parent}/name/:fqn/columns/search`, ({ request }) => {
      const params = new URL(request.url).searchParams;
      server.searches.push(params);

      return HttpResponse.json(
        pageOf(searchColumns(store.read(), params), {
          offset: Number(params.get('offset') ?? 0),
          limit: Number(params.get('limit') ?? 50),
        })
      );
    }),
    http.get('/api/v1/columns/name/:fqn', ({ params }) => {
      const fqn = String(params.fqn);
      server.reads.push(fqn);
      const column = flatten(store.read()).find(
        (c) => c.fullyQualifiedName === fqn
      );

      return column
        ? HttpResponse.json(column)
        : HttpResponse.json({ code: 404 }, { status: 404 });
    }),
    http.put('/api/v1/columns/name/:fqn', async ({ request, params }) => {
      const fqn = String(params.fqn);
      const body = (await request.json()) as UpdateColumn;
      server.updates.push({ fqn, body });
      const next = store.read().map((column) => {
        if (column.fullyQualifiedName !== fqn) {
          return column;
        }
        const updated = { ...column };
        if (body.displayName !== undefined) {
          updated.displayName = blankToUndefined(body.displayName);
        }
        if (body.description !== undefined) {
          updated.description = blankToUndefined(body.description);
        }
        if (body.tags !== undefined) {
          updated.tags = body.tags;
        }
        if (body.extension !== undefined) {
          updated.extension = body.extension;
        }

        return updated;
      });
      store.write(next);

      return HttpResponse.json(
        next.find((column) => column.fullyQualifiedName === fqn)
      );
    })
  );

  return server;
};
