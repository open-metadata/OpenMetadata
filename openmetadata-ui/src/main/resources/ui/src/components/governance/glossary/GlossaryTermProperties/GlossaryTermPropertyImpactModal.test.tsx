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
import userEvent from '@testing-library/user-event';
import GlossaryTermPropertyImpactModal from './GlossaryTermPropertyImpactModal';

const sample = [{ id: 'a', type: 'glossaryTerm', fullyQualifiedName: 'G.A' }];

describe('GlossaryTermPropertyImpactModal', () => {
  const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });

  it('lists each impact with its sample and how many more there are', () => {
    render(
      <GlossaryTermPropertyImpactModal
        isSaving={false}
        items={[
          { kind: 'required', count: 5, sample },
          { kind: 'inheritance', count: 1, sample },
        ]}
        onCancel={jest.fn()}
        onConfirm={jest.fn()}
      />
    );

    expect(screen.getByTestId('property-impact-required')).toBeInTheDocument();
    expect(
      screen.getByTestId('property-impact-inheritance')
    ).toBeInTheDocument();
    expect(screen.getAllByText('G.A')).toHaveLength(2);
    expect(screen.getByText('label.and-count-more')).toBeInTheDocument();
  });

  it('confirms or cancels only on the user choice', async () => {
    const onConfirm = jest.fn();
    const onCancel = jest.fn();
    render(
      <GlossaryTermPropertyImpactModal
        isSaving={false}
        items={[{ kind: 'required', count: 1, sample }]}
        onCancel={onCancel}
        onConfirm={onConfirm}
      />
    );

    expect(onConfirm).not.toHaveBeenCalled();

    await user.click(screen.getByTestId('property-impact-cancel'));

    expect(onCancel).toHaveBeenCalledTimes(1);
    expect(onConfirm).not.toHaveBeenCalled();

    await user.click(screen.getByTestId('property-impact-confirm'));

    expect(onConfirm).toHaveBeenCalledTimes(1);
  });
});
