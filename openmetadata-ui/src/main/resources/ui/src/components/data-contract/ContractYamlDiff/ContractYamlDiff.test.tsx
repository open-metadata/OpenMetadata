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
import { render, screen } from '@testing-library/react';
import { DataContract } from '../../../generated/entity/data/dataContract';
import { Constraint, DataType } from '../../../generated/entity/data/table';
import ContractYamlDiff from './ContractYamlDiff';

const V1 = {
  id: 'id',
  name: 'orders_contract',
  version: 0.1,
  entity: { id: 'e', type: 'table' },
  description: 'For Finance.',
  sla: { availabilityTime: '09:00' },
} as DataContract;

const V2 = {
  ...V1,
  version: 0.2,
  description: 'For Finance and Marketing.',
} as DataContract;

describe('ContractYamlDiff', () => {
  it('says the first version has nothing to compare with', () => {
    render(<ContractYamlDiff contract={V1} />);

    expect(screen.getByTestId('contract-yaml-diff-empty')).toHaveTextContent(
      'message.contract-first-version-no-compare'
    );
  });

  it('says so when the YAML did not change', () => {
    render(
      <ContractYamlDiff
        contract={{ ...V1, version: 0.2 }}
        previousContract={V1}
      />
    );

    expect(screen.getByTestId('contract-yaml-diff-empty')).toHaveTextContent(
      'message.contract-version-no-yaml-change'
    );
  });

  it('shows the changed lines under the key they belong to', () => {
    render(<ContractYamlDiff contract={V2} previousContract={V1} />);

    expect(screen.getByTestId('contract-yaml-diff-versions')).toHaveTextContent(
      'v0.1 → v0.2'
    );
    expect(
      screen.getByTestId('contract-yaml-diff-added-count')
    ).toHaveTextContent('+1');
    expect(
      screen.getByTestId('contract-yaml-diff-removed-count')
    ).toHaveTextContent('−1');

    const hunk = screen.getByTestId('contract-yaml-hunk-description');

    expect(hunk).toHaveTextContent('@@ description @@');
    expect(screen.getByTestId('contract-yaml-line-removed')).toHaveTextContent(
      'description: For Finance.'
    );
    expect(screen.getByTestId('contract-yaml-line-added')).toHaveTextContent(
      'description: For Finance and Marketing.'
    );
    expect(screen.queryByText(/availabilityTime/)).not.toBeInTheDocument();
  });

  it('ignores key order that differs between stored versions', () => {
    const previous = {
      sla: { columnName: 'updated_at', availabilityTime: '09:00' },
      schema: [{ dataType: DataType.Numeric, name: 'customer_id' }],
      version: 0.1,
      name: 'orders_contract',
      id: 'id',
      entity: { type: 'table', id: 'e' },
    } as DataContract;
    const current = {
      id: 'id',
      name: 'orders_contract',
      version: 0.2,
      entity: { id: 'e', type: 'table' },
      schema: [{ name: 'customer_id', dataType: DataType.Numeric }],
      sla: { availabilityTime: '09:00', columnName: 'updated_at' },
    } as DataContract;

    render(<ContractYamlDiff contract={current} previousContract={previous} />);

    expect(screen.getByTestId('contract-yaml-diff-empty')).toHaveTextContent(
      'message.contract-version-no-yaml-change'
    );
  });

  it('names the schema column a change belongs to', () => {
    const previous = {
      ...V1,
      schema: [{ dataType: DataType.Numeric, name: 'customer_id' }],
    } as DataContract;
    const current = {
      ...previous,
      version: 0.2,
      schema: [
        {
          constraint: Constraint.NotNull,
          dataType: DataType.Numeric,
          name: 'customer_id',
        },
      ],
    } as DataContract;

    render(<ContractYamlDiff contract={current} previousContract={previous} />);

    expect(screen.getByTestId('contract-yaml-hunk-schema')).toHaveTextContent(
      '@@ schema · customer_id @@'
    );
    expect(screen.getByTestId('contract-yaml-line-added')).toHaveTextContent(
      'constraint: NOT_NULL'
    );
  });
});
