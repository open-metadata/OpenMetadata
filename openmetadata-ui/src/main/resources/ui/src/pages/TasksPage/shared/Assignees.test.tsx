/*
 *  Copyright 2022 Collate.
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
import Assignees from './Assignees';

const mockOptions = [
  {
    label: 'adam_matthews2',
    name: 'adam_matthews2',
    value: 'b76b005d-3540-4f85-86db-197abdcaf351',
    type: 'user',
  },
  {
    label: 'alec_kane4',
    value: 'c1c41191-fee0-4754-b1a4-55079f8ff0df',
    type: 'user',
  },
  {
    label: 'alex_pollard9',
    value: 'ad861728-76d4-4b03-be5e-f0655b71a9ac',
    type: 'user',
  },
  {
    label: 'alexa_jordan3',
    value: '932cf7c1-feee-4760-84c6-3accfa0aed0b',
    type: 'user',
  },
  {
    label: 'alexander_jackson5',
    value: 'e29c826a-41af-41eb-ac5e-595b6967839e',
    type: 'user',
  },
];

const mockProps = {
  options: mockOptions,
  value: mockOptions,
  onSearch: jest.fn(),
  onChange: jest.fn(),
};

describe('Test assignees component', () => {
  it('allows a required assignee selection with an empty search query to submit', () => {
    const { container } = render(
      <form>
        <Assignees
          {...mockProps}
          isRequired
          label="Assignees"
          value={[mockOptions[0]]}
        />
      </form>
    );

    expect(screen.getByRole('combobox')).toHaveValue('');
    expect(container.querySelector('form')?.checkValidity()).toBe(true);
    expect(screen.getByRole('combobox')).toHaveAttribute(
      'aria-required',
      'true'
    );
  });

  it('preserves the selected assignee label and identity', async () => {
    const onChange = jest.fn();
    render(<Assignees {...mockProps} value={[]} onChange={onChange} />);

    fireEvent.mouseDown(screen.getByRole('combobox'));
    fireEvent.click(await screen.findByText('adam_matthews2'));

    await waitFor(() =>
      expect(onChange).toHaveBeenCalledWith([mockOptions[0]])
    );
  });

  it('Should render the component', async () => {
    render(<Assignees {...mockProps} />);

    const container = await screen.findByRole('combobox');

    fireEvent.change(container, { target: { value: 'adam_matthews2' } });

    const options = await screen.findByText('adam_matthews2');

    expect(container).toBeInTheDocument();

    expect(options).toBeInTheDocument();
  });

  it('shows loading from the keystroke until the search resolves', async () => {
    let finishSearch: () => void = () => undefined;
    const onSearch = jest.fn(
      () =>
        new Promise<void>((resolve) => {
          finishSearch = resolve;
        })
    );
    render(<Assignees {...mockProps} value={[]} onSearch={onSearch} />);
    const input = screen.getByRole('combobox');

    fireEvent.mouseDown(input);

    expect(await screen.findByText('adam_matthews2')).toBeInTheDocument();

    fireEvent.change(input, { target: { value: 'ale' } });

    expect(onSearch).not.toHaveBeenCalled();
    expect(screen.getByRole('status')).toBeInTheDocument();
    expect(screen.queryByText('adam_matthews2')).not.toBeInTheDocument();

    await waitFor(() => expect(onSearch).toHaveBeenCalledWith('ale'));

    expect(screen.getByRole('status')).toBeInTheDocument();

    await act(async () => finishSearch());

    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });
});
