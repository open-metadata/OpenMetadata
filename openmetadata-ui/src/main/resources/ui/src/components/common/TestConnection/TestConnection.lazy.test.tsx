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
import type { TestConnectionProps } from './TestConnection.interface';
import TestConnection from './TestConnection.lazy';

jest.mock('./TestConnection', () => ({
  __esModule: true,
  default: () => <button data-testid="test-connection-button" />,
}));

const PROPS = {
  connectionType: 'Mysql',
  getData: () => undefined,
  serviceCategory: 'databaseServices',
} as unknown as TestConnectionProps;

describe('TestConnection.lazy', () => {
  it('holds the button footprint with a disabled placeholder until the chunk loads', async () => {
    render(<TestConnection {...PROPS} />);

    const placeholder = screen.getByRole('button', {
      hidden: true,
      name: 'label.test-entity',
    });

    expect(placeholder).toBeDisabled();
    expect(
      await screen.findByTestId('test-connection-button')
    ).toBeInTheDocument();
    expect(
      screen.queryByRole('button', { hidden: true, name: 'label.test-entity' })
    ).not.toBeInTheDocument();
  });
});
