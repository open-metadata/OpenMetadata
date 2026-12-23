/*
 *  Copyright 2025 Collate.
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
import { createInstance } from 'i18next';
import { useTranslation } from 'react-i18next';
import {
  DataContract,
  MaxLatencyUnit,
  RefreshFrequencyUnit,
  RetentionUnit,
} from '../../../generated/entity/data/dataContract';
import {
  DataContractResult,
  RefreshedAtSource,
} from '../../../generated/entity/datacontract/dataContractResult';
import germanTranslations from '../../../locale/languages/de-de.json';
import englishTranslations from '../../../locale/languages/en-us.json';
import { MOCK_DATA_CONTRACT } from '../../../mocks/DataContract.mock';
import { mockTableData } from '../../../mocks/TableVersion.mock';
import ContractSLA from './ContractSLA.component';

// LocalUtil and LocalUtilClassBase import each other; mocking the latter keeps
// requireActual below from reading LocalUtil's exports mid-initialization.
jest.mock('@openmetadata/ui-core-components/icons', () => ({
  ...jest.requireActual('@openmetadata/ui-core-components/icons'),
  TotalOccurrences: ({ className }: { className?: string }) => (
    <svg className={className} data-testid="check-icon" />
  ),
}));

jest.mock('../../../utils/i18next/LocalUtilClassBase');

jest.mock('../../../utils/i18next/LocalUtil', () => ({
  ...jest.requireActual('../../../utils/i18next/LocalUtil'),
  Transi18next: ({
    i18nKey,
    values,
  }: {
    i18nKey: string;
    values: Record<string, string>;
  }) => (
    <span>
      {i18nKey} - {values?.label}: {values?.data}
    </span>
  ),
  __esModule: true,
  default: {
    t: jest.fn().mockImplementation((key) => key),
  },
  t: jest.fn().mockImplementation((key) => key),
}));

// Every SVG import maps to one mocked module, so this mock stands in for all icons.

jest.mock('../../Customization/GenericProvider/GenericContext', () => ({
  ...jest.requireActual('../../Customization/GenericProvider/GenericContext'),
  useGenericContext: jest.fn().mockImplementation(() => ({
    data: mockTableData,
  })),
}));

describe('ContractSLA Component', () => {
  it('should render null when contract.sla is empty', () => {
    const contract: DataContract = {
      fullyQualifiedName: 'test.contract',
      name: 'Test Contract',
      sla: {},
    } as DataContract;

    const { container } = render(<ContractSLA contract={contract} />);

    expect(container.firstChild).toBeNull();
  });

  it('should render null when contract.sla is undefined', () => {
    const contract: DataContract = {
      fullyQualifiedName: 'test.contract',
      name: 'Test Contract',
    } as DataContract;

    const { container } = render(<ContractSLA contract={contract} />);

    expect(container.firstChild).toBeNull();
  });

  it('should render SLA card with refresh frequency', () => {
    const contract: DataContract = {
      fullyQualifiedName: 'test.contract',
      name: 'Test Contract',
      id: MOCK_DATA_CONTRACT.id,
      entity: MOCK_DATA_CONTRACT.entity,
      sla: {
        refreshFrequency: {
          interval: 24,
          unit: RefreshFrequencyUnit.Hour,
        },
      },
    } as DataContract;

    render(<ContractSLA contract={contract} />);

    expect(screen.getByTestId('contract-sla-card')).toBeInTheDocument();
    expect(
      screen.getByText('label.service-level-agreement')
    ).toBeInTheDocument();
    expect(
      screen.getByText(
        'message.freshness-sla-description - label.freshness: 24 hour'
      )
    ).toBeInTheDocument();
    expect(screen.getByTestId('check-icon')).toBeInTheDocument();
  });

  it.each([
    [1, '1 Minute'],
    [15, '15 Minuten'],
    [1000, '1.000 Minuten'],
  ])('renders localized minute intervals of %s', async (interval, expected) => {
    const i18n = createInstance();
    await i18n.init({
      lng: 'de-DE',
      resources: { 'de-DE': { translation: germanTranslations } },
    });
    jest.mocked(useTranslation).mockReturnValueOnce({
      ...useTranslation(),
      i18n,
      t: i18n.t,
    });
    render(
      <ContractSLA
        contract={{
          ...MOCK_DATA_CONTRACT,
          sla: {
            refreshFrequency: { interval, unit: RefreshFrequencyUnit.Minute },
          },
        }}
      />
    );

    expect(
      screen.getByText(
        `message.freshness-sla-description - ${i18n.t(
          'label.freshness'
        )}: ${expected}`
      )
    ).toBeInTheDocument();
  });

  it('should render SLA card with availability time', () => {
    const contract: DataContract = {
      fullyQualifiedName: 'test.contract',
      name: 'Test Contract',
      sla: {
        availabilityTime: '09:00 UTC',
      },
    } as DataContract;

    render(<ContractSLA contract={contract} />);

    expect(screen.getByTestId('contract-sla-card')).toBeInTheDocument();
    expect(
      screen.getByText(
        'message.completeness-sla-description - label.completeness: 09:00 UTC'
      )
    ).toBeInTheDocument();
  });

  it('should render SLA card with max latency', () => {
    const contract: DataContract = {
      fullyQualifiedName: 'test.contract',
      name: 'Test Contract',
      id: MOCK_DATA_CONTRACT.id,
      entity: MOCK_DATA_CONTRACT.entity,
      sla: {
        maxLatency: {
          value: 5,
          unit: MaxLatencyUnit.Minute,
        },
      },
    } as DataContract;

    render(<ContractSLA contract={contract} />);

    expect(screen.getByTestId('contract-sla-card')).toBeInTheDocument();
    expect(
      screen.getByText(
        'message.latency-sla-description - label.latency: 5 minute'
      )
    ).toBeInTheDocument();
  });

  it('should render SLA card with retention', () => {
    const contract: DataContract = {
      fullyQualifiedName: 'test.contract',
      name: 'Test Contract',
      id: MOCK_DATA_CONTRACT.id,
      entity: MOCK_DATA_CONTRACT.entity,
      sla: {
        retention: {
          period: 30,
          unit: RetentionUnit.Day,
        },
      },
    } as DataContract;

    render(<ContractSLA contract={contract} />);

    expect(screen.getByTestId('contract-sla-card')).toBeInTheDocument();
    expect(
      screen.getByText(
        'message.retention-sla-description - label.retention: 30 day'
      )
    ).toBeInTheDocument();
  });

  it('should render all SLA items when all properties are present', () => {
    const contract: DataContract = {
      fullyQualifiedName: 'test.contract',
      name: 'Test Contract',
      id: MOCK_DATA_CONTRACT.id,
      entity: MOCK_DATA_CONTRACT.entity,
      sla: {
        refreshFrequency: {
          interval: 24,
          unit: RefreshFrequencyUnit.Hour,
        },
        availabilityTime: '09:00 UTC',
        maxLatency: {
          value: 5,
          unit: MaxLatencyUnit.Minute,
        },
        retention: {
          period: 30,
          unit: RetentionUnit.Day,
        },
      },
    } as DataContract;

    render(<ContractSLA contract={contract} />);

    expect(screen.getByTestId('contract-sla-card')).toBeInTheDocument();

    // Check all SLA items are rendered
    expect(
      screen.getByText(
        'message.freshness-sla-description - label.freshness: 24 hour'
      )
    ).toBeInTheDocument();
    expect(
      screen.getByText(
        'message.completeness-sla-description - label.completeness: 09:00 UTC'
      )
    ).toBeInTheDocument();
    expect(
      screen.getByText(
        'message.latency-sla-description - label.latency: 5 minute'
      )
    ).toBeInTheDocument();
    expect(
      screen.getByText(
        'message.retention-sla-description - label.retention: 30 day'
      )
    ).toBeInTheDocument();

    // Check that all check icons are rendered
    const checkIcons = screen.getAllByTestId('check-icon');

    expect(checkIcons).toHaveLength(4);
  });

  it('should render only provided SLA items', () => {
    const contract: DataContract = {
      fullyQualifiedName: 'test.contract',
      name: 'Test Contract',
      id: MOCK_DATA_CONTRACT.id,
      entity: MOCK_DATA_CONTRACT.entity,
      sla: {
        refreshFrequency: {
          interval: 12,
          unit: RefreshFrequencyUnit.Hour,
        },
        retention: {
          period: 7,
          unit: RetentionUnit.Day,
        },
      },
    } as DataContract;

    render(<ContractSLA contract={contract} />);

    expect(screen.getByTestId('contract-sla-card')).toBeInTheDocument();

    // Check only provided items are rendered
    expect(
      screen.getByText(
        'message.freshness-sla-description - label.freshness: 12 hour'
      )
    ).toBeInTheDocument();
    expect(
      screen.getByText(
        'message.retention-sla-description - label.retention: 7 day'
      )
    ).toBeInTheDocument();

    // Check that availability and latency are not rendered
    expect(
      screen.queryByText(/message.completeness-sla-description/)
    ).not.toBeInTheDocument();
    expect(
      screen.queryByText(/message.latency-sla-description/)
    ).not.toBeInTheDocument();

    // Check correct number of check icons
    const checkIcons = screen.getAllByTestId('check-icon');

    expect(checkIcons).toHaveLength(2);
  });

  it('should handle uppercase units and convert them to lowercase', () => {
    const contract: DataContract = {
      fullyQualifiedName: 'test.contract',
      name: 'Test Contract',
      id: MOCK_DATA_CONTRACT.id,
      entity: MOCK_DATA_CONTRACT.entity,
      sla: {
        refreshFrequency: {
          interval: 1,
          unit: RefreshFrequencyUnit.Day,
        },
        maxLatency: {
          value: 10,
          unit: MaxLatencyUnit.Minute,
        },
      },
    } as DataContract;

    render(<ContractSLA contract={contract} />);

    expect(
      screen.getByText(
        'message.freshness-sla-description - label.freshness: 1 day'
      )
    ).toBeInTheDocument();
    expect(
      screen.getByText(
        'message.latency-sla-description - label.latency: 10 minute'
      )
    ).toBeInTheDocument();
  });

  it('should have correct CSS classes applied', () => {
    const contract: DataContract = {
      fullyQualifiedName: 'test.contract',
      name: 'Test Contract',
      id: MOCK_DATA_CONTRACT.id,
      entity: MOCK_DATA_CONTRACT.entity,
      sla: {
        refreshFrequency: {
          interval: 24,
          unit: RefreshFrequencyUnit.Hour,
        },
      },
    } as DataContract;

    const { container } = render(<ContractSLA contract={contract} />);

    expect(container.querySelector('.contract-card-items')).toBeInTheDocument();
    expect(
      container.querySelector('.contract-card-header-container')
    ).toBeInTheDocument();
    expect(
      container.querySelector('.contract-card-header')
    ).toBeInTheDocument();
    expect(
      container.querySelector('.contract-dash-separator')
    ).toBeInTheDocument();
    expect(container.querySelector('.sla-item-container')).toBeInTheDocument();
    expect(container.querySelector('.sla-item')).toBeInTheDocument();
    expect(container.querySelector('.sla-icon')).toBeInTheDocument();
    expect(container.querySelector('.sla-description')).toBeInTheDocument();
  });

  it('should render SLA items in the correct order', () => {
    const contract: DataContract = {
      fullyQualifiedName: 'test.contract',
      name: 'Test Contract',
      id: MOCK_DATA_CONTRACT.id,
      entity: MOCK_DATA_CONTRACT.entity,
      sla: {
        retention: {
          period: 30,
          unit: RetentionUnit.Day,
        },
        maxLatency: {
          value: 5,
          unit: MaxLatencyUnit.Minute,
        },
        availabilityTime: '09:00 UTC',
        refreshFrequency: {
          interval: 24,
          unit: RefreshFrequencyUnit.Hour,
        },
      },
    } as DataContract;

    const { container } = render(<ContractSLA contract={contract} />);

    const slaDescriptions = container.querySelectorAll('.sla-description');

    // Order should be: refreshFrequency, availabilityTime, maxLatency, retention
    expect(slaDescriptions[0]).toHaveTextContent(
      'message.freshness-sla-description'
    );
    expect(slaDescriptions[1]).toHaveTextContent(
      'message.completeness-sla-description'
    );
    expect(slaDescriptions[2]).toHaveTextContent(
      'message.latency-sla-description'
    );
    expect(slaDescriptions[3]).toHaveTextContent(
      'message.retention-sla-description'
    );
  });

  describe('compared with a previous version', () => {
    const getEnglishI18n = async () => {
      const i18n = createInstance();
      await i18n.init({
        lng: 'en-US',
        resources: { 'en-US': { translation: englishTranslations } },
      });

      return i18n;
    };

    it('marks a changed value inside its emphasis and keeps the label bold', async () => {
      const i18n = await getEnglishI18n();
      jest
        .mocked(useTranslation)
        .mockReturnValueOnce({ ...useTranslation(), i18n, t: i18n.t });
      render(
        <ContractSLA
          contract={{
            ...MOCK_DATA_CONTRACT,
            sla: { availabilityTime: '08:00' },
          }}
          previousSla={{ availabilityTime: '09:00' }}
        />
      );

      const added = screen.getByTestId('diff-added');

      expect(added).toHaveTextContent('08:00');
      expect(added.closest('.tw\\:font-bold')).not.toBeNull();
      expect(screen.getByTestId('diff-removed')).toHaveTextContent('09:00');
      expect(screen.getByText('Completeness')).toHaveClass('tw:font-bold');
    });

    it('strikes through an SLA line the new version removed', async () => {
      const i18n = await getEnglishI18n();
      jest
        .mocked(useTranslation)
        .mockReturnValueOnce({ ...useTranslation(), i18n, t: i18n.t });
      render(
        <ContractSLA
          contract={{
            ...MOCK_DATA_CONTRACT,
            sla: { availabilityTime: '08:00' },
          }}
          previousSla={{
            availabilityTime: '08:00',
            maxLatency: { value: 4, unit: MaxLatencyUnit.Hour },
          }}
        />
      );

      const removed = screen.getByTestId('diff-removed');

      expect(removed).toHaveClass('tw:line-through');
      expect(removed).toHaveTextContent(
        'Latency: Query response must be under 4 hour'
      );
      expect(screen.queryByTestId('diff-added')).not.toBeInTheDocument();
    });
  });

  describe('Edge Cases', () => {
    it('should handle zero values correctly', () => {
      const contract: DataContract = {
        fullyQualifiedName: 'test.contract',
        name: 'Test Contract',
        id: MOCK_DATA_CONTRACT.id,
        entity: MOCK_DATA_CONTRACT.entity,
        sla: {
          refreshFrequency: {
            interval: 0,
            unit: RefreshFrequencyUnit.Hour,
          },
          maxLatency: {
            value: 0,
            unit: MaxLatencyUnit.Minute,
          },
        },
      } as DataContract;

      render(<ContractSLA contract={contract} />);

      expect(
        screen.getByText(
          'message.freshness-sla-description - label.freshness: 0 hour'
        )
      ).toBeInTheDocument();
      expect(
        screen.getByText(
          'message.latency-sla-description - label.latency: 0 minute'
        )
      ).toBeInTheDocument();
    });

    it('should handle empty string for availabilityTime', () => {
      const contract: DataContract = {
        fullyQualifiedName: 'test.contract',
        name: 'Test Contract',
        sla: {
          availabilityTime: '',
        },
      } as DataContract;

      const { container } = render(<ContractSLA contract={contract} />);

      // Should not render anything as availabilityTime is empty
      expect(container.firstChild).toBeNull();
    });

    it('should handle partial SLA objects with undefined properties', () => {
      const contract: DataContract = {
        fullyQualifiedName: 'test.contract',
        name: 'Test Contract',
        sla: {
          refreshFrequency: undefined,
          availabilityTime: '09:00 UTC',
          maxLatency: undefined,
          retention: undefined,
        },
      } as DataContract;

      render(<ContractSLA contract={contract} />);

      // Only availabilityTime should be rendered
      expect(screen.getByTestId('contract-sla-card')).toBeInTheDocument();
      expect(
        screen.getByText(
          'message.completeness-sla-description - label.completeness: 09:00 UTC'
        )
      ).toBeInTheDocument();

      // Check only one check icon is rendered
      const checkIcons = screen.getAllByTestId('check-icon');

      expect(checkIcons).toHaveLength(1);
    });
  });
});

describe('ContractSLA with the latest validation', () => {
  const contract = {
    fullyQualifiedName: 'test.contract',
    name: 'Test Contract',
    sla: {
      refreshFrequency: { interval: 1, unit: RefreshFrequencyUnit.Day },
      maxLatency: { value: 4, unit: MaxLatencyUnit.Hour },
      availabilityTime: '09:00',
      retention: { period: 30, unit: RetentionUnit.Day },
    },
  } as DataContract;

  it('marks each checked requirement met, missed or not evaluated', () => {
    render(
      <ContractSLA
        contract={contract}
        contractStatus="Failed"
        latestContractResults={
          {
            slaValidation: {
              refreshFrequencyMet: true,
              availabilityMet: false,
            },
          } as DataContractResult
        }
      />
    );

    expect(
      screen.getByTestId('sla-refresh_frequency-passed')
    ).toBeInTheDocument();
    expect(
      screen.getByTestId('sla-time_availability-failed')
    ).toBeInTheDocument();
    expect(
      screen.getByTestId('sla-max_latency-not-evaluated')
    ).toBeInTheDocument();
    expect(
      screen.getByTestId('contract-status-card-item-sla-status')
    ).toHaveTextContent('Failed');
  });

  it('shows when the data was last refreshed and what was not evaluated', () => {
    render(
      <ContractSLA
        contract={contract}
        latestContractResults={
          {
            slaValidation: {
              refreshFrequencyMet: true,
              lastRefreshedAt: 1758801600000,
              refreshedAtSource: RefreshedAtSource.SystemProfile,
              message:
                'Latency is not evaluated: it needs a profile of the SLA column.',
            },
          } as DataContractResult
        }
      />
    );

    expect(screen.getByTestId('sla-last-refreshed')).toBeInTheDocument();
    expect(screen.getByTestId('sla-validation-message')).toHaveTextContent(
      'Latency is not evaluated: it needs a profile of the SLA column.'
    );
  });

  it('shows no outcome before the contract has been validated', () => {
    render(<ContractSLA contract={contract} />);

    expect(
      screen.queryByTestId('sla-validation-result')
    ).not.toBeInTheDocument();
    expect(
      screen.queryByTestId('sla-refresh_frequency-passed')
    ).not.toBeInTheDocument();
  });
});
