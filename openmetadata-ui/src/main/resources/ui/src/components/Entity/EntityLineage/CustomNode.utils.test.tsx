/*
 *  Copyright 2024 Collate.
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
import { fireEvent, render } from '@testing-library/react';
import { ReactFlowProvider } from 'reactflow';
import { LineageDirection } from '../../../generated/api/lineage/lineageDirection';
import { Column } from '../../../generated/entity/data/table';
import { useLineageStore } from '../../../hooks/useLineageStore';
import { BASE_NODE_FILL_CLASS } from './CustomNode.constants';
import {
  ColumnContent,
  getCollapseHandle,
  getExpandHandle,
  getNodeClassNames,
} from './CustomNode.utils';

jest.mock('@openmetadata/ui-core-components', () => ({
  ...jest.requireActual('@openmetadata/ui-core-components'),
  Skeleton: jest.fn().mockImplementation(() => <p data-testid="loader" />),
}));

// Add mock before describe blocks
jest.mock('./TestSuiteSummaryWidget/TestSuiteSummaryWidget.component', () => ({
  __esModule: true,
  default: jest
    .fn()
    .mockImplementation(({ isLoading }) =>
      isLoading ? (
        <p data-testid="loader" />
      ) : (
        <div data-testid="test-suite-summary" />
      )
    ),
}));

const mockSetSelectedColumn = jest.fn();
const mockSetTracedColumns = jest.fn();

const mockLineageState = {
  setSelectedColumn: mockSetSelectedColumn,
  selectedColumn: '',
  setTracedColumns: mockSetTracedColumns,
  tracedColumns: new Set<string>(),
  sceneBand: undefined,
  columnEdges: [],
};

jest.mock('../../../hooks/useLineageStore', () => {
  return {
    useLineageStore: jest.fn((selector) =>
      selector ? selector(mockLineageState) : mockLineageState
    ),
  };
});

describe('Custom Node Utils', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (
      useLineageStore as unknown as { getState: () => typeof mockLineageState }
    ).getState = () => mockLineageState;
  });

  describe('getExpandHandle', () => {
    it('renders a Button component', () => {
      const { getByTestId } = render(
        getExpandHandle(LineageDirection.Downstream, jest.fn())
      );

      expect(getByTestId('plus-icon')).toBeInTheDocument();
    });

    it('calls the onClickHandler when clicked', () => {
      const onClickHandler = jest.fn();
      const { getByTestId } = render(
        getExpandHandle(LineageDirection.Downstream, onClickHandler)
      );

      fireEvent.click(getByTestId('plus-icon'));

      expect(onClickHandler).toHaveBeenCalled();
    });
  });

  describe('getCollapseHandle', () => {
    it('renders the collapse handle component correctly', () => {
      const onClickHandler = jest.fn();

      const { getByTestId } = render(
        getCollapseHandle(LineageDirection.Downstream, onClickHandler)
      );

      const collapseHandle = getByTestId('downstream-collapse-handle');

      expect(collapseHandle).toBeInTheDocument();
      expect(collapseHandle).toHaveClass('react-flow__handle-right');
    });

    it('calls the onClickHandler when the collapse handle is clicked', () => {
      const onClickHandler = jest.fn();

      const { getByTestId } = render(
        getCollapseHandle(LineageDirection.Upstream, onClickHandler)
      );

      const collapseHandle = getByTestId('upstream-collapse-handle');

      expect(collapseHandle).toHaveClass('react-flow__handle-left');

      fireEvent.click(collapseHandle);

      expect(onClickHandler).toHaveBeenCalledTimes(1);
    });

    it('does not bubble the click to the React Flow node', () => {
      const onClickHandler = jest.fn();
      const onNodeClick = jest.fn();

      const { getByTestId } = render(
        <div role="presentation" onClick={onNodeClick}>
          {getCollapseHandle(LineageDirection.Downstream, onClickHandler)}
        </div>
      );

      const collapseHandle = getByTestId('downstream-collapse-handle');
      fireEvent.click(collapseHandle);

      expect(collapseHandle).toHaveClass('nodrag', 'nopan');
      expect(onClickHandler).toHaveBeenCalledTimes(1);
      expect(onNodeClick).not.toHaveBeenCalled();
    });
  });

  describe('ColumnContent', () => {
    const mockColumn = {
      fullyQualifiedName: 'test.column',
      dataType: 'string',
      name: 'test column',
      constraint: 'NOT NULL',
    } as unknown as Column;

    it('should render basic column content', () => {
      const { getByTestId, getByText } = render(
        <ReactFlowProvider>
          <ColumnContent
            column={mockColumn}
            isLoading={false}
            showDataObservabilitySummary={false}
          />
        </ReactFlowProvider>
      );

      expect(getByTestId('column-test.column')).toBeInTheDocument();
      expect(getByText('test column')).toBeInTheDocument();
      expect(getByText('NOT NULL')).toBeInTheDocument();
    });

    it('keeps the column name in its own segment after the parent path', () => {
      const { getByTestId, getByText } = render(
        <ReactFlowProvider>
          <ColumnContent
            column={mockColumn}
            isLoading={false}
            parentPath="Region.Country.State"
            showDataObservabilitySummary={false}
          />
        </ReactFlowProvider>
      );

      expect(getByText('Region.Country.State.')).toBeInTheDocument();
      expect(getByText('test column')).toBeInTheDocument();
      expect(getByTestId('column-test.column')).toHaveTextContent(
        'Region.Country.State.test column'
      );
    });

    it('should apply tracing class when isColumnTraced is true', () => {
      const { getByTestId } = render(
        <ReactFlowProvider>
          <ColumnContent
            column={mockColumn}
            isLoading={false}
            showDataObservabilitySummary={false}
          />
        </ReactFlowProvider>
      );

      expect(getByTestId('column-test.column')).toHaveClass(
        'custom-node-column-container'
      );
    });

    it('should render loading on TestSuiteSummaryWidget when showDataObservabilitySummary is true with isLoading true', () => {
      const mockSummary = {
        success: 1,
        failed: 0,
        aborted: 0,
        total: 1,
      };

      const { getAllByTestId } = render(
        <ReactFlowProvider>
          <ColumnContent
            isLoading
            showDataObservabilitySummary
            column={mockColumn}
            summary={mockSummary}
          />
        </ReactFlowProvider>
      );

      expect(getAllByTestId('loader')).toHaveLength(2);
    });

    it('should render TestSuiteSummaryWidget when showDataObservabilitySummary is true', () => {
      const mockSummary = {
        success: 1,
        failed: 0,
        aborted: 0,
        total: 1,
      };

      const { getByTestId } = render(
        <ReactFlowProvider>
          <ColumnContent
            showDataObservabilitySummary
            column={mockColumn}
            isLoading={false}
            summary={mockSummary}
          />
        </ReactFlowProvider>
      );

      expect(getByTestId('test-suite-summary')).toBeInTheDocument();
    });

    it('should call onColumnClick when clicked', () => {
      const { getByTestId } = render(
        <ReactFlowProvider>
          <ColumnContent
            column={mockColumn}
            isLoading={false}
            showDataObservabilitySummary={false}
          />
        </ReactFlowProvider>
      );

      fireEvent.click(getByTestId('column-test.column'));

      expect(mockSetSelectedColumn).toHaveBeenCalledWith('test.column');
    });

    it('should call scene column callbacks on hover and click', () => {
      const onColumnHover = jest.fn();
      const onColumnSelect = jest.fn();
      const { getByTestId } = render(
        <ReactFlowProvider>
          <ColumnContent
            column={mockColumn}
            isLoading={false}
            showDataObservabilitySummary={false}
            onColumnHover={onColumnHover}
            onColumnSelect={onColumnSelect}
          />
        </ReactFlowProvider>
      );

      fireEvent.mouseEnter(getByTestId('column-test.column'));
      fireEvent.mouseLeave(getByTestId('column-test.column'));
      fireEvent.click(getByTestId('column-test.column'));

      expect(onColumnHover).toHaveBeenCalledWith('test.column');
      expect(onColumnHover).toHaveBeenCalledWith(undefined);
      expect(onColumnSelect).toHaveBeenCalledWith('test.column');
    });

    it('does not render the column menu when onColumnLineageEdit is not passed', () => {
      const { queryByTestId } = render(
        <ReactFlowProvider>
          <ColumnContent
            column={mockColumn}
            isLoading={false}
            showDataObservabilitySummary={false}
          />
        </ReactFlowProvider>
      );

      expect(queryByTestId('lineage-column-menu')).not.toBeInTheDocument();
    });

    it('renders the column menu and calls onColumnLineageEdit with the column fqn', async () => {
      const onColumnLineageEdit = jest.fn();
      const { getByTestId, findByText } = render(
        <ReactFlowProvider>
          <ColumnContent
            column={mockColumn}
            isLoading={false}
            showDataObservabilitySummary={false}
            onColumnLineageEdit={onColumnLineageEdit}
          />
        </ReactFlowProvider>
      );

      expect(getByTestId('lineage-column-menu')).toBeInTheDocument();

      fireEvent.click(getByTestId('lineage-column-menu'));
      fireEvent.click(await findByText('label.edit-upstream'));

      expect(onColumnLineageEdit).toHaveBeenCalledWith(
        'test.column',
        LineageDirection.Upstream,
        expect.anything()
      );
    });

    it('does not select the column when the column menu trigger is clicked', () => {
      const onColumnLineageEdit = jest.fn();
      const { getByTestId } = render(
        <ReactFlowProvider>
          <ColumnContent
            column={mockColumn}
            isLoading={false}
            showDataObservabilitySummary={false}
            onColumnLineageEdit={onColumnLineageEdit}
          />
        </ReactFlowProvider>
      );

      fireEvent.click(getByTestId('lineage-column-menu'));

      expect(mockSetSelectedColumn).not.toHaveBeenCalled();
    });
  });

  describe('getNodeClassNames base node fill', () => {
    const classesFor = (state: {
      isSelected?: boolean;
      showDqTracing?: boolean;
    }) =>
      getNodeClassNames({
        isBaseNode: true,
        isSelected: false,
        showDqTracing: false,
        isTraced: false,
        isChildrenListExpanded: false,
        ...state,
      });

    it.each([{}, { showDqTracing: true }])(
      'paints the base fill on an unselected base node (%o)',
      (state) => {
        expect(classesFor(state)).toContain(BASE_NODE_FILL_CLASS);
      }
    );

    it.each([{ isSelected: true }, { isSelected: true, showDqTracing: true }])(
      'leaves the fill to the selected state (%o)',
      (state) => {
        const classes = classesFor(state);

        expect(classes).toContain('lineage-base-node');
        expect(classes).not.toContain(BASE_NODE_FILL_CLASS);
      }
    );
  });
});
