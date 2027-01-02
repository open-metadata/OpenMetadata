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
import userEvent from '@testing-library/user-event';
import tagClassBase from '../../../../../../../utils/TagClassBase';
import { showErrorToast } from '../../../../../../../utils/ToastUtils';
import TermBoostCard, { getTermBoostField } from './TermBoostCard';

jest.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key }),
}));

jest.mock('../../../../../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
}));

jest.mock('../../../../../../../utils/TagClassBase', () => ({
  __esModule: true,
  default: { getTags: jest.fn() },
}));

// Wrap the real Slider so the tests can drive its onChange (intermediate
// tick) and onChangeEnd (interaction settled) callbacks independently.
// This is necessary because jsdom cannot simulate a real pointer drag
// (getBoundingClientRect returns zeros), yet the bug is specifically about
// intermediate onChange ticks firing before onChangeEnd during a drag.
type MockSliderProps = {
  onChange?: (value: number | number[]) => void;
  onChangeEnd?: (value: number | number[]) => void;
  [key: string]: unknown;
};

const mockSliderHandlers: {
  onChange: (value: number | number[]) => void;
  onChangeEnd: (value: number | number[]) => void;
} = {
  onChange: () => {},
  onChangeEnd: () => {},
};

jest.mock('@openmetadata/ui-core-components', () => {
  const actual = jest.requireActual('@openmetadata/ui-core-components');

  return {
    ...actual,
    Slider: (props: MockSliderProps) => {
      mockSliderHandlers.onChange = props.onChange ?? (() => {});
      mockSliderHandlers.onChangeEnd = props.onChangeEnd ?? (() => {});

      return <actual.Slider {...props} />;
    },
  };
});

const tag = (fullyQualifiedName: string) => ({
  data: { fullyQualifiedName },
});

describe('TermBoostCard', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    (tagClassBase.getTags as jest.Mock).mockResolvedValue({
      data: [tag('Tier.Tier1'), tag('PII.Sensitive')],
    });
  });

  it.each([
    ['Tier.Tier1', 'tier.tagFQN'],
    ['Certification.Gold', 'certification.tagLabel.tagFQN'],
    ['PII.Sensitive', 'tags.tagFQN'],
  ])('indexes %s under %s', (tagFqn, field) => {
    expect(getTermBoostField(tagFqn)).toBe(field);
  });

  it('reports a picked tag with the field it is indexed under', async () => {
    const onChange = jest.fn();
    render(<TermBoostCard onChange={onChange} onDelete={jest.fn()} />);

    await waitFor(() =>
      expect(tagClassBase.getTags).toHaveBeenCalledWith('', 1, true)
    );

    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    await act(async () => {
      await user.click(screen.getByRole('combobox'));
    });
    await act(async () => {
      await user.keyboard('{ArrowDown}{Enter}');
    });

    expect(onChange).toHaveBeenLastCalledWith({
      field: 'tier.tagFQN',
      value: 'Tier.Tier1',
      boost: 0,
    });
  });

  it('shows loading instead of the previous tags from the keystroke, then every server match', async () => {
    render(<TermBoostCard onChange={jest.fn()} onDelete={jest.fn()} />);
    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    await act(async () => {
      await user.click(screen.getByRole('combobox'));
    });

    expect(
      await screen.findByRole('option', { name: 'Tier.Tier1' })
    ).toBeInTheDocument();

    let answerSearch: () => void = () => undefined;
    (tagClassBase.getTags as jest.Mock).mockReturnValueOnce(
      new Promise((resolve) => {
        answerSearch = () => resolve({ data: [tag('PII.Sensitive')] });
      })
    );
    await act(async () => {
      await user.keyboard('pers');
    });

    expect(screen.getByRole('status')).toBeInTheDocument();
    expect(
      screen.queryByRole('option', { name: 'Tier.Tier1' })
    ).not.toBeInTheDocument();

    await act(async () => {
      jest.advanceTimersByTime(300);
    });
    await act(async () => answerSearch());

    // Matched by the server on a field the label does not show.
    expect(
      await screen.findByRole('option', { name: 'PII.Sensitive' })
    ).toBeInTheDocument();
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });

  it('locks the tag of a saved boost and reports boost changes', async () => {
    const onChange = jest.fn();
    const onDelete = jest.fn();
    render(
      <TermBoostCard
        termBoost={{ field: 'tags.tagFQN', value: 'PII.Sensitive', boost: 2 }}
        onChange={onChange}
        onDelete={onDelete}
      />
    );

    expect(
      await screen.findByTestId('autocomplete-selected-item')
    ).toHaveTextContent('PII.Sensitive');
    expect(tagClassBase.getTags).not.toHaveBeenCalled();
    expect(screen.getByTestId('term-boost-value')).toHaveTextContent('2');

    act(() => {
      fireEvent.keyDown(screen.getByRole('slider'), { key: 'ArrowRight' });
    });

    expect(onChange).toHaveBeenLastCalledWith({
      field: 'tags.tagFQN',
      value: 'PII.Sensitive',
      boost: 2.1,
    });

    fireEvent.click(screen.getByTestId('delete-term-boost'));

    expect(onDelete).toHaveBeenCalledWith('PII.Sensitive');
  });

  it('does not commit a new boost on every slider tick, only when the drag ends', async () => {
    const onChange = jest.fn();
    render(<TermBoostCard onChange={onChange} onDelete={jest.fn()} />);

    await waitFor(() =>
      expect(tagClassBase.getTags).toHaveBeenCalledWith('', 1, true)
    );

    const user = userEvent.setup({ advanceTimers: jest.advanceTimersByTime });
    await act(async () => {
      await user.click(screen.getByRole('combobox'));
    });
    await act(async () => {
      await user.keyboard('{ArrowDown}{Enter}');
    });

    // Tag picked with boost 0 — reported but a parent guard rejects (no boost).
    expect(onChange).toHaveBeenLastCalledWith({
      field: 'tier.tagFQN',
      value: 'Tier.Tier1',
      boost: 0,
    });

    const callCountAfterTagPick = onChange.mock.calls.length;

    // Intermediate slider tick: the displayed value updates but the parent
    // is NOT notified (the bug used to commit here and unmount the card).
    act(() => {
      mockSliderHandlers.onChange(5);
    });

    expect(screen.getByTestId('term-boost-value')).toHaveTextContent('5');
    expect(onChange.mock.calls.length).toBe(callCountAfterTagPick);

    // A second intermediate tick — still no parent call.
    act(() => {
      mockSliderHandlers.onChange(10);
    });

    expect(screen.getByTestId('term-boost-value')).toHaveTextContent('10');
    expect(onChange.mock.calls.length).toBe(callCountAfterTagPick);

    // Slider released: the parent is notified once, with the final value.
    act(() => {
      mockSliderHandlers.onChangeEnd(10);
    });

    expect(onChange).toHaveBeenLastCalledWith({
      field: 'tier.tagFQN',
      value: 'Tier.Tier1',
      boost: 10,
    });
  });

  it('does not report intermediate boost values on a saved card, only the settled value', async () => {
    const onChange = jest.fn();
    render(
      <TermBoostCard
        termBoost={{ field: 'tags.tagFQN', value: 'PII.Sensitive', boost: 2 }}
        onChange={onChange}
        onDelete={jest.fn()}
      />
    );

    expect(
      await screen.findByTestId('autocomplete-selected-item')
    ).toHaveTextContent('PII.Sensitive');

    // No onChange calls on initial render.
    expect(onChange).not.toHaveBeenCalled();

    // Intermediate tick: value changes but parent is NOT notified.
    act(() => {
      mockSliderHandlers.onChange(5);
    });

    expect(screen.getByTestId('term-boost-value')).toHaveTextContent('5');
    expect(onChange).not.toHaveBeenCalled();

    // Slider released: parent is notified with the final value.
    act(() => {
      mockSliderHandlers.onChangeEnd(5);
    });

    expect(onChange).toHaveBeenLastCalledWith({
      field: 'tags.tagFQN',
      value: 'PII.Sensitive',
      boost: 5,
    });
  });

  it('toasts when the tags cannot be loaded', async () => {
    (tagClassBase.getTags as jest.Mock).mockRejectedValue(new Error('boom'));
    render(<TermBoostCard onChange={jest.fn()} onDelete={jest.fn()} />);

    await waitFor(() => expect(showErrorToast).toHaveBeenCalled());
  });
});
