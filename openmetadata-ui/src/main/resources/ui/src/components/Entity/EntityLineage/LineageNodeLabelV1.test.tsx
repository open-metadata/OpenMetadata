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
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { EntityType } from '../../../enums/entity.enum';
import {
  DataType,
  ModelType,
  TableType,
} from '../../../generated/entity/data/table';
import { useLineageStore } from '../../../hooks/useLineageStore';
import { LineageNodeType } from '../../../interface/lineage.interface';
import { getTestCaseExecutionSummary } from '../../../rest/testAPI';
import LineageNodeLabelV1 from './LineageNodeLabelV1';

jest.mock('../../../hooks/useLineageStore', () => ({
  useLineageStore: jest.fn(),
}));

jest.mock('../../../rest/testAPI', () => ({
  getTestCaseExecutionSummary: jest.fn(),
}));

jest.mock('../../../utils/i18next/LocalUtil', () => ({
  Transi18next: ({ values }: { values: { count: number; entity: string } }) => (
    <span>{`${values.count} ${values.entity}`}</span>
  ),
}));

jest.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string) => {
      if (key === 'message.only-show-columns-with-lineage') {
        return 'Only show columns with Lineage';
      }

      if (key === 'label.view') {
        return 'View';
      }

      return key;
    },
  }),
}));

jest.mock('../../../utils/EntityIconUtils', () => ({
  getEntityIcon: jest.fn(() => <div>EntityIcon</div>),
}));
jest.mock('../../../utils/EntityServiceIconUtils', () => ({
  getServiceIcon: jest.fn(() => <div>ServiceIcon</div>),
}));

jest.mock('../../../utils/EntityLineageNodeUtils', () => ({
  getEntityChildrenAndLabel: jest.fn((node) => {
    const children =
      node.entityType === 'pipeline' ? node.tasks ?? [] : node.columns ?? [];
    const isPipeline = node.entityType === 'pipeline';

    return {
      children,
      childHeading: isPipeline ? 'Task' : 'Column',
      childrenHeading: isPipeline ? 'Tasks' : 'Columns',
      childrenCount: children.length,
    };
  }),
}));

jest.mock('../../../utils/EntityBreadcrumbPureUtils', () => ({
  getEntityBreadcrumbs: jest.fn((entity) => {
    const fqn = entity?.fullyQualifiedName ?? '';
    if (!fqn) {
      return [];
    }
    const parts = fqn.split('.');

    return parts.slice(0, -1).map((part: string) => ({ name: part, url: '' }));
  }),
}));

jest.mock('../../../utils/EntityNameUtils', () => ({
  getEntityName: jest.fn((entity) => entity?.name || entity?.displayName || ''),
  getEntityNameLabel: jest.fn(
    (type: string) =>
      ({ table: 'Table', apiEndpoint: 'API Endpoint' }[type] ?? type)
  ),
}));

const mockToggleColumnsList = jest.fn();
const mockToggleOnlyShowColumnsWithLineageFilterActive = jest.fn();

const mockBasicNode = {
  id: 'test-node-id',
  fullyQualifiedName: 'sample_data.ecommerce_db.shopify.dim_customer',
  name: 'dim_customer',
  entityType: EntityType.TABLE,
  type: EntityType.TABLE,
  deleted: false,
  columns: [
    { name: 'col1', dataType: DataType.Varchar, fullyQualifiedName: 'col1' },
    { name: 'col2', dataType: DataType.Varchar, fullyQualifiedName: 'col2' },
    { name: 'col3', dataType: DataType.Varchar, fullyQualifiedName: 'col3' },
  ],
} satisfies LineageNodeType;

const mockNodeWithDbt = {
  ...mockBasicNode,
  dataModel: {
    columns: mockBasicNode.columns,
    modelType: ModelType.Dbt,
    resourceType: 'model',
  },
};

const mockNodeWithDbtSeed = {
  ...mockBasicNode,
  dataModel: {
    columns: mockBasicNode.columns,
    modelType: ModelType.Dbt,
    resourceType: 'seed',
  },
};

const mockDeletedNode = {
  ...mockBasicNode,
  deleted: true,
};

const mockNodeWithTestSuite = {
  ...mockBasicNode,
  testSuite: {
    id: 'test-suite-id',
    name: 'test-suite-name',
    fullyQualifiedName: 'test-suite-fqn',
    type: 'testSuite',
  },
};

const mockNodeWithoutChildren = {
  id: 'test-node-no-children',
  fullyQualifiedName: 'sample_data.ecommerce_db.shopify.no_children',
  name: 'no_children',
  entityType: EntityType.TABLE,
  type: EntityType.TABLE,
  deleted: false,
  columns: [],
} satisfies LineageNodeType;

const defaultLineageStore = {
  isDQEnabled: false,
};

describe('LineageNodeLabelV1', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (useLineageStore as unknown as jest.Mock).mockReturnValue(
      defaultLineageStore
    );
    (getTestCaseExecutionSummary as jest.Mock).mockResolvedValue({
      testPassed: 5,
      testFailed: 2,
      testAborted: 1,
    });
  });

  describe('EntityLabel Component', () => {
    it('shows the asset count of a container node as a pill', () => {
      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={{
            ...mockBasicNode,
            lineageMapSubtitle: 'Snowflake · service',
            lineageMapCount: { count: 146, entity: 'tables' },
          }}
        />
      );

      expect(screen.getByTestId('lineage-node-count')).toHaveTextContent(
        '146 tables'
      );
      expect(screen.getByText('Snowflake · service')).toBeInTheDocument();
    });

    it('shows no count pill for a node without a count', () => {
      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={mockBasicNode}
        />
      );

      expect(
        screen.queryByTestId('lineage-node-count')
      ).not.toBeInTheDocument();
    });

    it('should render entity label with display name', () => {
      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={mockBasicNode}
        />
      );

      expect(
        screen.getByTestId('entity-header-display-name')
      ).toBeInTheDocument();
      expect(
        screen.getByTestId('entity-header-display-name')
      ).toHaveTextContent('dim_customer');
    });

    it('should render breadcrumbs from fully qualified name', () => {
      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={mockBasicNode}
        />
      );

      const breadcrumbs = screen.getByTestId('lineage-breadcrumbs');

      expect(breadcrumbs).toBeInTheDocument();

      expect(screen.getByText('sample_data')).toBeInTheDocument();
      expect(screen.getByText('ecommerce_db')).toBeInTheDocument();
      expect(screen.getByText('shopify')).toBeInTheDocument();
    });

    it('should render dbt icon when node has dbt model', () => {
      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={mockNodeWithDbt}
        />
      );

      expect(screen.getByTestId('dbt-icon')).toBeInTheDocument();
    });

    it('should not render dbt icon when node has dbt seed resource type', () => {
      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={mockNodeWithDbtSeed}
        />
      );

      expect(screen.queryByTestId('dbt-icon')).not.toBeInTheDocument();
    });

    it('should render deleted icon when node is deleted', () => {
      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={mockDeletedNode}
        />
      );

      expect(screen.getByTestId('node-deleted-icon')).toBeInTheDocument();
    });

    it('should not render dbt icon when node is deleted', () => {
      const deletedNodeWithDbt = {
        ...mockNodeWithDbt,
        deleted: true,
      };

      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={deletedNodeWithDbt}
        />
      );

      expect(screen.queryByTestId('dbt-icon')).not.toBeInTheDocument();
      expect(screen.getByTestId('node-deleted-icon')).toBeInTheDocument();
    });

    it('should render service icon', () => {
      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={mockBasicNode}
        />
      );

      expect(screen.getByText('ServiceIcon')).toBeInTheDocument();
    });
  });

  describe('EntityFooter Component', () => {
    it('should render footer when node has columns', () => {
      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={mockBasicNode}
          toggleColumnsList={mockToggleColumnsList}
        />
      );

      expect(
        screen.getByTestId('children-info-dropdown-btn')
      ).toBeInTheDocument();
      expect(screen.getByText('3 Columns')).toBeInTheDocument();
    });

    it('should not render footer when node has no children', () => {
      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={mockNodeWithoutChildren}
        />
      );

      expect(
        screen.queryByTestId('children-info-dropdown-btn')
      ).not.toBeInTheDocument();
    });

    describe('lineageMapChildrenCount precedence', () => {
      it('should prefer the scene full count over the truncated local count', () => {
        // Simulates a Field-band scene node: the backend ships a 10-item
        // (server-trimmed to FIELD_ENDPOINTS_PER_NODE) columns array while the
        // scene graph supplies the true total via lineageMapChildrenCount.
        const truncatedNode = {
          ...mockBasicNode,
          columns: Array.from({ length: 10 }, (_, i) => ({
            name: `col${i + 1}`,
            dataType: DataType.Varchar,
            fullyQualifiedName: `col${i + 1}`,
          })),
          lineageMapChildrenCount: 30,
        } satisfies LineageNodeType;

        render(
          <LineageNodeLabelV1
            isChildrenListExpanded={false}
            node={truncatedNode}
          />
        );

        expect(
          screen.getByTestId('children-info-dropdown-btn')
        ).toHaveTextContent('30 Columns');
      });

      it('should fall back to the local count when lineageMapChildrenCount is undefined', () => {
        // Non-scene (regular lineage) nodes never set lineageMapChildrenCount,
        // so the local columns.length must drive the footer.
        const localOnlyNode = {
          ...mockBasicNode,
          lineageMapChildrenCount: undefined,
        } satisfies LineageNodeType;

        render(
          <LineageNodeLabelV1
            isChildrenListExpanded={false}
            node={localOnlyNode}
          />
        );

        expect(
          screen.getByTestId('children-info-dropdown-btn')
        ).toHaveTextContent('3 Columns');
      });

      it('should show the scene count when the local field list is empty (Asset band)', () => {
        // On the scene's Asset band the backend strips the field list entirely,
        // so the local count is 0 while lineageMapChildrenCount holds the total.
        const assetBandNode = {
          ...mockBasicNode,
          columns: [],
          lineageMapChildrenCount: 12,
        } satisfies LineageNodeType;

        render(
          <LineageNodeLabelV1
            isChildrenListExpanded={false}
            node={assetBandNode}
          />
        );

        expect(
          screen.getByTestId('children-info-dropdown-btn')
        ).toHaveTextContent('12 Columns');
      });

      it('should render no footer when both scene and local counts are zero', () => {
        const emptyNode = {
          ...mockBasicNode,
          columns: [],
          lineageMapChildrenCount: 0,
        } satisfies LineageNodeType;

        render(
          <LineageNodeLabelV1 isChildrenListExpanded={false} node={emptyNode} />
        );

        expect(
          screen.queryByTestId('children-info-dropdown-btn')
        ).not.toBeInTheDocument();
      });
    });

    it('should render entity type chip', () => {
      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={mockBasicNode}
        />
      );

      expect(screen.getByText('Table')).toBeInTheDocument();
      expect(screen.getByText('EntityIcon')).toBeInTheDocument();
    });

    it.each([
      TableType.View,
      TableType.SecureView,
      TableType.MaterializedView,
      TableType.SemanticView,
    ])('should render View for a table with type %s', (tableType) => {
      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={{ ...mockBasicNode, tableType }}
        />
      );

      expect(screen.getByText('View')).toBeInTheDocument();
      expect(screen.queryByText('Table')).not.toBeInTheDocument();
    });

    it('should label the entity type chip with its display name', () => {
      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={{ ...mockBasicNode, entityType: EntityType.API_ENDPOINT }}
        />
      );

      expect(screen.getByText('API Endpoint')).toBeInTheDocument();
      expect(screen.queryByText('Apiendpoint')).not.toBeInTheDocument();
    });

    it('should toggle columns list when dropdown button is clicked', () => {
      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={mockBasicNode}
          toggleColumnsList={mockToggleColumnsList}
        />
      );

      const dropdownButton = screen.getByTestId('children-info-dropdown-btn');
      fireEvent.click(dropdownButton);

      expect(mockToggleColumnsList).toHaveBeenCalledTimes(1);
    });

    it('should apply expanded class when columns are expanded', () => {
      render(
        <LineageNodeLabelV1
          isChildrenListExpanded
          node={mockBasicNode}
          toggleColumnsList={mockToggleColumnsList}
        />
      );

      const dropdownButton = screen.getByTestId('children-info-dropdown-btn');

      expect(dropdownButton).toHaveClass('expanded');
    });

    it('should apply collapsed class when columns are not expanded', () => {
      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={mockBasicNode}
          toggleColumnsList={mockToggleColumnsList}
        />
      );

      const dropdownButton = screen.getByTestId('children-info-dropdown-btn');

      expect(dropdownButton).toHaveClass('collapsed');
    });

    it('should render filter button', () => {
      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          isOnlyShowColumnsWithLineageFilterActive={false}
          node={mockBasicNode}
          toggleOnlyShowColumnsWithLineageFilterActive={
            mockToggleOnlyShowColumnsWithLineageFilterActive
          }
        />
      );

      expect(screen.getByTestId('lineage-filter-button')).toBeInTheDocument();
    });

    it('should apply active class to filter button when filter is active', () => {
      render(
        <LineageNodeLabelV1
          isOnlyShowColumnsWithLineageFilterActive
          isChildrenListExpanded={false}
          node={mockBasicNode}
          toggleOnlyShowColumnsWithLineageFilterActive={
            mockToggleOnlyShowColumnsWithLineageFilterActive
          }
        />
      );

      const filterButton = screen.getByTestId('lineage-filter-button');

      expect(filterButton).toHaveClass('active');
    });

    it('should not apply active class when filter is inactive', () => {
      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          isOnlyShowColumnsWithLineageFilterActive={false}
          node={mockBasicNode}
          toggleOnlyShowColumnsWithLineageFilterActive={
            mockToggleOnlyShowColumnsWithLineageFilterActive
          }
        />
      );

      const filterButton = screen.getByTestId('lineage-filter-button');

      expect(filterButton).not.toHaveClass('active');
    });

    it('should toggle filter when filter button is clicked', () => {
      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          isOnlyShowColumnsWithLineageFilterActive={false}
          node={mockBasicNode}
          toggleOnlyShowColumnsWithLineageFilterActive={
            mockToggleOnlyShowColumnsWithLineageFilterActive
          }
        />
      );

      const filterButton = screen.getByTestId('lineage-filter-button');
      fireEvent.click(filterButton);

      expect(
        mockToggleOnlyShowColumnsWithLineageFilterActive
      ).toHaveBeenCalledTimes(1);
    });

    it('should expose the filter button tooltip as an accessible label', () => {
      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          isOnlyShowColumnsWithLineageFilterActive={false}
          node={mockBasicNode}
          toggleOnlyShowColumnsWithLineageFilterActive={
            mockToggleOnlyShowColumnsWithLineageFilterActive
          }
        />
      );

      const filterButton = screen.getByTestId('lineage-filter-button');

      expect(filterButton).toHaveAttribute(
        'aria-label',
        'Only show columns with Lineage'
      );
    });

    it('should stop event propagation when dropdown button is clicked', () => {
      const stopPropagation = jest.fn();

      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={mockBasicNode}
          toggleColumnsList={mockToggleColumnsList}
        />
      );

      const dropdownButton = screen.getByTestId('children-info-dropdown-btn');
      const event = new MouseEvent('click', { bubbles: true });
      event.stopPropagation = stopPropagation;

      fireEvent(dropdownButton, event);

      expect(stopPropagation).toHaveBeenCalled();
    });

    it('should stop event propagation when filter button is clicked', () => {
      const stopPropagation = jest.fn();

      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          isOnlyShowColumnsWithLineageFilterActive={false}
          node={mockBasicNode}
          toggleOnlyShowColumnsWithLineageFilterActive={
            mockToggleOnlyShowColumnsWithLineageFilterActive
          }
        />
      );

      const filterButton = screen.getByTestId('lineage-filter-button');
      const event = new MouseEvent('click', { bubbles: true });
      event.stopPropagation = stopPropagation;

      fireEvent(filterButton, event);

      expect(stopPropagation).toHaveBeenCalled();
    });
  });

  describe('TestSuiteSummaryContainer Component', () => {
    it('should not render test summary when DQ is disabled', () => {
      (useLineageStore as unknown as jest.Mock).mockReturnValue({
        ...defaultLineageStore,
        isDQEnabled: false,
      });

      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={mockNodeWithTestSuite}
        />
      );

      expect(screen.queryByTestId('test-passed')).not.toBeInTheDocument();
    });

    it('should render test summary when DQ is enabled and node has test suite', async () => {
      (useLineageStore as unknown as jest.Mock).mockReturnValue({
        ...defaultLineageStore,
        isDQEnabled: true,
      });

      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={mockNodeWithTestSuite}
        />
      );

      await waitFor(() => {
        expect(screen.getByTestId('test-passed')).toBeInTheDocument();
      });

      expect(getTestCaseExecutionSummary).toHaveBeenCalledWith('test-suite-id');
    });

    it('should not render test summary when node has no test suite', () => {
      (useLineageStore as unknown as jest.Mock).mockReturnValue({
        ...defaultLineageStore,
        isDQEnabled: true,
      });

      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={mockBasicNode}
        />
      );

      expect(screen.queryByTestId('test-passed')).not.toBeInTheDocument();
    });

    it('should handle test suite API error gracefully', async () => {
      (useLineageStore as unknown as jest.Mock).mockReturnValue({
        ...defaultLineageStore,
        isDQEnabled: true,
      });
      (getTestCaseExecutionSummary as jest.Mock).mockRejectedValueOnce(
        new Error('API Error')
      );

      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={mockNodeWithTestSuite}
        />
      );

      await waitFor(() => {
        expect(getTestCaseExecutionSummary).toHaveBeenCalled();
      });
    });

    it('should not fetch test summary if already fetched', async () => {
      (useLineageStore as unknown as jest.Mock).mockReturnValue({
        ...defaultLineageStore,
        isDQEnabled: true,
      });

      const { rerender } = render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={mockNodeWithTestSuite}
        />
      );

      await waitFor(() => {
        expect(getTestCaseExecutionSummary).toHaveBeenCalledTimes(1);
      });

      rerender(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={mockNodeWithTestSuite}
        />
      );

      expect(getTestCaseExecutionSummary).toHaveBeenCalledTimes(1);
    });
  });

  describe('Edge Cases', () => {
    it('should handle node without fullyQualifiedName', () => {
      const nodeWithoutFqn = {
        ...mockBasicNode,
        fullyQualifiedName: '',
      };

      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={nodeWithoutFqn}
        />
      );

      expect(
        screen.getByTestId('entity-header-display-name')
      ).toBeInTheDocument();
    });

    it('should handle node without name', () => {
      const nodeWithoutName = {
        ...mockBasicNode,
        name: '',
      };

      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={nodeWithoutName}
        />
      );

      expect(
        screen.getByTestId('entity-header-display-name')
      ).toBeInTheDocument();
    });

    it('should handle callbacks being undefined', () => {
      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={mockBasicNode}
        />
      );

      const dropdownButton = screen.getByTestId('children-info-dropdown-btn');
      fireEvent.click(dropdownButton);

      expect(mockToggleColumnsList).not.toHaveBeenCalled();
    });

    it('should handle filter toggle callback being undefined', () => {
      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          isOnlyShowColumnsWithLineageFilterActive={false}
          node={mockBasicNode}
        />
      );

      const filterButton = screen.getByTestId('lineage-filter-button');
      fireEvent.click(filterButton);

      expect(
        mockToggleOnlyShowColumnsWithLineageFilterActive
      ).not.toHaveBeenCalled();
    });

    it('should handle node with single column', () => {
      const nodeWithOneColumn = {
        ...mockBasicNode,
        columns: [
          {
            name: 'col1',
            dataType: DataType.Varchar,
            fullyQualifiedName: 'col1',
          },
        ],
      };

      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={nodeWithOneColumn}
        />
      );

      expect(screen.getByText('1 Column')).toBeInTheDocument();
    });

    it('should handle node with multiple entity types', () => {
      const pipelineNode = {
        ...mockBasicNode,
        entityType: EntityType.PIPELINE,
        type: EntityType.PIPELINE,
        tasks: [{ name: 'task1' }, { name: 'task2' }],
        columns: [],
      };

      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={pipelineNode}
        />
      );

      expect(screen.getByText('2 Tasks')).toBeInTheDocument();
    });

    it('should handle very long breadcrumb names', () => {
      const nodeWithLongFqn = {
        ...mockBasicNode,
        fullyQualifiedName:
          'very_long_service_name.very_long_database_name.very_long_schema_name.very_long_table_name',
      };

      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          node={nodeWithLongFqn}
        />
      );

      expect(screen.getByText('very_long_service_name')).toBeInTheDocument();
      expect(screen.getByText('very_long_database_name')).toBeInTheDocument();
      expect(screen.getByText('very_long_schema_name')).toBeInTheDocument();
    });
  });

  describe('Integration Tests', () => {
    it('should render complete component with all features enabled', async () => {
      (useLineageStore as unknown as jest.Mock).mockReturnValue({
        isDQEnabled: true,
      });

      render(
        <LineageNodeLabelV1
          isChildrenListExpanded
          isOnlyShowColumnsWithLineageFilterActive
          node={mockNodeWithTestSuite}
          toggleColumnsList={mockToggleColumnsList}
          toggleOnlyShowColumnsWithLineageFilterActive={
            mockToggleOnlyShowColumnsWithLineageFilterActive
          }
        />
      );

      expect(
        screen.getByTestId('entity-header-display-name')
      ).toBeInTheDocument();
      expect(screen.getByTestId('lineage-breadcrumbs')).toBeInTheDocument();
      expect(
        screen.getByTestId('children-info-dropdown-btn')
      ).toBeInTheDocument();
      expect(screen.getByTestId('lineage-filter-button')).toBeInTheDocument();

      await waitFor(() => {
        expect(screen.getByTestId('test-passed')).toBeInTheDocument();
      });
    });

    it('should work correctly with all props set to false/undefined', () => {
      render(
        <LineageNodeLabelV1
          isChildrenListExpanded={false}
          isOnlyShowColumnsWithLineageFilterActive={false}
          node={mockBasicNode}
        />
      );

      expect(
        screen.getByTestId('entity-header-display-name')
      ).toBeInTheDocument();
      expect(screen.getByTestId('lineage-filter-button')).not.toHaveClass(
        'active'
      );
      expect(screen.getByTestId('children-info-dropdown-btn')).toHaveClass(
        'collapsed'
      );
    });
  });
});
