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
import { CustomProperty } from '../../../../../generated/type/customProperty';
import { searchQuery } from '../../../../../rest/searchAPI';
import { entityReferencePropertyRenderer } from './EntityReferencePropertyValue';

jest.mock('../../../../../rest/searchAPI', () => ({
  searchQuery: jest.fn(),
}));

jest.mock('../../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

const userHits = (...names: string[]) => ({
  hits: {
    hits: names.map((name) => ({
      _source: {
        id: name,
        name,
        fullyQualifiedName: name,
        entityType: 'user',
      },
    })),
  },
});

const property = {
  name: 'reviewer',
  propertyType: { id: 'type', name: 'entityReference', type: 'type' },
  customPropertyConfig: { config: ['user'] },
} as unknown as CustomProperty;

const { Edit } = entityReferencePropertyRenderer;

describe('EntityReferencePropertyValue', () => {
  it('shows loading instead of the previous assets from the keystroke, then every server match', async () => {
    (searchQuery as jest.Mock).mockResolvedValueOnce(userHits('alice'));
    render(
      <Edit
        formId="form"
        isSaving={false}
        property={property}
        value={undefined}
        onSave={jest.fn()}
      />
    );
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    await act(async () => {
      await user.click(screen.getByRole('combobox'));
    });

    expect(
      await screen.findByRole('option', { name: /alice/ })
    ).toBeInTheDocument();

    let answerSearch: () => void = () => undefined;
    (searchQuery as jest.Mock).mockReturnValueOnce(
      new Promise((resolve) => {
        answerSearch = () => resolve(userHits('bob'));
      })
    );
    await act(async () => {
      await user.keyboard('ops');
    });

    expect(screen.getByRole('status')).toBeInTheDocument();
    expect(
      screen.queryByRole('option', { name: /alice/ })
    ).not.toBeInTheDocument();

    await act(async () => {
      jest.advanceTimersByTime(350);
    });
    await act(async () => answerSearch());

    expect(
      await screen.findByRole('option', { name: /bob/ })
    ).toBeInTheDocument();
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });
});
