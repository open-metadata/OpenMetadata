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
import { ContextCard } from '@openmetadata/ui-core-components';
import { render, screen } from '@testing-library/react';
import { EntityType } from '../../../enums/entity.enum';
import { LabelType, State, TagSource } from '../../../generated/type/tagLabel';
import type { HoverCardView } from '../../../utils/entity/hover-card/hoverCard.types';
import { EntityHoverCardBody } from './EntityHoverCardBody';

const VIEW: HoverCardView = {
  entityType: EntityType.TABLE,
  typeLabel: 'Table',
  title: 'dim_address',
  path: ['sample_data', 'ecommerce_db', 'shopify'],
  status: { status: 'error', label: 'Tests failing: 2' },
  description: 'One row per customer shipping address.',
  badges: [{ id: 'data-type', label: 'VARCHAR(10)', color: 'blue' }],
  pills: [{ id: 'rows', label: 'Rows', value: 12 }],
  rows: [
    {
      kind: 'people',
      id: 'owners',
      label: 'Owner',
      people: [{ id: 'u1', type: 'user', name: 'aaron', displayName: 'Aaron' }],
      showWhenEmpty: true,
    },
    {
      kind: 'tags',
      id: 'tags',
      label: 'Tags',
      tags: [
        {
          tagFQN: 'PII.Sensitive',
          name: 'Sensitive',
          source: TagSource.Classification,
          labelType: LabelType.Manual,
          state: State.Confirmed,
        },
        {
          tagFQN: 'Business.Customer',
          name: 'Customer',
          source: TagSource.Glossary,
          labelType: LabelType.Manual,
          state: State.Confirmed,
        },
      ],
    },
  ],
};

const renderBody = (
  props: Partial<Parameters<typeof EntityHoverCardBody>[0]>
) =>
  render(
    <ContextCard family="data">
      <EntityHoverCardBody view={VIEW} {...props} />
    </ContextCard>
  );

describe('EntityHoverCardBody', () => {
  it('renders every slot the view carries', () => {
    renderBody({});

    expect(screen.getByTestId('context-card-status')).toHaveTextContent(
      'Tests failing: 2'
    );
    expect(screen.getByTestId('context-card-title')).toHaveTextContent(
      'dim_address'
    );
    expect(screen.getByRole('img', { name: 'Table' })).toBeInTheDocument();
    expect(screen.getByTestId('context-card-description')).toBeInTheDocument();
    expect(screen.getByTestId('context-card-visual')).toHaveTextContent(
      'VARCHAR(10)'
    );
    expect(screen.getByTestId('context-card-pill')).toHaveTextContent(
      'Rows:12'
    );
    expect(screen.getByTestId('context-card-row-owners')).toHaveTextContent(
      'Aaron'
    );
  });

  it('draws classification tags by their FQN and glossary terms by name', () => {
    renderBody({});
    const tags = screen.getByTestId('context-card-row-tags');

    expect(tags).toHaveTextContent('PII.Sensitive');
    expect(tags).toHaveTextContent('Customer');
    expect(tags).not.toHaveTextContent('Business.Customer');
  });

  it('shows the strip below the card', () => {
    renderBody({
      view: {
        ...VIEW,
        strip: { tone: 'error', label: 'Incident · Assigned · Severity 3' },
      },
    });

    expect(screen.getByTestId('context-card-strip')).toHaveTextContent(
      'Incident · Assigned · Severity 3'
    );
  });

  it('shows no strip for a forbidden entity', () => {
    renderBody({
      isForbidden: true,
      view: { ...VIEW, strip: { tone: 'error', label: 'Incident' } },
    });

    expect(screen.queryByTestId('context-card-strip')).toBeNull();
  });

  it('shows the extra info beside the type visuals', () => {
    renderBody({
      view: { ...VIEW, badges: [] },
      extraInfo: <span data-testid="pipeline-status">Running</span>,
    });

    expect(screen.getByTestId('context-card-visual')).toContainElement(
      screen.getByTestId('pipeline-status')
    );
  });

  it('has no visual slot with no badges and no extra info', () => {
    renderBody({ view: { ...VIEW, badges: [] } });

    expect(screen.queryByTestId('context-card-visual')).toBeNull();
  });

  it('shows only name, type and path for a forbidden entity', () => {
    renderBody({ isForbidden: true });

    expect(screen.getByTestId('context-card-no-access')).toBeInTheDocument();
    expect(screen.getByTestId('context-card-title')).toBeInTheDocument();
    expect(screen.queryByTestId('context-card-status')).toBeNull();
    expect(screen.queryByTestId('context-card-description')).toBeNull();
    expect(screen.queryByTestId('context-card-pills')).toBeNull();
    expect(screen.queryByTestId('context-card-rows')).toBeNull();
  });

  it('says the details could not be loaded, with no facts or rows', () => {
    renderBody({ isUnavailable: true });

    expect(screen.getByTestId('context-card-description')).toHaveTextContent(
      'message.hover-card-entity-unavailable'
    );
    expect(screen.getByTestId('context-card-title')).toBeInTheDocument();
    expect(screen.queryByTestId('context-card-pills')).toBeNull();
    expect(screen.queryByTestId('context-card-rows')).toBeNull();
    expect(screen.queryByTestId('context-card-no-access')).toBeNull();
  });

  it('leaves the icon tile out for a type with no icon', () => {
    renderBody({ view: { ...VIEW, entityType: 'unknownType' } });

    expect(screen.queryByTestId('context-card-icon-tile')).toBeNull();
  });
});
