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
} from '@testing-library/react';
import { useEffect } from 'react';
import { DataProduct } from '../../../generated/entity/domains/dataProduct';
import { EntityReference } from '../../../generated/entity/type';
import { DataProductDomainWidget } from './DataProductDomainWidget';

const mockOnUpdate = jest.fn().mockResolvedValue(undefined);
const mockPatchDataProduct = jest.fn();

let capturedOnUpdate:
  | ((d: EntityReference | EntityReference[]) => Promise<void> | void)
  | undefined;
let capturedDomainLabelProps: Record<string, unknown> | undefined;
let domainLabelMounts = 0;
const mockSearchQuery = jest
  .fn()
  .mockResolvedValue({ hits: { total: { value: 0 } } });

const mockDataProduct: DataProduct = {
  id: 'dp-1',
  name: 'dp_one',
  displayName: 'DP One',
  fullyQualifiedName: 'dp_one',
  description: 'test',
  version: 0.1,
  updatedAt: 1,
  updatedBy: 'tester',
  domains: [
    {
      id: 'dom-source',
      type: 'domain',
      name: 'source',
      fullyQualifiedName: 'source',
    },
  ],
};

jest.mock('../../../rest/dataProductAPI', () => ({
  patchDataProduct: (...args: unknown[]) => mockPatchDataProduct(...args),
}));

jest.mock('../../../rest/searchAPI', () => ({
  searchQuery: (...args: unknown[]) => mockSearchQuery(...args),
}));

jest.mock('../../Customization/GenericProvider/GenericContext', () => ({
  ...jest.requireActual('../../Customization/GenericProvider/GenericContext'),
  useGenericContext: () => ({
    data: mockDataProduct,
    onUpdate: mockOnUpdate,
  }),
}));

jest.mock('../../DataAssets/DomainLabelV2/DomainLabelV2', () => ({
  DomainLabelV2: jest.fn().mockImplementation((props) => {
    capturedOnUpdate = props.onUpdate;
    capturedDomainLabelProps = props;

    useEffect(() => {
      domainLabelMounts++;
    }, []);

    return <div data-testid="mock-domain-label" />;
  }),
}));

describe('DataProductDomainWidget', () => {
  beforeEach(() => {
    mockOnUpdate.mockClear();
    mockPatchDataProduct.mockClear();
    capturedOnUpdate = undefined;
    capturedDomainLabelProps = undefined;
    domainLabelMounts = 0;
  });

  it('renders DomainLabelV2 in single-domain mode so the heading reads "Domain"', async () => {
    render(<DataProductDomainWidget />);

    await waitFor(() => expect(capturedDomainLabelProps).toBeDefined());

    expect(capturedDomainLabelProps?.multiple).toBe(false);
    expect(capturedDomainLabelProps?.showDomainHeading).toBe(true);
  });

  it('delegates domain change to onUpdate without self-patching', async () => {
    render(<DataProductDomainWidget />);

    await waitFor(() => expect(capturedOnUpdate).toBeDefined());

    const newDomain: EntityReference = {
      id: 'dom-target',
      type: 'domain',
      name: 'target',
      fullyQualifiedName: 'target',
      displayName: 'Target',
      description: 'should be stripped',
      href: 'http://ignored',
      deleted: false,
      inherited: false,
    };

    await act(async () => {
      await capturedOnUpdate?.(newDomain);
    });

    expect(mockPatchDataProduct).not.toHaveBeenCalled();
    expect(mockOnUpdate).toHaveBeenCalledTimes(1);

    const payload = mockOnUpdate.mock.calls[0][0] as DataProduct;

    expect(payload.id).toBe(mockDataProduct.id);
    expect(payload.domains).toEqual([
      {
        id: 'dom-target',
        type: 'domain',
        name: 'target',
        fullyQualifiedName: 'target',
      },
    ]);
  });

  it('passes empty domains array when selection is cleared', async () => {
    render(<DataProductDomainWidget />);

    await waitFor(() => expect(capturedOnUpdate).toBeDefined());

    await act(async () => {
      await capturedOnUpdate?.([]);
    });

    expect(mockPatchDataProduct).not.toHaveBeenCalled();
    expect(mockOnUpdate).toHaveBeenCalledTimes(1);

    const payload = mockOnUpdate.mock.calls[0][0] as DataProduct;

    expect(payload.domains).toEqual([]);
  });

  it('rethrows errors from onUpdate so callers can prevent optimistic UI updates', async () => {
    const updateError = new Error('PATCH failed');
    mockOnUpdate.mockRejectedValueOnce(updateError);

    render(<DataProductDomainWidget />);

    await waitFor(() => expect(capturedOnUpdate).toBeDefined());

    const newDomain: EntityReference = {
      id: 'dom-target',
      type: 'domain',
      name: 'target',
      fullyQualifiedName: 'target',
    };

    await expect(
      act(async () => {
        await capturedOnUpdate?.(newDomain);
      })
    ).rejects.toThrow('PATCH failed');
  });

  const openMigrationConfirm = async () => {
    mockSearchQuery.mockResolvedValueOnce({ hits: { total: { value: 3 } } });

    render(<DataProductDomainWidget />);

    await waitFor(() => expect(mockSearchQuery).toHaveBeenCalled());
    await act(async () => {
      await Promise.resolve();
    });

    expect(domainLabelMounts).toBe(1);

    await act(async () => {
      await capturedOnUpdate?.({
        id: 'dom-target',
        type: 'domain',
        name: 'target',
        fullyQualifiedName: 'target',
      });
    });

    expect(
      await screen.findByTestId('domain-change-confirmation-modal')
    ).toBeInTheDocument();
  };

  it('discards the picked domain on cancel when assets would migrate', async () => {
    await openMigrationConfirm();

    fireEvent.click(screen.getByRole('button', { name: 'label.cancel' }));

    await waitFor(() => expect(domainLabelMounts).toBe(2));

    expect(mockOnUpdate).not.toHaveBeenCalled();
  });

  it('discards the picked domain when the confirmed update fails', async () => {
    mockOnUpdate.mockRejectedValueOnce(new Error('PATCH failed'));
    await openMigrationConfirm();

    fireEvent.click(screen.getByRole('button', { name: 'label.confirm' }));

    await waitFor(() => expect(domainLabelMounts).toBe(2));

    expect(mockOnUpdate).toHaveBeenCalledTimes(1);
    expect(
      screen.queryByTestId('domain-change-confirmation-modal')
    ).not.toBeInTheDocument();
  });
});
