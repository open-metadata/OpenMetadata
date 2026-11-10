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
import { fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { BusinessProcessLinks } from '../../../../generated/api/data/businessProcessLinks';
import { ShapeInfo } from '../ProcessCanvas/bpmn.types';
import ProcessElementPanel from './ProcessElementPanel';

jest.mock(
  '../../../DataAssets/DataAssetSelectList/DataAssetSelectList',
  () => ({
    __esModule: true,
    default: ({
      value,
      onChange,
      renderTrigger,
    }: {
      value: { reference: unknown }[];
      onChange: (next: unknown[]) => void;
      renderTrigger: (state: { open: () => void }) => JSX.Element;
    }) => (
      <>
        {renderTrigger({
          open: () =>
            onChange([
              ...value,
              {
                reference: { id: 't-2', type: 'table', name: 'customers' },
              },
            ]),
        })}
      </>
    ),
  })
);

const dataStore: ShapeInfo = {
  id: 'DS_1',
  kind: 'dataStore',
  name: 'Orders DB',
  documentation: 'Holds every order',
  laneIds: [],
  isCollection: false,
  isParallelEventGateway: false,
};

const links: BusinessProcessLinks = {
  hiddenLinks: 2,
  linkTargets: [{ kind: 'dataStore', entityTypes: ['table'] }],
  links: [
    {
      elementId: 'DS_1',
      entity: {
        id: 't-1',
        type: 'table',
        name: 'orders',
        fullyQualifiedName: 'db.orders',
      },
    },
    {
      dangling: true,
      elementId: 'Gone_1',
      entity: {
        id: 't-9',
        type: 'table',
        name: 'legacy',
        fullyQualifiedName: 'db.legacy',
      },
    },
  ],
};

const renderPanel = (props = {}) => {
  const onChangeLinks = jest.fn().mockResolvedValue(undefined);

  render(
    <MemoryRouter>
      <ProcessElementPanel
        canEdit
        businessProcessFqn="orders-flow"
        element={dataStore}
        links={links}
        onChangeLinks={onChangeLinks}
        {...props}
      />
    </MemoryRouter>
  );

  return onChangeLinks;
};

describe('ProcessElementPanel', () => {
  it('shows the selected element, its links, removed-element links and the hidden count', () => {
    renderPanel();

    expect(screen.getByTestId('process-element-name')).toHaveTextContent(
      'Orders DB'
    );
    expect(screen.getByTestId('process-element-kind')).toHaveTextContent(
      'dataStore'
    );
    expect(
      screen.getByTestId('process-element-documentation')
    ).toHaveTextContent('Holds every order');
    expect(screen.getByTestId('process-link-t-1')).toHaveTextContent('orders');
    expect(screen.getByTestId('process-dangling-links')).toHaveTextContent(
      'Gone_1: legacy'
    );
    expect(screen.getByTestId('process-hidden-links')).toBeInTheDocument();
  });

  it('removes a link with the literal remove payload', () => {
    const onChangeLinks = renderPanel();

    fireEvent.click(screen.getByTestId('unlink-t-1'));

    expect(onChangeLinks).toHaveBeenCalledWith({
      remove: [
        {
          elementId: 'DS_1',
          entity: {
            id: 't-1',
            type: 'table',
            name: 'orders',
            fullyQualifiedName: 'db.orders',
          },
        },
      ],
    });
  });

  it('removes a link to an element that left the diagram', () => {
    const onChangeLinks = renderPanel();

    fireEvent.click(screen.getByTestId('unlink-t-9'));

    expect(onChangeLinks).toHaveBeenCalledWith({
      remove: [expect.objectContaining({ elementId: 'Gone_1' })],
    });
  });

  it('adds the asset a picker selects with the literal add payload', () => {
    const onChangeLinks = renderPanel();

    fireEvent.click(screen.getByRole('button', { name: 'label.link-entity' }));

    expect(onChangeLinks).toHaveBeenCalledWith({
      add: [{ elementId: 'DS_1', entity: { id: 't-2', type: 'table' } }],
      remove: [],
    });
  });

  it('offers no picker for a kind the server does not allow links on', () => {
    renderPanel({ element: { ...dataStore, kind: 'startEvent' } });

    expect(
      screen.queryByRole('button', { name: 'label.link-entity' })
    ).not.toBeInTheDocument();
    expect(screen.queryByTestId('process-link-t-1')).not.toBeInTheDocument();
  });

  it('hides every edit action without edit permission', () => {
    renderPanel({ canEdit: false });

    expect(screen.queryByTestId('unlink-t-1')).not.toBeInTheDocument();
    expect(
      screen.queryByRole('button', { name: 'label.link-entity' })
    ).not.toBeInTheDocument();
  });
});
