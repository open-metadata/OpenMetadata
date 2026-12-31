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

import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { EntityStatus } from '../../../../generated/entity/data/page';
import { CatalogItemFacts } from './catalogItem.types';
import CatalogItemDetails from './CatalogItemDetails';

const TERM = {
  name: 'Default',
  link: '/glossary/Risk.Default',
  owners: [],
  isDeleted: false,
} as unknown as CatalogItemFacts;

const renderStatus = (status: EntityStatus) =>
  render(
    <MemoryRouter>
      <CatalogItemDetails
        facts={{ ...TERM, status }}
        kind="term"
        tools={null}
      />
    </MemoryRouter>
  );

describe('CatalogItemDetails', () => {
  it('says the status of a term in the language of the reader', () => {
    renderStatus(EntityStatus.InReview);

    expect(screen.getByText('label.in-review')).toBeInTheDocument();
  });

  it('shows a status without a name of its own as it is', () => {
    renderStatus(EntityStatus.Unprocessed);

    expect(screen.getByText(EntityStatus.Unprocessed)).toBeInTheDocument();
  });
});
