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

import { fireEvent, render, screen } from '@testing-library/react';
import { ComponentProps } from 'react';
import {
  Persona,
  ProviderType,
} from '../../../../generated/entity/teams/persona';
import PersonaCustomizeBar from './PersonaCustomizeBar';

const persona = {
  id: 'p1',
  name: 'steward',
  displayName: 'Data steward',
} as Persona;

const handlers = {
  onBack: jest.fn(),
  onClose: jest.fn(),
  onDiscard: jest.fn(),
  onModeChange: jest.fn(),
  onRestore: jest.fn(),
  onSave: jest.fn(),
};

const renderBar = (
  props: Partial<ComponentProps<typeof PersonaCustomizeBar>> = {}
) =>
  render(
    <PersonaCustomizeBar
      canEdit
      canRestore
      isDirty
      isSaving={false}
      mode="edit"
      persona={persona}
      {...handlers}
      {...props}
    />
  );

describe('PersonaCustomizeBar', () => {
  beforeEach(() => jest.clearAllMocks());

  it('names the persona, and says so when it is a prebuilt one', () => {
    const { unmount } = renderBar();

    expect(screen.getByTestId('persona-customize-title')).toHaveTextContent(
      'Data steward'
    );
    expect(screen.queryByText(/label.prebuilt-persona/)).toBeNull();

    unmount();
    renderBar({ persona: { ...persona, provider: ProviderType.System } });

    expect(screen.getByText(/label.prebuilt-persona/)).toBeInTheDocument();
  });

  it('offers the way back from a details page', () => {
    renderBar({ detailsTitle: 'Domain' });

    expect(screen.getByTestId('persona-customize-title')).toHaveTextContent(
      'label.entity-page'
    );

    fireEvent.click(screen.getByTestId('persona-customize-back'));

    expect(handlers.onBack).toHaveBeenCalled();
  });

  it('saves and discards unsaved changes', () => {
    renderBar();

    expect(screen.getByTestId('unsaved-changes-badge')).toBeInTheDocument();

    fireEvent.click(screen.getByTestId('persona-customize-save'));
    fireEvent.click(screen.getByTestId('persona-customize-discard'));

    expect(handlers.onSave).toHaveBeenCalledTimes(1);
    expect(handlers.onDiscard).toHaveBeenCalledTimes(1);
  });

  it('has nothing to save or discard without changes', () => {
    renderBar({ isDirty: false });

    expect(screen.queryByTestId('unsaved-changes-badge')).toBeNull();
    expect(screen.getByTestId('persona-customize-save')).toBeDisabled();
    expect(screen.getByTestId('persona-customize-discard')).toBeDisabled();
  });

  it('switches between edit and preview', () => {
    renderBar();
    fireEvent.click(screen.getByTestId('mode-preview'));

    expect(handlers.onModeChange).toHaveBeenCalledWith('preview');
  });

  it('restores the default only when it differs', () => {
    const { unmount } = renderBar();
    fireEvent.click(screen.getByTestId('persona-customize-actions'));
    fireEvent.click(screen.getByTestId('restore-to-default'));

    expect(handlers.onRestore).toHaveBeenCalledTimes(1);

    unmount();
    renderBar({ canRestore: false });
    fireEvent.click(screen.getByTestId('persona-customize-actions'));

    expect(screen.getByTestId('restore-to-default')).toHaveAttribute(
      'aria-disabled',
      'true'
    );
  });

  it('leaves only the way out without edit permission', () => {
    renderBar({ canEdit: false });

    expect(screen.queryByTestId('mode-edit')).toBeNull();
    expect(screen.queryByTestId('persona-customize-save')).toBeNull();

    fireEvent.click(screen.getByTestId('persona-customize-close'));

    expect(handlers.onClose).toHaveBeenCalled();
  });
});
