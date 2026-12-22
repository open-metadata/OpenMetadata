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
import {
  act,
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { createRef } from 'react';
import { Node } from 'reactflow';
import { LineageDirection } from '../../../generated/api/lineage/lineageDirection';
import { getDataModelByFqn } from '../../../rest/dataModelsAPI';
import { getTableDetailsByFQN } from '../../../rest/tableAPI';
import { getAggregationOptions } from '../../../utils/ExploreUtils';
import { DataAssetOption } from '../../DataAssets/DataAssetAsyncSelectList/DataAssetAsyncSelectList.interface';
import AddLineagePopover from './AddLineagePopover';

jest.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));
jest.mock('../../../rest/tableAPI', () => ({
  getTableDetailsByFQN: jest.fn(),
}));
jest.mock('../../../rest/dataModelsAPI', () => ({
  getDataModelByFqn: jest.fn(),
}));
jest.mock('../../../utils/ExploreUtils', () => ({
  getAggregationOptions: jest.fn(),
}));
jest.mock('../../../utils/ToastUtils', () => ({ showErrorToast: jest.fn() }));

const ORDERS: DataAssetOption = {
  displayName: 'orders',
  name: 'orders',
  value: 's.d.sc.orders',
  reference: { id: 'b', type: 'table', fullyQualifiedName: 's.d.sc.orders' },
};

// The asset list is its own tested component; here it only has to hand back a pick.
jest.mock(
  '../../DataAssets/DataAssetAsyncSelectList/DataAssetAsyncSelectList',
  () => ({
    __esModule: true,
    default: ({
      onChange,
      searchIndex,
      queryFilter,
    }: {
      onChange: (option: DataAssetOption) => void;
      searchIndex: string;
      queryFilter?: unknown;
    }) => (
      <button
        data-query-filter={JSON.stringify(queryFilter)}
        data-search-index={searchIndex}
        data-testid="pick-orders"
        onClick={() => onChange(ORDERS)}>
        pick
      </button>
    ),
  })
);

const triggerRef = createRef<HTMLElement>() as { current: HTMLElement };
triggerRef.current = document.createElement('button');

const baseProps = {
  excludeEntityId: 'self',
  nodeName: 'customers',
  onClose: jest.fn(),
  onSubmit: jest.fn().mockResolvedValue(true),
};

// FilterSelect's menu does not settle under userEvent's pointer sequence in
// jsdom; a plain click opens it and picks a row.
const pickType = async (index = 'table') => {
  fireEvent.click(screen.getByTestId('add-lineage-type-select'));
  fireEvent.click(
    within(await screen.findByTestId('drop-down-menu')).getByTestId(index)
  );
};

describe('AddLineagePopover', () => {
  let user: ReturnType<typeof userEvent.setup>;

  beforeEach(() => {
    jest.clearAllMocks();
    user = userEvent.setup({ delay: null, pointerEventsCheck: 0 });
    (getAggregationOptions as jest.Mock).mockResolvedValue({
      data: {
        aggregations: {
          'sterms#entityType': {
            buckets: [{ key: 'table', doc_count: 528 }],
          },
        },
      },
    });
  });

  const open = (direction = LineageDirection.Downstream, columnFqn?: string) =>
    render(
      <AddLineagePopover
        {...baseProps}
        request={{ nodeId: 'n1', direction, columnFqn, triggerRef }}
      />
    );

  it('renders nothing without a request', () => {
    render(<AddLineagePopover {...baseProps} />);

    expect(screen.queryByTestId('add-lineage-popover')).not.toBeInTheDocument();
  });

  it('renders as the floating creation drawer', () => {
    open();

    expect(screen.getByRole('dialog')).toHaveAttribute(
      'data-variant',
      'floating'
    );
  });

  it('stays open on a backdrop click', () => {
    open();
    // jsdom has no PointerEvent, so react-aria watches mousedown/mouseup for
    // outside interactions.
    const backdrop = screen.getByTestId('add-lineage-popover');
    fireEvent.mouseDown(backdrop, { button: 0 });
    fireEvent.mouseUp(backdrop, { button: 0 });

    expect(baseProps.onClose).not.toHaveBeenCalled();
  });

  it('closes from the close button, Cancel and Escape', async () => {
    open();

    await user.click(screen.getByRole('button', { name: 'label.close' }));
    await user.click(screen.getByTestId('add-lineage-cancel'));
    await user.keyboard('{Escape}');

    expect(baseProps.onClose).toHaveBeenCalledTimes(3);
  });

  it('shows the direction title', () => {
    open(LineageDirection.Upstream);

    expect(screen.getAllByText('label.add-upstream').length).toBeGreaterThan(0);
  });

  it.each([
    [LineageDirection.Upstream, 'upstream'],
    [LineageDirection.Downstream, 'downstream'],
  ])(
    'shows the %s subtitle in the header and the full description in the body',
    (direction, key) => {
      open(direction);
      const banner = screen.getByRole('banner');
      const description = screen.getByTestId('add-lineage-description');

      expect(banner).toHaveTextContent(`message.add-${key}-lineage-subtitle`);
      expect(description).toHaveTextContent(
        `message.add-${key}-lineage-description`
      );
      expect(screen.getByRole('main')).toContainElement(description);
      expect(banner).not.toHaveTextContent(
        `message.add-${key}-lineage-description`
      );
    }
  );

  it('lists asset types with their counts', async () => {
    open();
    fireEvent.click(screen.getByTestId('add-lineage-type-select'));
    const menu = await screen.findByTestId('drop-down-menu');

    await waitFor(() =>
      expect(within(menu).getByTestId('table')).toHaveTextContent('528')
    );
  });

  // The real asset picker hides its focused input once a value is picked, which
  // drops focus out of the drawer and leaves Esc with nothing to close.
  it('focuses Add once an asset is picked, so Esc still closes the drawer', async () => {
    open();
    await pickType();
    fireEvent.click(screen.getByTestId('pick-orders'));

    await waitFor(() =>
      expect(screen.getByTestId('add-lineage-submit')).toHaveFocus()
    );

    await user.keyboard('{Escape}');

    expect(baseProps.onClose).toHaveBeenCalledTimes(1);
  });

  it('searches the chosen type without the current entity and submits on Add', async () => {
    open();

    expect(screen.getByTestId('add-lineage-submit')).toBeDisabled();

    await pickType();
    const list = screen.getByTestId('pick-orders');

    expect(list).toHaveAttribute('data-search-index', 'table');
    // The `id` field is mapped as `text` in the asset indexes, so a bare
    // `term: { id }` exclusion is a no-op (the hyphenated UUID is tokenized).
    // Exclude self by the document `_id` via an `ids` query instead, matching
    // the codebase's established pattern (DataProductPureUtils, InputOutputPortsTab).
    expect(
      JSON.parse(list.getAttribute('data-query-filter') ?? 'null')
    ).toEqual({
      query: { bool: { must_not: [{ ids: { values: ['self'] } }] } },
    });

    fireEvent.click(list);

    expect(baseProps.onSubmit).not.toHaveBeenCalled();

    fireEvent.click(screen.getByTestId('add-lineage-submit'));

    await waitFor(() =>
      expect(baseProps.onSubmit).toHaveBeenCalledWith({
        entity: { id: 'b', type: 'table', fullyQualifiedName: 's.d.sc.orders' },
      })
    );
  });

  it('omits the exclusion filter entirely when no entity is being excluded', async () => {
    render(
      <AddLineagePopover
        {...baseProps}
        excludeEntityId={undefined}
        request={{
          nodeId: 'n1',
          direction: LineageDirection.Downstream,
          triggerRef,
        }}
      />
    );

    await pickType();
    const list = screen.getByTestId('pick-orders');

    expect(list.getAttribute('data-query-filter')).toBeNull();
  });

  it('previews the new edge with the current node on the matching side', async () => {
    open(LineageDirection.Upstream);
    await pickType();
    fireEvent.click(screen.getByTestId('pick-orders'));

    expect(screen.getByTestId('add-lineage-preview').textContent).toMatch(
      /orders.*customers/
    );
  });

  it('picks a column edit target among the canvas nodes and submits the column', async () => {
    (getTableDetailsByFQN as jest.Mock).mockResolvedValue({
      columns: [{ name: 'id', fullyQualifiedName: 's.d.sc.orders.id' }],
    });
    const canvasNode = (node: Record<string, unknown>) =>
      ({ id: node.id, position: { x: 0, y: 0 }, data: { node } } as Node);
    render(
      <AddLineagePopover
        {...baseProps}
        canvasNodes={[
          canvasNode({
            id: 'self',
            name: 'self',
            fullyQualifiedName: 's.d.sc.self',
            entityType: 'table',
          }),
          canvasNode({
            id: 'b',
            name: 'orders',
            fullyQualifiedName: 's.d.sc.orders',
            entityType: 'table',
          }),
          canvasNode({
            id: 'p',
            name: 'etl',
            fullyQualifiedName: 's.etl',
            entityType: 'pipeline',
          }),
        ]}
        excludeEntityId="self"
        request={{
          nodeId: 'n1',
          direction: LineageDirection.Downstream,
          columnFqn: 's.d.sc.self.id',
          triggerRef,
        }}
      />
    );

    // The catalog-wide type and asset search is not offered for a column.
    expect(
      screen.queryByTestId('add-lineage-type-select')
    ).not.toBeInTheDocument();

    await user.click(
      within(screen.getByTestId('add-lineage-canvas-asset-select')).getByRole(
        'button'
      )
    );

    // Only column-carrying nodes other than the current one are listed.
    expect(screen.getAllByRole('option')).toHaveLength(1);

    await user.click(screen.getByRole('option', { name: /orders/ }));

    expect(screen.getByTestId('add-lineage-submit')).toBeDisabled();

    await user.click(
      within(screen.getByTestId('add-lineage-column-select')).getByRole(
        'button'
      )
    );
    await user.click(await screen.findByRole('option', { name: 'id' }));
    fireEvent.click(screen.getByTestId('add-lineage-submit'));

    await waitFor(() =>
      expect(baseProps.onSubmit).toHaveBeenCalledWith({
        entity: { id: 'b', type: 'table', fullyQualifiedName: 's.d.sc.orders' },
        columnFqn: 's.d.sc.orders.id',
      })
    );

    expect(getTableDetailsByFQN).toHaveBeenCalledWith('s.d.sc.orders', {
      fields: 'columns',
    });
  });

  // A metric is its own single column endpoint, keyed by its FQN.
  const METRIC_NODE = {
    id: 'm',
    name: 'total_sales',
    displayName: 'Total Sales',
    fullyQualifiedName: 'total_sales',
    entityType: 'metric',
  };
  const canvasAsset = (node: Record<string, unknown>) =>
    ({ id: node.id, position: { x: 0, y: 0 }, data: { node } } as Node);

  it('connects a column to a metric on the canvas, the metric being the column', async () => {
    render(
      <AddLineagePopover
        {...baseProps}
        canvasNodes={[
          canvasAsset({
            id: 'self',
            name: 'self',
            fullyQualifiedName: 's.d.sc.self',
            entityType: 'table',
          }),
          canvasAsset(METRIC_NODE),
        ]}
        excludeEntityId="self"
        request={{
          nodeId: 'self',
          direction: LineageDirection.Downstream,
          columnFqn: 's.d.sc.self.amount',
          triggerRef,
        }}
      />
    );

    await user.click(
      within(screen.getByTestId('add-lineage-canvas-asset-select')).getByRole(
        'button'
      )
    );
    await user.click(screen.getByRole('option', { name: /Total Sales/ }));

    // There is no column to pick: the metric itself is the endpoint.
    expect(
      screen.queryByTestId('add-lineage-column-select')
    ).not.toBeInTheDocument();
    expect(screen.getByTestId('add-lineage-preview').textContent).toMatch(
      /customers\.amount.*Total Sales$/
    );

    fireEvent.click(screen.getByTestId('add-lineage-submit'));

    await waitFor(() =>
      expect(baseProps.onSubmit).toHaveBeenCalledWith({
        entity: { id: 'm', type: 'metric', fullyQualifiedName: 'total_sales' },
        columnFqn: 'total_sales',
      })
    );

    expect(getTableDetailsByFQN).not.toHaveBeenCalled();
    expect(getDataModelByFqn).not.toHaveBeenCalled();
  });

  it("names a metric's own endpoint by the metric alone when it is edited", async () => {
    (getTableDetailsByFQN as jest.Mock).mockResolvedValue({
      columns: [{ name: 'id', fullyQualifiedName: 's.d.sc.orders.id' }],
    });
    render(
      <AddLineagePopover
        {...baseProps}
        canvasNodes={[
          canvasAsset(METRIC_NODE),
          canvasAsset({
            id: 'b',
            name: 'orders',
            fullyQualifiedName: 's.d.sc.orders',
            entityType: 'table',
          }),
        ]}
        excludeEntityId="m"
        nodeName="Total Sales"
        request={{
          nodeId: 'm',
          direction: LineageDirection.Upstream,
          columnFqn: 'total_sales',
          triggerRef,
        }}
      />
    );

    await user.click(
      within(screen.getByTestId('add-lineage-canvas-asset-select')).getByRole(
        'button'
      )
    );
    await user.click(screen.getByRole('option', { name: /orders/ }));
    await user.click(
      within(screen.getByTestId('add-lineage-column-select')).getByRole(
        'button'
      )
    );
    await user.click(await screen.findByRole('option', { name: 'id' }));

    expect(screen.getByTestId('add-lineage-preview').textContent).toMatch(
      /orders\.id.*Total Sales$/
    );

    fireEvent.click(screen.getByTestId('add-lineage-submit'));

    await waitFor(() =>
      expect(baseProps.onSubmit).toHaveBeenCalledWith({
        entity: { id: 'b', type: 'table', fullyQualifiedName: 's.d.sc.orders' },
        columnFqn: 's.d.sc.orders.id',
      })
    );
  });

  it('stays open when submit fails, and ignores duplicate submits', async () => {
    let resolveSubmit: (value: boolean) => void = (_value: boolean) =>
      undefined;
    baseProps.onSubmit.mockImplementation(
      () =>
        new Promise<boolean>((resolve) => {
          resolveSubmit = resolve;
        })
    );
    open();
    await pickType();
    fireEvent.click(screen.getByTestId('pick-orders'));
    fireEvent.click(screen.getByTestId('add-lineage-submit'));
    fireEvent.click(screen.getByTestId('add-lineage-submit'));

    expect(baseProps.onSubmit).toHaveBeenCalledTimes(1);
    expect(screen.getByTestId('add-lineage-cancel')).toBeDisabled();

    await act(async () => resolveSubmit(false));

    expect(baseProps.onClose).not.toHaveBeenCalled();
    expect(screen.getByTestId('add-lineage-popover')).toBeInTheDocument();
  });
});
