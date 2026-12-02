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
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { EntityHeader } from '../../../generated/system/ui/page';
import EntityHeaderProperties from './EntityHeaderProperties';
import { HeaderProperty } from './EntityHeaderProperties.types';

const property = (
  id: string,
  overrides: Partial<HeaderProperty> = {}
): HeaderProperty => ({
  id: id as HeaderProperty['id'],
  label: `${id}-label`,
  isEmpty: false,
  isReadOnly: true,
  content: <span>{`${id}-value`}</span>,
  ...overrides,
});

const standardProperties = ['p1', 'p2', 'p3', 'p4', 'p5', 'p6', 'p7'].map(
  (id) => property(id)
);
const customProperty = property('extension.steward', {
  customPropertyType: 'User',
  isReadOnly: false,
});
const notesProperty = property('extension.notes', {
  customPropertyType: 'Markdown',
  isUnsupported: true,
  isReadOnly: false,
});
const properties = [...standardProperties, customProperty, notesProperty];

const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });

const shownIds = () =>
  screen
    .getAllByTestId(/^header-property-(?!toggle)/)
    .map((element) =>
      element.getAttribute('data-testid')?.replace('header-property-', '')
    );

describe('EntityHeaderProperties', () => {
  it('shows the first six standard properties and the rest behind Show more', async () => {
    render(<EntityHeaderProperties properties={properties} />);

    expect(shownIds()).toEqual(['p1', 'p2', 'p3', 'p4', 'p5', 'p6']);

    const toggle = screen.getByTestId('header-properties-toggle');

    expect(toggle).toHaveTextContent('label.show-count-more');
    expect(toggle).toHaveAttribute('aria-expanded', 'false');

    await user.click(toggle);

    expect(shownIds()).toEqual(['p1', 'p2', 'p3', 'p4', 'p5', 'p6', 'p7']);
    expect(toggle).toHaveTextContent('label.show-less');
    expect(toggle).toHaveAttribute('aria-expanded', 'true');
  });

  it('draws the saved header in its order without the Show more toggle when it fits', () => {
    render(
      <EntityHeaderProperties
        entityHeader={{
          properties: ['extension.steward', 'p3', 'missing', 'extension.notes'],
        }}
        properties={properties}
      />
    );

    expect(shownIds()).toEqual(['extension.steward', 'p3']);
    expect(
      screen.queryByTestId('header-properties-toggle')
    ).not.toBeInTheDocument();
    expect(
      screen.queryByTestId('customize-header-button')
    ).not.toBeInTheDocument();
  });

  it('shows an empty read-only property as a dash unless empty properties are hidden', () => {
    const emptyFirst = [property('p1', { isEmpty: true }), property('p2')];
    const { rerender } = render(
      <EntityHeaderProperties
        entityHeader={{ properties: ['p1', 'p2'] }}
        properties={emptyFirst}
      />
    );

    expect(shownIds()).toEqual(['p1', 'p2']);
    expect(screen.getByTestId('header-property-p1')).toHaveTextContent('--');

    rerender(
      <EntityHeaderProperties
        entityHeader={{ properties: ['p1', 'p2'], showEmptyProperties: false }}
        properties={emptyFirst}
      />
    );

    expect(shownIds()).toEqual(['p2']);
  });

  describe('customize header panel', () => {
    const openPanel = async (entityHeader?: EntityHeader) => {
      const onEntityHeaderChange = jest.fn();
      render(
        <EntityHeaderProperties
          entityHeader={entityHeader}
          properties={properties}
          onEntityHeaderChange={onEntityHeaderChange}
        />
      );
      await user.click(screen.getByTestId('customize-header-button'));

      return { onEntityHeaderChange, panel: screen.getByRole('dialog') };
    };

    it('lists pinned properties in rank order and the rest under Not in header', async () => {
      const { panel } = await openPanel();
      const pinned = within(panel).getByTestId('pinned-header-properties');
      const unpinned = within(panel).getByTestId('unpinned-header-properties');

      expect(within(pinned).getAllByRole('row')).toHaveLength(7);
      expect(
        within(unpinned).getByText('extension.steward-label')
      ).toBeVisible();
      expect(within(unpinned).getByText('User')).toBeVisible();
      expect(
        within(
          within(pinned).getByTestId('pinned-header-property-p6')
        ).getByTestId('header-properties-fit-marker')
      ).toBeVisible();
    });

    it('applies the pinned order and the empty-property choice', async () => {
      const { panel, onEntityHeaderChange } = await openPanel();

      await user.click(within(panel).getByTestId('header-property-toggle-p2'));
      await user.click(
        within(panel).getByTestId('header-property-toggle-extension.steward')
      );
      await user.click(
        within(panel).getByTestId('show-empty-header-properties')
      );
      await user.click(within(panel).getByTestId('apply-header-properties'));

      expect(onEntityHeaderChange).toHaveBeenCalledWith({
        properties: ['p1', 'p3', 'p4', 'p5', 'p6', 'p7', 'extension.steward'],
        showEmptyProperties: false,
      });
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    });

    it('puts the fit marker after the sixth pinned property, even ones this entity leaves empty', async () => {
      render(
        <EntityHeaderProperties
          properties={standardProperties.map((standard, index) =>
            index === 1 || index === 2
              ? { ...standard, isEmpty: true, isReadOnly: true }
              : standard
          )}
          onEntityHeaderChange={jest.fn()}
        />
      );
      await user.click(screen.getByTestId('customize-header-button'));
      const panel = screen.getByRole('dialog');

      expect(
        within(
          within(panel).getByTestId('pinned-header-property-p6')
        ).getByTestId('header-properties-fit-marker')
      ).toBeVisible();
    });

    it('re-ranks the pinned rows when one is unpinned', async () => {
      const { panel } = await openPanel();
      const rankOf = (id: string) =>
        within(panel).getByTestId(`pinned-header-property-${id}`).textContent;

      expect(rankOf('p2')).toMatch(/^2/);

      await user.click(within(panel).getByTestId('header-property-toggle-p1'));

      expect(rankOf('p2')).toMatch(/^1/);
    });

    it('discards the draft on cancel', async () => {
      const { panel, onEntityHeaderChange } = await openPanel();

      await user.click(within(panel).getByTestId('header-property-toggle-p1'));
      await user.click(within(panel).getByText('label.cancel'));

      expect(onEntityHeaderChange).not.toHaveBeenCalled();
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    });

    it('stores a header reset to the default as unset', async () => {
      const { panel, onEntityHeaderChange } = await openPanel({
        properties: ['extension.steward', 'p1'],
      });

      await user.click(within(panel).getByTestId('reset-header-properties'));
      await user.click(within(panel).getByTestId('apply-header-properties'));

      expect(onEntityHeaderChange).toHaveBeenCalledWith(undefined);
    });

    it('applies nothing when the draft is unchanged', async () => {
      const { panel, onEntityHeaderChange } = await openPanel();

      await user.click(within(panel).getByTestId('apply-header-properties'));

      expect(onEntityHeaderChange).not.toHaveBeenCalled();
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    });

    it('lists a property the header cannot show apart, with its switch disabled', async () => {
      const { panel } = await openPanel({
        properties: ['p1', 'extension.notes'],
      });

      expect(
        within(panel).queryByTestId('pinned-header-property-extension.notes')
      ).not.toBeInTheDocument();
      expect(
        within(
          within(panel).getByTestId('unsupported-header-properties')
        ).getByText('extension.notes-label')
      ).toBeVisible();
      expect(
        within(
          within(panel).getByTestId(
            'unsupported-header-property-extension.notes'
          )
        ).getByRole('switch')
      ).toBeDisabled();
    });

    it('says when every matching property is pinned, or that nothing matched', async () => {
      const { panel } = await openPanel({
        properties: [
          ...standardProperties.map(({ id }) => id),
          'extension.steward',
        ],
      });

      expect(
        within(panel).getByText('message.every-matching-property-in-header')
      ).toBeVisible();
      expect(
        within(panel).queryByText('message.no-matching-properties-in-header')
      ).not.toBeInTheDocument();

      await user.type(
        within(panel).getByTestId('header-property-search'),
        'no such property'
      );

      expect(
        await within(panel).findByText('message.no-match-found')
      ).toBeVisible();
      expect(
        within(panel).queryByText('message.no-matching-properties-in-header')
      ).not.toBeInTheDocument();
      expect(
        within(panel).queryByText('message.every-matching-property-in-header')
      ).not.toBeInTheDocument();
    });

    it('lists only the locked property when the search finds nothing else', async () => {
      const { panel } = await openPanel();

      await user.type(
        within(panel).getByTestId('header-property-search'),
        'notes'
      );

      expect(
        await within(panel).findByText(
          'message.no-matching-properties-in-header'
        )
      ).toBeVisible();
      expect(
        within(panel).getByTestId('unsupported-header-property-extension.notes')
      ).toBeVisible();
      expect(
        within(panel).queryByTestId('unpinned-header-properties')
      ).not.toBeInTheDocument();
      expect(
        within(panel).queryByText('message.every-matching-property-in-header')
      ).not.toBeInTheDocument();
    });

    it('narrows both lists by filter and search, without the fit marker', async () => {
      const { panel } = await openPanel();

      await user.click(
        within(panel).getByTestId('header-property-filter-custom')
      );

      expect(
        within(panel).queryByTestId('pinned-header-property-p1')
      ).not.toBeInTheDocument();
      expect(
        within(panel).getByTestId('unpinned-header-property-extension.steward')
      ).toBeVisible();

      await user.click(within(panel).getByTestId('header-property-filter-all'));
      await user.type(
        within(panel).getByTestId('header-property-search'),
        'P5'
      );

      await waitFor(() =>
        expect(
          within(panel).queryByTestId('pinned-header-property-p1')
        ).not.toBeInTheDocument()
      );

      expect(
        within(panel).getByTestId('pinned-header-property-p5')
      ).toBeVisible();
      expect(
        within(panel).queryByTestId('header-properties-fit-marker')
      ).not.toBeInTheDocument();
    });
  });
});
