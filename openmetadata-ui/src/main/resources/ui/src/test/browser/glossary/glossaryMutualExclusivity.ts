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
 * A glossary with `mutuallyExclusive` set on the glossary and on its terms,
 * served the three ways the glossary term picker reads it: the glossary list,
 * one level by `directChildrenOf` (the lazy tree), and the `getHierarchy=true`
 * search, which the server answers with the glossary carrying its matching
 * terms nested as `children`.
 */
import { http, HttpResponse } from 'msw';
import { expect } from 'vitest';
import { page } from 'vitest/browser';
import { Glossary } from '../../../generated/entity/data/glossary';
import { GlossaryTerm } from '../../../generated/entity/data/glossaryTerm';
import { uid } from '../fixtures/entities';
import { worker } from '../msw';

export interface MeTerm {
  name: string;
  mutuallyExclusive?: boolean;
  children?: MeTerm[];
}

type HierarchyTerm = Omit<GlossaryTerm, 'children'> & {
  children?: HierarchyTerm[];
};

export const serveMeGlossary = (
  name: string,
  mutuallyExclusive: boolean,
  roots: MeTerm[]
) => {
  const glossary: Glossary = {
    id: uid('3e7a5c11', 1),
    name,
    displayName: name,
    fullyQualifiedName: name,
    description: `Glossary ${name}`,
    mutuallyExclusive,
    termCount: roots.length,
  };
  const flat: GlossaryTerm[] = [];
  const build = (nodes: MeTerm[], parent?: GlossaryTerm): HierarchyTerm[] =>
    nodes.map((node) => {
      const term: GlossaryTerm = {
        id: uid('3e7a5c12', flat.length + 1),
        name: node.name,
        displayName: node.name,
        fullyQualifiedName: `${(parent ?? glossary).fullyQualifiedName}.${
          node.name
        }`,
        description: `Term ${node.name}`,
        mutuallyExclusive: node.mutuallyExclusive ?? false,
        glossary: { id: glossary.id, type: 'glossary', name },
        parent: parent && {
          id: parent.id,
          type: 'glossaryTerm',
          fullyQualifiedName: parent.fullyQualifiedName,
        },
        childrenCount: node.children?.length ?? 0,
      };
      flat.push(term);

      return { ...term, children: build(node.children ?? [], term) };
    });
  const hierarchy = build(roots);

  worker.use(
    http.get('/api/v1/glossaries', () =>
      HttpResponse.json({ data: [glossary], paging: { total: 1 } })
    ),
    http.get('/api/v1/glossaryTerms', ({ request }) => {
      const parent = new URL(request.url).searchParams.get('directChildrenOf');
      const data = flat.filter(
        (t) =>
          (t.parent?.fullyQualifiedName ?? glossary.fullyQualifiedName) ===
          parent
      );

      return HttpResponse.json({ data, paging: { total: data.length } });
    }),
    http.get('/api/v1/search/query', ({ request }) => {
      const params = new URL(request.url).searchParams;
      if (
        params.get('index') !== 'glossaryTerm' ||
        params.get('getHierarchy') !== 'true'
      ) {
        return undefined;
      }
      const needle = (params.get('q') ?? '').replace(/\*/g, '').toLowerCase();
      // Every term's FQN starts with the glossary name, so a search for the
      // glossary matches the whole tree, as it does on the server.
      const hit = flat.some((t) =>
        (t.fullyQualifiedName ?? '').toLowerCase().includes(needle)
      );

      return HttpResponse.json(
        hit ? [{ ...glossary, children: hierarchy }] : []
      );
    })
  );

  return glossary;
};

/** The radio or checkbox in front of a picker row; it carries `data-selected`. */
export const control = (fqn: string) =>
  page.getByTestId(`radio-${fqn}`).or(page.getByTestId(`checkbox-${fqn}`));

export const treeNode = (fqn: string) => page.getByTestId(`tree-node-${fqn}`);

export const expectRadio = (fqn: string) =>
  expect.element(page.getByTestId(`radio-${fqn}`)).toBeVisible();

export const expectCheckbox = (fqn: string) =>
  expect.element(page.getByTestId(`checkbox-${fqn}`)).toBeVisible();

export const expectPicked = async (fqns: string[], picked: boolean) => {
  for (const fqn of fqns) {
    await expect
      .element(control(fqn))
      .toHaveAttribute('data-selected', String(picked));
  }
};
