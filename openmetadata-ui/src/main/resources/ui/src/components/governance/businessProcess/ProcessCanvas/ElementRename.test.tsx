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
import ElementRename from './ElementRename';

describe('ElementRename', () => {
  it('opens with the whole name selected so typing replaces it', () => {
    render(
      <ElementRename
        name="Approve invoice"
        style={{}}
        onCancel={jest.fn()}
        onCommit={jest.fn()}
        onFocusReturn={jest.fn()}
      />
    );
    const input = screen.getByRole<HTMLInputElement>('textbox');

    expect([input.selectionStart, input.selectionEnd]).toEqual([0, 15]);
  });

  it('keeps browser history out of the field', () => {
    render(
      <ElementRename
        name="Approve invoice"
        style={{}}
        onCancel={jest.fn()}
        onCommit={jest.fn()}
        onFocusReturn={jest.fn()}
      />
    );

    expect(screen.getByRole('textbox')).toHaveAttribute('autocomplete', 'off');
  });
});
