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
import { EntityHoverCardDetails } from './EntityHoverCardDetails';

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
  props: Partial<Parameters<typeof EntityHoverCardDetails>[0]>
) =>
  render(
    <ContextCard family="data">
      <EntityHoverCardDetails view={VIEW} {...props} />
    </ContextCard>
  );

describe('EntityHoverCardDetails', () => {
  it('draws classification tags by their FQN and glossary terms by name', () => {
    renderBody({});
    const tags = screen.getByTestId('context-card-row-tags');

    expect(tags).toHaveTextContent('PII.Sensitive');
    expect(tags).toHaveTextContent('Customer');
    expect(tags).not.toHaveTextContent('Business.Customer');
  });

  it('draws an endpoint method badge with its path, and a query preview', () => {
    renderBody({
      view: {
        ...VIEW,
        badges: [{ id: 'method', label: 'GET', color: 'success' }],
        visualText: '/orders/{id}',
        code: 'SELECT customer_id\nFROM orders',
      },
    });

    expect(screen.getByTestId('context-card-visual')).toHaveTextContent(
      'GET/orders/{id}'
    );
    expect(screen.getByTestId('context-card-code')).toHaveTextContent(
      'SELECT customer_id FROM orders'
    );
  });

  it('draws a visual tag as its chip, by FQN, in the visual slot', () => {
    renderBody({
      view: {
        ...VIEW,
        badges: [],
        visualTags: [
          {
            tagFQN: 'PII.Sensitive',
            name: 'Sensitive',
            style: { color: '#f04438' },
            source: TagSource.Classification,
            labelType: LabelType.Manual,
            state: State.Confirmed,
          },
        ],
      },
    });

    expect(screen.getByTestId('context-card-visual')).toHaveTextContent(
      'PII.Sensitive'
    );
  });

  it('draws a text row as its value and related metrics as metric chips', () => {
    renderBody({
      view: {
        ...VIEW,
        rows: [
          {
            kind: 'text',
            id: 'ml-store',
            label: 'ML store',
            text: 's3://ml/churn',
          },
          {
            kind: 'metrics',
            id: 'related',
            label: 'Related',
            metrics: [
              {
                id: 'm1',
                type: 'metric',
                name: 'revenue',
                displayName: 'Revenue',
              },
            ],
          },
        ],
      },
    });

    expect(screen.getByText('ML store')).toBeInTheDocument();
    expect(screen.getByTestId('context-card-row-ml-store')).toHaveTextContent(
      's3://ml/churn'
    );
    expect(screen.getByTestId('context-card-row-related')).toHaveTextContent(
      'Revenue'
    );
  });

  it('leaves out the code preview and the visual when the view has neither', () => {
    renderBody({ view: { ...VIEW, badges: [] } });

    expect(screen.queryByTestId('context-card-visual')).toBeNull();
    expect(screen.queryByTestId('context-card-code')).toBeNull();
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

  it('shows the extra info beside the type visuals', () => {
    renderBody({
      view: { ...VIEW, badges: [] },
      extraInfo: <span data-testid="pipeline-status">Running</span>,
    });

    expect(screen.getByTestId('context-card-visual')).toContainElement(
      screen.getByTestId('pipeline-status')
    );
  });

  describe('links', () => {
    const TIER_PILL = {
      id: 'tier',
      label: 'Tier',
      value: 'Tier1',
      linksTo: { type: EntityType.TAG, fqn: 'Tier.Tier1' },
    };
    // The card shows two rows at most, so each case renders its own pair.
    const DOMAIN_AND_METRIC_ROWS: HoverCardView['rows'] = [
      {
        kind: 'domains',
        id: 'domains',
        label: 'Domain',
        domains: [
          {
            id: 'd1',
            type: EntityType.DOMAIN,
            name: 'Sales',
            fullyQualifiedName: 'Sales',
          },
        ],
      },
      {
        kind: 'metrics',
        id: 'metrics',
        label: 'Metrics',
        metrics: [
          {
            id: 'm1',
            type: EntityType.METRIC,
            name: 'revenue',
            fullyQualifiedName: 'revenue',
          },
        ],
      },
    ];
    const REF_ROWS: HoverCardView['rows'] = [
      {
        kind: 'refs',
        id: 'roles',
        label: 'Roles',
        refs: [
          {
            id: 'r1',
            type: EntityType.ROLE,
            name: 'DataSteward',
            fullyQualifiedName: 'DataSteward',
          },
          { id: 'x1', type: 'notARoutedType', name: 'Nowhere' },
        ],
      },
    ];

    const hrefOf = (name: string) =>
      screen.getByRole('link', { name }).getAttribute('href');

    it('links tags, glossary terms and the tier to their pages, not plain facts', () => {
      renderBody({ view: { ...VIEW, pills: [TIER_PILL, ...VIEW.pills] } });

      expect(hrefOf('PII.Sensitive')).toBe('/tag/PII.Sensitive');
      expect(hrefOf('Customer')).toBe('/glossary/Business.Customer');
      expect(hrefOf('Tier1')).toBe('/tag/Tier.Tier1');
      expect(screen.getByText('12').closest('a')).toBeNull();
      expect(screen.getByText('VARCHAR(10)').closest('a')).toBeNull();
    });

    it('links domains and metrics to their pages', () => {
      renderBody({ view: { ...VIEW, rows: DOMAIN_AND_METRIC_ROWS } });

      expect(hrefOf('Sales')).toBe('/domain/Sales');
      expect(hrefOf('revenue')).toBe('/metric/revenue');
    });

    it('links a ref to its page only when its type has one', () => {
      renderBody({ view: { ...VIEW, rows: REF_ROWS } });

      expect(hrefOf('DataSteward')).toBe('/settings/access/roles/DataSteward');
      expect(screen.getByText('Nowhere').closest('a')).toBeNull();
    });

    it("leaves a visual tag, the card's own subject, unlinked", () => {
      renderBody({
        view: {
          ...VIEW,
          badges: [],
          rows: [],
          visualTags: [
            {
              tagFQN: 'PII.Sensitive',
              source: TagSource.Classification,
              labelType: LabelType.Manual,
              state: State.Confirmed,
            },
          ],
        },
      });

      expect(screen.queryAllByRole('link')).toHaveLength(0);
    });

    it.each([
      ['tags and the tier', VIEW.rows],
      ['domains and metrics', DOMAIN_AND_METRIC_ROWS],
      ['refs', REF_ROWS],
    ])('links none of the %s on a deleted entity', (_, rows) => {
      renderBody({
        view: {
          ...VIEW,
          status: { status: 'deleted', time: 1 },
          pills: [TIER_PILL],
          rows,
        },
      });

      expect(screen.queryAllByRole('link')).toHaveLength(0);
      expect(screen.getByTestId('context-card-rows')).not.toBeEmptyDOMElement();
    });
  });

  it('has no visual slot with no badges and no extra info', () => {
    renderBody({ view: { ...VIEW, badges: [] } });

    expect(screen.queryByTestId('context-card-visual')).toBeNull();
  });
});
