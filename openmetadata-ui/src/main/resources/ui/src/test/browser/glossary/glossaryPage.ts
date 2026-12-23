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
import { applyPatch, deepClone, Operation } from 'fast-json-patch';
import { http, HttpResponse } from 'msw';
import { expect } from 'vitest';
import { Locator, page, userEvent } from 'vitest/browser';
import { CreateGlossaryTerm } from '../../../generated/api/data/createGlossaryTerm';
import { Glossary } from '../../../generated/entity/data/glossary';
import {
  EntityStatus,
  GlossaryTerm,
} from '../../../generated/entity/data/glossaryTerm';
// Registers the `getByCSS` locator.
import '../entity-matrix/entityMatrix';
import { uid } from '../fixtures/entities';
import { EMPTY_LIST, worker } from '../msw';
import { networkIdle } from '../network';
import { scaled } from '../timeouts';

/** A term and its children; the name doubles as the display name. */
export interface TermNode {
  name: string;
  status?: EntityStatus;
  children?: TermNode[];
  /** Terms it relates to, by FQN (any glossary served alongside), with the relation type. */
  related?: { fqn: string; relationType?: string }[];
}

export const glossaryOf = (name: string, i: number): Glossary => ({
  id: uid('7c2e3f9a', i),
  name,
  displayName: name,
  fullyQualifiedName: name,
  description: `Glossary ${name}`,
});

const ref = (entity: Glossary | GlossaryTerm, type: string) => ({
  id: entity.id,
  type,
  name: entity.name,
  fullyQualifiedName: entity.fullyQualifiedName,
  displayName: entity.displayName,
});

/** Flattens a glossary's term tree the way the server stores it. */
const flatten = (glossary: Glossary, roots: TermNode[], idPrefix: string) => {
  const terms: GlossaryTerm[] = [];
  const walk = (nodes: TermNode[], parent?: GlossaryTerm) =>
    nodes.forEach((node) => {
      const term: GlossaryTerm = {
        id: uid(idPrefix, terms.length + 1),
        name: node.name,
        displayName: node.name,
        fullyQualifiedName: `${(parent ?? glossary).fullyQualifiedName}.${
          node.name
        }`,
        description: `Term ${node.name}`,
        entityStatus: node.status ?? EntityStatus.Approved,
        glossary: ref(glossary, 'glossary'),
        parent: parent && ref(parent, 'glossaryTerm'),
        childrenCount: node.children?.length ?? 0,
      };
      terms.push(term);
      walk(node.children ?? [], term);
      term.children = terms
        .filter((t) => t.parent?.id === term.id)
        .map((t) => ref(t, 'glossaryTerm'));
    });
  walk(roots);

  return terms;
};

const page_ = <T>(
  data: T[],
  offset: number,
  limit: number,
  extra: Record<string, unknown> = {}
) =>
  HttpResponse.json({
    data: data.slice(offset, offset + limit),
    paging: {
      total: data.length,
      ...(offset + limit < data.length
        ? { after: String(offset + limit) }
        : {}),
      ...extra,
    },
  });

export interface TermRequest {
  /** `list` (a level), `tree` (Expand All), `search`, `patch` or `create`. */
  kind: 'list' | 'tree' | 'search' | 'patch' | 'create';
  params: Record<string, string>;
  /** A `patch`'s JSON-patch body. */
  ops?: Operation[];
  /** A `create`'s body. */
  body?: CreateGlossaryTerm;
}

/**
 * The Glossary page against an in-memory glossary, answering the way
 * `GlossaryTermResource` does: a level by `directChildrenOf` (filtered by
 * `entityStatus` when sent), the whole tree by `glossary` / `parent` id
 * (Expand All), `/glossaryTerms/search` matching every term under
 * `glossaryFqn` by name or display name, ignoring case, then by status, and
 * a term PATCH applied to the stored term, and a created term stored under
 * its parent; later reads return both.
 * Returns the term requests the page sent, in order.
 */
export const serveGlossaryPage = (
  glossaries: { glossary: Glossary; terms: TermNode[] }[]
) => {
  const requests: TermRequest[] = [];
  const terms = glossaries.flatMap(({ glossary, terms: roots }, i) =>
    flatten(glossary, roots, `7c2e3f${(0xa0 + i).toString(16)}`)
  );
  const byFqn = (fqn: string) =>
    terms.find((t) => t.fullyQualifiedName === fqn);
  const nodes = (roots: TermNode[], parentFqn: string): [TermNode, string][] =>
    roots.flatMap((n) => [
      [n, `${parentFqn}.${n.name}`] as [TermNode, string],
      ...nodes(n.children ?? [], `${parentFqn}.${n.name}`),
    ]);
  // Relations are stored on both ends, as the server does.
  glossaries.forEach(({ glossary, terms: roots }) =>
    nodes(roots, glossary.fullyQualifiedName ?? '').forEach(([node, fqn]) =>
      node.related?.forEach(({ fqn: other, relationType = 'relatedTo' }) => {
        const from = byFqn(fqn) as GlossaryTerm;
        const to = byFqn(other) as GlossaryTerm;
        from.relatedTerms = [
          ...(from.relatedTerms ?? []),
          { relationType, term: ref(to, 'glossaryTerm') },
        ];
        to.relatedTerms = [
          ...(to.relatedTerms ?? []),
          { relationType, term: ref(from, 'glossaryTerm') },
        ];
      })
    )
  );
  const statusFilter = (csv: string | null) => (t: GlossaryTerm) =>
    !csv || csv.split(',').includes(t.entityStatus ?? '');
  const descendants = (fqn: string) =>
    terms.filter((t) => t.fullyQualifiedName?.startsWith(`${fqn}.`));
  // Like the server, `children` only when `fields` asks for it.
  const shaped = (params: URLSearchParams, list: GlossaryTerm[]) =>
    (params.get('fields') ?? '').split(',').includes('children')
      ? list
      : list.map(({ children: _children, ...term }) => term);
  const record = (kind: TermRequest['kind'], request: Request) => {
    const params = Object.fromEntries(new URL(request.url).searchParams);
    requests.push({ kind, params });

    return new URL(request.url).searchParams;
  };

  worker.use(
    http.get('/api/v1/glossaries', () =>
      HttpResponse.json({
        data: glossaries.map((g) => g.glossary),
        paging: { total: glossaries.length },
      })
    ),
    http.get('/api/v1/glossaries/:id', ({ params }) => {
      const entry = glossaries.find((g) => g.glossary.id === params.id);

      return entry ? HttpResponse.json(entry.glossary) : undefined;
    }),
    http.get('/api/v1/glossaryTerms/:id/relationsGraph', ({ params }) => {
      const term = terms.find((item) => item.id === params.id);

      return term ? HttpResponse.json({ nodes: [term], edges: [] }) : undefined;
    }),
    http.get('/api/v1/glossaries/name/:fqn', ({ params }) =>
      HttpResponse.json(
        glossaries.find((g) => g.glossary.fullyQualifiedName === params.fqn)
          ?.glossary
      )
    ),
    http.get('/api/v1/glossaryTerms/byIds', ({ request }) => {
      const ids = new Set(
        (new URL(request.url).searchParams.get('ids') ?? '').split(',')
      );

      // A plain array, unlike the paged listings.
      return HttpResponse.json(terms.filter((t) => ids.has(t.id)));
    }),
    http.get('/api/v1/glossaryTerms/name/:fqn', ({ params }) =>
      HttpResponse.json(byFqn(String(params.fqn)))
    ),
    // A move is allowed unless a test serves problems for it.
    http.post('/api/v1/glossaryTerms/:id/moveCheck', () =>
      HttpResponse.json({ problems: [], total: 0 })
    ),
    http.post('/api/v1/glossaryTerms', async ({ request }) => {
      const body = (await request.json()) as CreateGlossaryTerm;
      requests.push({ kind: 'create', params: {}, body });
      const parent = body.parent ? byFqn(body.parent) : undefined;
      const glossary = glossaries.find(
        (g) => g.glossary.fullyQualifiedName === body.glossary
      )?.glossary as Glossary;
      const term: GlossaryTerm = {
        id: uid('7c2e3f9c', terms.length + 1),
        name: body.name,
        displayName: body.displayName || body.name,
        fullyQualifiedName: `${(parent ?? glossary).fullyQualifiedName}.${
          body.name
        }`,
        description: body.description,
        entityStatus: EntityStatus.Approved,
        glossary: ref(glossary, 'glossary'),
        parent: parent && ref(parent, 'glossaryTerm'),
        childrenCount: 0,
      };
      terms.push(term);
      if (parent) {
        parent.childrenCount = (parent.childrenCount ?? 0) + 1;
        parent.children = [
          ...(parent.children ?? []),
          ref(term, 'glossaryTerm'),
        ];
      }

      return HttpResponse.json(term, { status: 201 });
    }),
    http.patch('/api/v1/glossaryTerms/:id', async ({ params, request }) => {
      const ops = (await request.json()) as Operation[];
      requests.push({ kind: 'patch', params: { id: String(params.id) }, ops });
      const i = terms.findIndex((t) => t.id === params.id);
      terms[i] = applyPatch(deepClone(terms[i]), ops).newDocument;

      return HttpResponse.json(terms[i]);
    }),
    // A term page's relation types and its asset count: none.
    http.get('/api/v1/relationshipTypes', () => HttpResponse.json(EMPTY_LIST)),
    http.get('/api/v1/search/query', ({ request }) =>
      new URL(request.url).searchParams.get('index') === 'all'
        ? HttpResponse.json({ hits: { total: { value: 0 }, hits: [] } })
        : undefined
    ),
    http.get('/api/v1/glossaryTerms/search', ({ request }) => {
      const params = record('search', request);
      const q = (params.get('q') ?? '').toLowerCase();
      const glossary = glossaries.find(
        (g) => g.glossary.id === params.get('glossary')
      )?.glossary;
      const matches = descendants(
        params.get('glossaryFqn') ?? glossary?.fullyQualifiedName ?? ''
      )
        .filter((t) =>
          [t.name, t.displayName ?? ''].some((v) => v.toLowerCase().includes(q))
        )
        .filter(statusFilter(params.get('entityStatus')));
      const offset = Number(params.get('offset') ?? 0);

      return page_(
        shaped(params, matches),
        offset,
        Number(params.get('limit') ?? 10),
        {
          offset,
        }
      );
    }),
    // A term by id, as the page polls it after a move; other paths fall through.
    http.get('/api/v1/glossaryTerms/:id', ({ params }) => {
      const term = terms.find((t) => t.id === params.id);

      return term ? HttpResponse.json(term) : undefined;
    }),
    http.get('/api/v1/glossaryTerms', ({ request }) => {
      const parentFqn = new URL(request.url).searchParams.get(
        'directChildrenOf'
      );
      const params = record(parentFqn ? 'list' : 'tree', request);
      const limit = Number(params.get('limit') ?? 10);
      const offset = Number(params.get('after') ?? 0);
      if (parentFqn) {
        const level = terms
          .filter(
            (t) => (t.parent ?? t.glossary).fullyQualifiedName === parentFqn
          )
          .filter(statusFilter(params.get('entityStatus')));

        return page_(shaped(params, level), offset, limit);
      }
      const rootId = params.get('glossary') ?? params.get('parent');
      const root =
        glossaries.find((g) => g.glossary.id === rootId)?.glossary ??
        terms.find((t) => t.id === rootId);

      return page_(
        shaped(params, descendants(root?.fullyQualifiedName ?? '')),
        offset,
        limit
      );
    })
  );

  return requests;
};

// The page

export const termsTable = () => page.getByTestId('glossary-terms-table');
export const termLink = (name: string) => termsTable().getByTestId(name);
// `has` is matched inside each row, so it starts from the page.
const termRow = (name: string) =>
  termsTable()
    .getByRole('row')
    .filter({ has: page.getByTestId(name) });

/** Waits for the terms table of a mounted glossary or term page. */
export const waitForTerms = async (first: string) => {
  await expect
    .element(termLink(first), { timeout: scaled(60_000) })
    .toBeVisible();
  await networkIdle();
};

/** The rows the table shows, by term name. */
export const shownTerms = () =>
  termsTable()
    .getByRole('link')
    .elements()
    .map((link) => link.dataset.testid ?? '');

/**
 * Picks exactly `statuses` in the Status filter and saves it. "All" toggles
 * between every status and none, so it is clicked once more when the first
 * click checked it.
 */
export const filterByStatus = async (statuses: string[] | 'all') => {
  await userEvent.click(page.getByTestId('glossary-status-dropdown'));
  const all = page.getByTestId('glossary-status-option-all');
  const allBox = all.getByRole('checkbox');
  await expect.element(all).toBeVisible();
  await userEvent.click(all);
  if ((allBox.element() as HTMLInputElement).checked) {
    await userEvent.click(all);
  }

  await expect.element(allBox).not.toBeChecked();

  const picks = statuses === 'all' ? ['all'] : statuses;
  for (const status of picks) {
    await userEvent.click(page.getByTestId(`glossary-status-option-${status}`));
  }
  await userEvent.click(page.getByTestId('glossary-status-save-btn'));
  await expect.element(all).not.toBeInTheDocument();
  await networkIdle();
};

/** Types into the terms search; the page searches 500 ms after typing stops. */
export const searchTerms = async (text: string) => {
  await userEvent.fill(page.getByTestId('search-glossary-terms-input'), text);
};

/** Expands a row from its chevron and waits for its children. */
export const expandRow = async (name: string) => {
  await userEvent.click(termRow(name).getByTestId('expand-icon'));

  await expect
    .element(termRow(name).getByTestId('expand-icon'))
    .toHaveAttribute('aria-expanded', 'true');
  await networkIdle();
};

/** The term requests whose params include all of `match`. */
export const sent = (
  requests: TermRequest[],
  kind: TermRequest['kind'],
  match: Record<string, string | undefined> = {}
) =>
  requests.filter(
    (r) =>
      r.kind === kind &&
      Object.entries(match).every(([key, value]) => r.params[key] === value)
  );

// The Add / Edit drawers

/** Opens a drawer from `button` once it has finished sliding in. */
export const openDrawer = async (button: Locator, heading: string) => {
  await expect.element(button, { timeout: scaled(60_000) }).toBeVisible();

  await userEvent.click(button);

  await expect
    .element(page.getByTestId('form-heading'))
    .toHaveTextContent(heading);
  // A press while the drawer slides in lands on a moving button and is dropped.
  await expect
    .poll(() => document.querySelectorAll('[data-entering]').length)
    .toBe(0);
};

export const fillName = (form: Locator, name: string) =>
  userEvent.fill(form.getByCSS('[id="root/name"]'), name);

export const fillDescription = async (form: Locator, text: string) => {
  const editor = form.getByCSS('.om-block-editor[contenteditable="true"]');
  await userEvent.click(editor);
  await userEvent.keyboard(text);

  await expect.poll(() => editor.element().textContent).toBe(text);
};

/**
 * Searches a form's owners / reviewers / domains field for `name` and picks
 * it, once the debounced search has landed (`other` has left the list).
 */
export const pickFormOption = async (
  form: Locator,
  field: string,
  name: string,
  other: string
) => {
  await userEvent.fill(form.getByTestId(field).getByRole('combobox'), name);
  await expect
    .element(page.getByRole('option', { name: other }))
    .not.toBeInTheDocument();
  await userEvent.click(page.getByRole('option', { name }));
  // The list stays open after a pick and covers the next field.
  await userEvent.keyboard('{Escape}');

  await expect.element(page.getByRole('listbox')).not.toBeInTheDocument();
  await expect.element(form.getByTestId(field)).toHaveTextContent(name);
};
