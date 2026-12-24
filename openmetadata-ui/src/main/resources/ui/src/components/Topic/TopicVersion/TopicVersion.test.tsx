/*
 *  Copyright 2023 Collate.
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

import { act, fireEvent, screen } from '@testing-library/react';
import { useParams } from 'react-router-dom';
import { EntityTabs } from '../../../enums/entity.enum';
import { ENTITY_PERMISSIONS } from '../../../mocks/Permissions.mock';
import { topicVersionMockProps } from '../../../mocks/TopicVersion.mock';
import { renderWithQueryClient } from '../../../test/unit/test-utils';
import TopicVersion from './TopicVersion.component';

// Chip styles are looked up through React Query; these tests do not cover
// chip styling and render without a QueryClientProvider.
jest.mock('../../../hooks/governance/domain/useDomainStyles', () => ({
  useDomainStyles: jest.fn().mockReturnValue(new Map()),
}));

const mockPush = jest.fn();

jest.mock(
  '../../DataAssets/DataAssetsVersionHeader/DataAssetsVersionHeader',
  () => jest.fn().mockImplementation(() => <div>DataAssetsVersionHeader</div>)
);

jest.mock('../../common/TabsLabel/TabsLabel.component', () =>
  jest.fn().mockImplementation(({ name }) => <div>{name}</div>)
);

jest.mock('../../Tag/TagsContainerV2/TagsContainerV2', () =>
  jest.fn().mockImplementation(() => <div>TagsContainerV2</div>)
);

jest.mock('../../common/CustomPropertyTable/CustomPropertyTable', () => ({
  CustomPropertyTable: jest
    .fn()
    .mockImplementation(() => <div>CustomPropertyTable</div>),
}));

jest.mock('../../common/EntityDescription/Description', () =>
  jest.fn().mockImplementation(() => <div>Description</div>)
);

jest.mock('../../Entity/EntityVersionTimeLine/EntityVersionTimeLine', () =>
  jest.fn().mockImplementation(() => <div>EntityVersionTimeLine</div>)
);

jest.mock('../../Topic/TopicSchema/TopicSchema', () =>
  jest.fn().mockImplementation(() => <div>TopicSchema</div>)
);

jest.mock('../../common/Loader/Loader', () =>
  jest.fn().mockImplementation(() => <div>Loader</div>)
);

jest.mock('react-router-dom', () => ({
  useParams: jest.fn().mockReturnValue({
    tab: 'topics',
  }),
  useNavigate: jest.fn().mockImplementation(() => mockPush),
  useLocation: jest.fn().mockImplementation(() => ({ pathname: 'mockPath' })),
}));

jest.mock(
  '../../../context/RuleEnforcementProvider/RuleEnforcementProvider',
  () => ({
    useRuleEnforcementProvider: jest.fn().mockImplementation(() => ({
      fetchRulesForEntity: jest.fn(),
      getRulesForEntity: jest.fn(),
      getEntityRuleValidation: jest.fn(),
    })),
  })
);

afterEach(() => {
  (useParams as jest.Mock).mockReturnValue({ tab: 'topics' });
});

describe('TopicVersion tests', () => {
  it('Should render component properly if not loading', async () => {
    await act(async () => {
      renderWithQueryClient(<TopicVersion {...topicVersionMockProps} />);
    });

    const dataAssetsVersionHeader = screen.getByText('DataAssetsVersionHeader');
    const description = screen.getByText('Description');
    const schemaTabLabel = screen.getByText('label.schema');
    const customPropertyTabLabel = screen.getByText(
      'label.custom-property-plural'
    );
    const entityVersionTimeLine = screen.getByText('EntityVersionTimeLine');
    const topicSchema = screen.getByText('TopicSchema');

    expect(dataAssetsVersionHeader).toBeInTheDocument();
    expect(description).toBeInTheDocument();
    expect(schemaTabLabel).toBeInTheDocument();
    expect(customPropertyTabLabel).toBeInTheDocument();
    expect(entityVersionTimeLine).toBeInTheDocument();
    expect(topicSchema).toBeInTheDocument();
  });

  it('Should display Loader if isVersionLoading is true', async () => {
    await act(async () => {
      renderWithQueryClient(
        <TopicVersion {...topicVersionMockProps} isVersionLoading />
      );
    });

    const loader = screen.getByText('Loader');
    const entityVersionTimeLine = screen.getByText('EntityVersionTimeLine');
    const dataAssetsVersionHeader = screen.queryByText(
      'DataAssetsVersionHeader'
    );
    const schemaTabLabel = screen.queryByText('label.schema');
    const customPropertyTabLabel = screen.queryByText(
      'label.custom-property-plural'
    );
    const topicSchema = screen.queryByText('TopicSchema');

    expect(loader).toBeInTheDocument();
    expect(entityVersionTimeLine).toBeInTheDocument();
    expect(dataAssetsVersionHeader).toBeNull();
    expect(schemaTabLabel).toBeNull();
    expect(customPropertyTabLabel).toBeNull();
    expect(topicSchema).toBeNull();
  });

  it('Should update url on click of tab', async () => {
    renderWithQueryClient(
      <TopicVersion
        {...topicVersionMockProps}
        entityPermissions={ENTITY_PERMISSIONS}
      />
    );

    const customPropertyTabLabel = screen.getByText(
      'label.custom-property-plural'
    );

    expect(customPropertyTabLabel).toBeInTheDocument();

    fireEvent.click(customPropertyTabLabel);

    expect(mockPush).toHaveBeenCalledWith(
      '/topic/sample_kafka.sales/versions/0.3/custom_properties'
    );
  });

  it('Should follow the tab route param when it changes without a remount', () => {
    (useParams as jest.Mock).mockReturnValue({
      tab: EntityTabs.CUSTOM_PROPERTIES,
    });
    const { rerender } = renderWithQueryClient(
      <TopicVersion {...topicVersionMockProps} />
    );

    expect(
      screen.getByRole('tab', { name: 'label.custom-property-plural' })
    ).toHaveAttribute('aria-selected', 'true');

    (useParams as jest.Mock).mockReturnValue({ tab: 'topics' });
    rerender(<TopicVersion {...topicVersionMockProps} />);

    expect(screen.getByRole('tab', { name: 'label.schema' })).toHaveAttribute(
      'aria-selected',
      'true'
    );
    expect(screen.getByText('TopicSchema')).toBeInTheDocument();
    expect(screen.queryByText('CustomPropertyTable')).not.toBeInTheDocument();
  });

  describe('ViewCustomFields Permission Tests', () => {
    beforeEach(() => {
      (useParams as jest.Mock).mockReturnValue({
        tab: EntityTabs.CUSTOM_PROPERTIES,
      });
    });

    const mockCustomPropertyTable = jest.requireMock(
      '../../common/CustomPropertyTable/CustomPropertyTable'
    ).CustomPropertyTable;

    beforeEach(() => {
      jest.clearAllMocks();
    });

    it('should pass hasPermission=true to CustomPropertyTable when ViewCustomFields is true', () => {
      renderWithQueryClient(
        <TopicVersion
          {...topicVersionMockProps}
          entityPermissions={{ ...ENTITY_PERMISSIONS, ViewCustomFields: true }}
        />
      );

      expect(mockCustomPropertyTable).toHaveBeenCalledWith(
        expect.objectContaining({
          hasPermission: true,
        }),
        expect.any(Object)
      );
    });

    it('should pass hasPermission=false to CustomPropertyTable when ViewCustomFields is false', () => {
      renderWithQueryClient(
        <TopicVersion
          {...topicVersionMockProps}
          entityPermissions={{
            ...ENTITY_PERMISSIONS,
            ViewCustomFields: false,
          }}
        />
      );

      expect(mockCustomPropertyTable).toHaveBeenCalledWith(
        expect.objectContaining({
          hasPermission: false,
        }),
        expect.any(Object)
      );
    });

    it('should render custom properties tab regardless of ViewCustomFields value', () => {
      renderWithQueryClient(
        <TopicVersion
          {...topicVersionMockProps}
          entityPermissions={{
            ...ENTITY_PERMISSIONS,
            ViewCustomFields: false,
          }}
        />
      );

      const customPropertyTabLabel = screen.getByText(
        'label.custom-property-plural'
      );

      expect(customPropertyTabLabel).toBeInTheDocument();
    });
  });
});
