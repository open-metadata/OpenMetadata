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
import { act, render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { GlossaryTermPropertyDatatype } from '../../../../generated/entity/data/glossary';
import { searchGlossaryPropertyReferences } from '../../../../rest/glossaryAPI';
import GlossaryTermPropertyReferenceValue from './GlossaryTermPropertyReferenceValue';

jest.mock('../../../../rest/glossaryAPI', () => ({
  searchGlossaryPropertyReferences: jest
    .fn()
    .mockResolvedValue([{ id: 'u1', label: 'Alice' }]),
}));

describe('GlossaryTermPropertyReferenceValue', () => {
  it('shows loading instead of the previous entities from the keystroke, then every server match', async () => {
    render(
      <GlossaryTermPropertyReferenceValue
        label="Owner"
        property={{
          datatype: GlossaryTermPropertyDatatype.EntityReference,
          entityTypes: ['user'],
        }}
        testId="reference-value"
        value=""
        onChange={jest.fn()}
      />
    );
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    await act(async () => {
      await user.click(screen.getByRole('combobox'));
    });

    expect(
      await screen.findByRole('option', { name: 'Alice' })
    ).toBeInTheDocument();

    let answerSearch: () => void = () => undefined;
    (searchGlossaryPropertyReferences as jest.Mock).mockReturnValueOnce(
      new Promise((resolve) => {
        answerSearch = () => resolve([{ id: 'u2', label: 'Bob' }]);
      })
    );
    await act(async () => {
      await user.keyboard('ops');
    });

    expect(screen.getByRole('status')).toBeInTheDocument();
    expect(
      screen.queryByRole('option', { name: 'Alice' })
    ).not.toBeInTheDocument();

    await act(async () => {
      jest.advanceTimersByTime(300);
    });
    await act(async () => answerSearch());

    // Matched by the server on a field the label does not show.
    expect(
      await screen.findByRole('option', { name: 'Bob' })
    ).toBeInTheDocument();
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });
});
