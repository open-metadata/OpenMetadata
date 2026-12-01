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
import { beforeEach, describe, expect, test } from 'vitest';
import { page, userEvent } from 'vitest/browser';
import { RelationshipType } from '../../../../../../generated/entity/data/relationshipType';
import { createRelationshipTypeMock } from '../../../../../../mocks/Ontology.mock';
import { worker } from '../../../../../../test/browser/msw';
import { renderWithApp } from '../../../../../../test/browser/renderWithApp';
import { scaled } from '../../../../../../test/browser/timeouts';
import GovernanceGlossaryList from './GovernanceGlossaryList';

// More than one default page (15), so the search has to cut across pages.
const RELATION_TYPES: RelationshipType[] = [
  ...Array.from({ length: 18 }, (_, index) =>
    createRelationshipTypeMock({
      id: `filler-${index}`,
      name: `fillerRelation${String(index).padStart(2, '0')}`,
      displayName: `Filler Relation ${index}`,
    })
  ),
  createRelationshipTypeMock({
    id: 'governed-by',
    name: 'zGovernedBy',
    displayName: 'Governed By Policy',
  }),
  createRelationshipTypeMock({
    id: 'audited-by',
    name: 'zAuditedBy',
    displayName: 'Audited By',
  }),
];

const searchBox = () => page.getByTestId('relation-type-search');
const relationRow = (name: string) => page.getByTestId(`relation-name-${name}`);

let listRequests: number;

const renderList = async () => {
  renderWithApp(<GovernanceGlossaryList onNavigate={() => undefined} />, {
    url: '/my-data',
    path: '/my-data',
  });

  await expect
    .element(relationRow('fillerRelation00'), { timeout: scaled(30_000) })
    .toBeVisible();
};

describe('Glossary term relations search', () => {
  beforeEach(() => {
    listRequests = 0;
    worker.use(
      http.get('/api/v1/relationshipTypes', () => {
        listRequests += 1;

        return HttpResponse.json({
          data: RELATION_TYPES,
          paging: { total: RELATION_TYPES.length },
        });
      }),
      http.get('/api/v1/glossaryTerms/relationTypes/usage', () =>
        HttpResponse.json([])
      )
    );
  });

  test(
    'finds a relation type on a later page by name, without refetching',
    async () => {
      await renderList();

      await expect.element(relationRow('zGovernedBy')).not.toBeInTheDocument();

      await userEvent.fill(searchBox(), 'zgoverned');

      await expect.element(relationRow('zGovernedBy')).toBeVisible();
      await expect
        .element(relationRow('fillerRelation00'))
        .not.toBeInTheDocument();
      await expect.element(page.getByText('of 1')).toBeVisible();
      expect(listRequests).toBe(1);
    },
    scaled(60_000)
  );

  test(
    'matches the display name, ignoring case',
    async () => {
      await renderList();

      await userEvent.fill(searchBox(), 'AUDITED by');

      await expect.element(relationRow('zAuditedBy')).toBeVisible();
      await expect.element(relationRow('zGovernedBy')).not.toBeInTheDocument();
    },
    scaled(60_000)
  );

  test(
    'shows the no-results state and restores the list when cleared',
    async () => {
      await renderList();

      await userEvent.fill(searchBox(), 'no-such-relation');

      await expect.element(page.getByText('No matching results')).toBeVisible();
      await expect
        .element(page.getByTestId('relation-types-table'))
        .not.toBeInTheDocument();

      await userEvent.clear(searchBox());

      await expect.element(relationRow('fillerRelation00')).toBeVisible();
    },
    scaled(60_000)
  );
});
