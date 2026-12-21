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
import applicationsClassBase from '../../Settings/Applications/AppDetails/ApplicationsClassBase';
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

const loadIconLookup = async () => {
  const { unmount } = renderBody({});
  await screen.findByTestId('context-card-icon-tile');
  unmount();
};

describe('EntityHoverCardBody', () => {
  it('renders every slot the view carries', async () => {
    renderBody({});

    expect(screen.getByTestId('context-card-status')).toHaveTextContent(
      'Tests failing: 2'
    );
    expect(screen.getByTestId('context-card-title')).toHaveTextContent(
      'dim_address'
    );
    expect(
      await screen.findByRole('img', { name: 'Table' })
    ).toBeInTheDocument();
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

  it('shows no strip for a forbidden entity', () => {
    renderBody({
      isForbidden: true,
      view: { ...VIEW, strip: { tone: 'error', label: 'Incident' } },
    });

    expect(screen.queryByTestId('context-card-strip')).toBeNull();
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

  it("shows the title at once and draws the type's glyph", async () => {
    renderBody({});

    expect(screen.getByTestId('context-card-title')).toBeInTheDocument();
    expect(
      await screen.findByTestId('context-card-icon-tile')
    ).toBeInTheDocument();
  });

  it('draws the glyph on first paint once the icon lookup has loaded', async () => {
    await loadIconLookup();
    renderBody({});

    expect(screen.getByTestId('context-card-icon-tile')).toBeInTheDocument();
  });

  it('leaves the icon tile out for a type with no icon', async () => {
    await loadIconLookup();
    renderBody({ view: { ...VIEW, entityType: 'unknownType' } });

    expect(screen.queryByTestId('context-card-icon-tile')).toBeNull();
  });

  it("draws an app's own icon in the tile, as its settings page does", async () => {
    const getAppIcon = jest
      .spyOn(applicationsClassBase, 'getAppIcon')
      .mockReturnValue(() => <svg data-testid="data-insights-icon" />);

    renderBody({
      view: {
        ...VIEW,
        entityType: EntityType.APPLICATION,
        appName: 'DataInsightsApplication',
      },
    });

    expect(
      await screen.findByTestId('context-card-icon-tile')
    ).toContainElement(screen.getByTestId('data-insights-icon'));
    expect(getAppIcon).toHaveBeenCalledWith('DataInsightsApplication');

    getAppIcon.mockRestore();
  });
});
