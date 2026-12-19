/*
 *  Copyright 2025 Collate.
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

import { act, fireEvent, render, screen } from '@testing-library/react';
import { useState } from 'react';
import { SchedularOptions } from '../../../../../enums/Schedular.enum';
import ScheduleInterval from './ScheduleInterval';

jest.mock('../../../../../utils/i18next/i18nextUtil', () => ({
  getCurrentLocaleForConstrue: jest.fn().mockReturnValue('en-US'),
}));

jest.mock('cronstrue/i18n', () => ({
  __esModule: true,
  default: {
    toString: jest.fn().mockReturnValue('every day human text'),
  },
}));

jest.mock('@openmetadata/ui-core-components/icons', () => ({
  Clock: () => <span data-testid="clock-icon" />,
}));

jest.mock('./ScheduleSelectionCards', () => ({
  __esModule: true,
  default: ({
    options,
    value,
    onChange,
    disabled,
  }: {
    options: { value: string; label: string }[];
    value: string;
    onChange: (value: string) => void;
    disabled?: boolean;
  }) => (
    <div data-testid="selection-card-group">
      {options.map((option) => (
        <button
          data-active={value === option.value}
          data-testid={`schedular-${option.value}`}
          disabled={disabled}
          key={option.value}
          type="button"
          onClick={() => !disabled && onChange(option.value)}>
          {option.label}
        </button>
      ))}
    </div>
  ),
}));

jest.mock('@openmetadata/ui-core-components', () => ({
  Button: ({
    children,
    color,
    isDisabled,
    onPress,
    className,
    ...rest
  }: {
    children: React.ReactNode;
    color?: string;
    isDisabled?: boolean;
    onPress?: () => void;
    className?: string;
  } & Record<string, unknown>) => (
    <button
      aria-pressed={rest['aria-pressed'] as boolean | undefined}
      data-color={color}
      data-selected={className ? 'true' : 'false'}
      data-testid={rest['data-testid'] as string}
      disabled={isDisabled}
      type="button"
      onClick={() => onPress?.()}>
      {children}
    </button>
  ),
  Card: ({
    children,
    className,
  }: {
    children: React.ReactNode;
    className?: string;
  }) => (
    <div className={className} data-testid="cron-expression-card">
      {children}
    </div>
  ),
  ComboBox: ({
    items,
    value,
    onChange,
    inputValue,
    onInputChange,
    isDisabled,
    label,
    allowClear,
    ...rest
  }: {
    items?: { id: string; label: string }[];
    value?: string | null;
    onChange?: (key: string | null) => void;
    inputValue?: string;
    onInputChange?: (value: string) => void;
    isDisabled?: boolean;
    label?: string;
    allowClear?: boolean;
  } & Record<string, unknown>) => (
    <>
      <input
        aria-label={`${label} input`}
        data-testid={`${rest['data-testid']}-input`}
        disabled={isDisabled}
        value={inputValue ?? ''}
        onChange={(event) => onInputChange?.(event.target.value)}
      />
      <select
        aria-label={label}
        data-testid={rest['data-testid'] as string}
        disabled={isDisabled}
        value={value ?? ''}
        onChange={(event) => onChange?.(event.target.value)}>
        {(items ?? []).map((item) => (
          <option key={item.id} value={item.id}>
            {item.label}
          </option>
        ))}
      </select>
      {allowClear && (
        <button
          data-testid="combobox-clear"
          type="button"
          onClick={() => onChange?.(null)}>
          clear
        </button>
      )}
    </>
  ),
  Grid: Object.assign(
    ({ children, ...rest }: Record<string, unknown>) => (
      <div data-testid={rest['data-testid'] as string}>
        {children as React.ReactNode}
      </div>
    ),
    {
      Item: ({ children, ...rest }: Record<string, unknown>) => (
        <div data-testid={rest['data-testid'] as string}>
          {children as React.ReactNode}
        </div>
      ),
    }
  ),
  Select: Object.assign(
    ({
      items,
      selectedKey,
      onSelectionChange,
      isDisabled,
      ...rest
    }: {
      items?: { id: string; label: string }[];
      selectedKey?: string | null;
      onSelectionChange?: (key: string) => void;
      isDisabled?: boolean;
    } & Record<string, unknown>) => (
      <select
        aria-label={rest['aria-label'] as string}
        data-testid={rest['data-testid'] as string}
        disabled={isDisabled}
        value={selectedKey ?? ''}
        onChange={(event) => onSelectionChange?.(event.target.value)}>
        {(items ?? []).map((item) => (
          <option key={item.id} value={item.id}>
            {item.label}
          </option>
        ))}
      </select>
    ),
    {
      Item: ({ children }: { children: React.ReactNode }) => <>{children}</>,
    }
  ),
  TimePicker: ({
    value,
    onChange,
    isDisabled,
    ...rest
  }: {
    value?: { hour: number; minute: number } | null;
    onChange?: (value: { hour: number; minute: number } | null) => void;
    isDisabled?: boolean;
  } & Record<string, unknown>) => (
    <input
      aria-label={rest['aria-label'] as string}
      data-testid={rest['data-testid'] as string}
      disabled={isDisabled}
      value={value ? `${value.hour}:${value.minute}` : ''}
      onChange={(event) => {
        const [hour, minute] = event.target.value.split(':');
        onChange?.({ hour: Number(hour), minute: Number(minute) });
      }}
    />
  ),
  Input: ({
    value,
    onChange,
    isDisabled,
    placeholder,
    ...rest
  }: {
    value?: string;
    onChange?: (value: string) => void;
    isDisabled?: boolean;
    placeholder?: string;
  } & Record<string, unknown>) => (
    <input
      aria-label={rest['aria-label'] as string}
      data-testid={rest['data-testid'] as string}
      disabled={isDisabled}
      placeholder={placeholder}
      value={value ?? ''}
      onChange={(e) => onChange?.(e.target.value)}
    />
  ),
  Typography: ({
    children,
    className,
    ...rest
  }: {
    children: React.ReactNode;
    className?: string;
  } & Record<string, unknown>) => (
    <span className={className} data-testid={rest['data-testid'] as string}>
      {children}
    </span>
  ),
}));

const renderComponent = (props = {}) =>
  act(async () => {
    render(<ScheduleInterval {...props} />);
  });

const renderControlled = (
  initialValue: string | undefined = '',
  extraProps: Record<string, unknown> = {}
) => {
  const onChange = jest.fn();

  const Wrapper = () => {
    const [value, setValue] = useState<string | undefined>(initialValue);

    return (
      <ScheduleInterval
        {...extraProps}
        value={value}
        onChange={(next) => {
          onChange(next);
          setValue(next);
        }}
      />
    );
  };

  const utils = render(<Wrapper />);

  return { onChange, ...utils };
};

describe('ScheduleInterval', () => {
  it('should render in on-demand mode when value is empty', async () => {
    await renderComponent({ value: '' });

    expect(screen.getByTestId('selection-card-group')).toBeInTheDocument();
    expect(screen.queryByTestId('cron-container')).not.toBeInTheDocument();
    expect(
      screen.getByText('message.pipeline-will-trigger-manually')
    ).toBeInTheDocument();
  });

  it('should mark the on-demand card as active when value is empty', async () => {
    await renderComponent({ value: '' });

    expect(
      screen.getByTestId(`schedular-${SchedularOptions.ON_DEMAND}`)
    ).toHaveAttribute('data-active', 'true');
    expect(
      screen.getByTestId(`schedular-${SchedularOptions.SCHEDULE}`)
    ).toHaveAttribute('data-active', 'false');
  });

  it('should switch to schedule mode and emit the default daily cron', async () => {
    const { onChange } = renderControlled('');

    await act(async () => {
      fireEvent.click(
        screen.getByTestId(`schedular-${SchedularOptions.SCHEDULE}`)
      );
    });

    expect(onChange).toHaveBeenCalledWith('0 0 * * *');
    expect(screen.getByTestId('cron-container')).toBeInTheDocument();
    expect(screen.getByTestId('frequency-day')).toHaveAttribute(
      'data-selected',
      'true'
    );
    expect(screen.getByTestId('frequency-day')).toHaveAttribute(
      'aria-pressed',
      'true'
    );
    expect(screen.getByTestId('time-picker')).toBeInTheDocument();
  });

  it('should emit undefined when switching back to on-demand', async () => {
    const { onChange } = renderControlled('0 0 * * *');

    await act(async () => {
      fireEvent.click(
        screen.getByTestId(`schedular-${SchedularOptions.ON_DEMAND}`)
      );
    });

    expect(onChange).toHaveBeenCalledWith(undefined);
    expect(screen.queryByTestId('cron-container')).not.toBeInTheDocument();
  });

  it('should restore the externally saved cron after an on-demand round-trip', async () => {
    const { onChange } = renderControlled('30 8 * * 5', {
      includePeriodOptions: ['week'],
    });

    await act(async () => {
      fireEvent.change(screen.getByTestId('time-picker'), {
        target: { value: '9:0' },
      });
    });

    expect(onChange).toHaveBeenLastCalledWith('0 9 * * 5');

    await act(async () => {
      fireEvent.click(
        screen.getByTestId(`schedular-${SchedularOptions.ON_DEMAND}`)
      );
    });
    await act(async () => {
      fireEvent.click(
        screen.getByTestId(`schedular-${SchedularOptions.SCHEDULE}`)
      );
    });

    expect(onChange).toHaveBeenLastCalledWith('30 8 * * 5');
  });

  it('should render only the time picker for a daily cron value', async () => {
    await renderComponent({ value: '0 0 * * *' });

    expect(screen.getByTestId('frequency-day')).toHaveAttribute(
      'data-selected',
      'true'
    );
    expect(screen.getByTestId('time-picker')).toHaveValue('0:0');
    expect(screen.queryByTestId('day-options')).not.toBeInTheDocument();
    expect(screen.queryByTestId('date-options')).not.toBeInTheDocument();
    expect(screen.queryByTestId('minute-options')).not.toBeInTheDocument();
  });

  it('should emit a new cron when the time picker changes (daily)', async () => {
    const { onChange } = renderControlled('0 0 * * *');

    await act(async () => {
      fireEvent.change(screen.getByTestId('time-picker'), {
        target: { value: '5:30' },
      });
    });

    expect(onChange).toHaveBeenCalledWith('30 5 * * *');
    expect(screen.getByTestId('time-picker')).toHaveValue('5:30');
  });

  it('should switch to an hourly frequency and show only the minute select', async () => {
    const { onChange } = renderControlled('0 0 * * *');

    await act(async () => {
      fireEvent.click(screen.getByTestId('frequency-hour'));
    });

    expect(onChange).toHaveBeenCalledWith('0 * * * *');
    expect(screen.getByTestId('minute-options')).toBeInTheDocument();
    expect(screen.queryByTestId('time-picker')).not.toBeInTheDocument();
  });

  it('should emit a new cron when the minute select changes (hourly)', async () => {
    const { onChange } = renderControlled('0 * * * *');

    await act(async () => {
      fireEvent.change(screen.getByTestId('minute-options'), {
        target: { value: '15' },
      });
    });

    expect(onChange).toHaveBeenCalledWith('15 * * * *');
    expect(screen.getByTestId('minute-options')).toHaveValue('15');
  });

  it('should render a day select for a weekly cron and highlight the selected frequency', async () => {
    await renderComponent({ value: '0 0 * * 1' });

    expect(screen.getByTestId('frequency-week')).toHaveAttribute(
      'data-selected',
      'true'
    );
    expect(screen.getByTestId('day-options')).toHaveValue('1');
    expect(screen.getByTestId('time-picker')).toBeInTheDocument();
    expect(screen.getByText('label.cadence')).toBeInTheDocument();
    expect(
      screen.getByRole('combobox', { name: 'label.day-of-week' })
    ).toHaveValue('1');
  });

  it('should emit a new cron when the day select changes (weekly)', async () => {
    const { onChange } = renderControlled('0 0 * * 1');

    await act(async () => {
      fireEvent.change(screen.getByTestId('day-options'), {
        target: { value: '3' },
      });
    });

    expect(onChange).toHaveBeenCalledWith('0 0 * * 3');
    expect(screen.getByTestId('day-options')).toHaveValue('3');
  });

  it('should emit a new cron when the time picker changes (weekly)', async () => {
    const { onChange } = renderControlled('0 0 * * 1');

    await act(async () => {
      fireEvent.change(screen.getByTestId('time-picker'), {
        target: { value: '5:30' },
      });
    });

    expect(onChange).toHaveBeenCalledWith('30 5 * * 1');
  });

  it('should render a date select for a monthly cron and emit on change', async () => {
    const { onChange } = renderControlled('0 0 1 * *');

    expect(screen.getByTestId('frequency-month')).toHaveAttribute(
      'data-selected',
      'true'
    );
    expect(screen.getByTestId('date-options')).toHaveValue('1');
    expect(
      screen.getByRole('combobox', { name: 'label.day-of-month' })
    ).toHaveValue('1');

    await act(async () => {
      fireEvent.change(screen.getByTestId('date-options'), {
        target: { value: '5' },
      });
    });

    expect(onChange).toHaveBeenCalledWith('0 0 5 * *');
    expect(screen.getByTestId('date-options')).toHaveValue('5');
  });

  it('should switch frequency from daily to weekly', async () => {
    const { onChange } = renderControlled('0 0 * * *');

    await act(async () => {
      fireEvent.click(screen.getByTestId('frequency-week'));
    });

    expect(onChange).toHaveBeenCalledWith('0 0 * * 1');
    expect(screen.getByTestId('day-options')).toBeInTheDocument();
  });

  it('should render the custom frequency option', async () => {
    await renderComponent({ value: '0 0 * * *' });

    expect(screen.getByTestId('frequency-custom')).toBeInTheDocument();
  });

  it('should show the custom cron input when value is a custom cron', async () => {
    await renderComponent({ value: '0 9,18 * * *' });

    expect(screen.getByTestId('custom-cron-input')).toBeInTheDocument();
    expect(screen.queryByTestId('time-picker')).not.toBeInTheDocument();
    expect(screen.queryByTestId('minute-options')).not.toBeInTheDocument();
    expect(screen.getByTestId('frequency-custom')).toHaveAttribute(
      'data-selected',
      'true'
    );
  });

  it('should emit the custom cron value when typed', async () => {
    const { onChange } = renderControlled('0 9,18 * * *');

    onChange.mockClear();

    await act(async () => {
      fireEvent.change(screen.getByTestId('custom-cron-input'), {
        target: { value: '15 9,18 * * *' },
      });
    });

    expect(onChange).toHaveBeenCalledWith('15 9,18 * * *');
  });

  it('should show validation error for invalid cron syntax and not call onChange', async () => {
    const { onChange } = renderControlled('*/5 * * * *');

    onChange.mockClear();

    await act(async () => {
      fireEvent.change(screen.getByTestId('custom-cron-input'), {
        target: { value: 'bad cron' },
      });
    });

    expect(screen.getByTestId('custom-cron-error')).toBeInTheDocument();
    expect(onChange).not.toHaveBeenCalled();
  });

  it('should clear validation error when valid cron is entered', async () => {
    await renderComponent({ value: '*/5 * * * *' });

    await act(async () => {
      fireEvent.change(screen.getByTestId('custom-cron-input'), {
        target: { value: 'bad' },
      });
    });

    expect(screen.getByTestId('custom-cron-error')).toBeInTheDocument();

    await act(async () => {
      fireEvent.change(screen.getByTestId('custom-cron-input'), {
        target: { value: '0 */2 * * *' },
      });
    });

    expect(screen.queryByTestId('custom-cron-error')).not.toBeInTheDocument();
  });

  it('should switch from custom back to a preset frequency', async () => {
    const { onChange } = renderControlled('0 9,18 * * *');

    expect(screen.getByTestId('custom-cron-input')).toBeInTheDocument();

    await act(async () => {
      fireEvent.click(screen.getByTestId('frequency-day'));
    });

    expect(screen.queryByTestId('custom-cron-input')).not.toBeInTheDocument();
    expect(screen.getByTestId('time-picker')).toBeInTheDocument();
    expect(onChange).toHaveBeenCalled();
  });

  it('should disable the custom cron input when disabled is true', async () => {
    await renderComponent({ value: '0 9,18 * * *', disabled: true });

    expect(screen.getByTestId('custom-cron-input')).toBeDisabled();
  });

  it('should disable all controls when disabled is true', async () => {
    await renderComponent({ value: '0 0 * * 1', disabled: true });

    expect(screen.getByTestId('frequency-week')).toBeDisabled();
    expect(screen.getByTestId('day-options')).toBeDisabled();
    expect(screen.getByTestId('time-picker')).toBeDisabled();
  });

  it('should not switch schedular when disabled', async () => {
    const onChange = jest.fn();
    await renderComponent({ value: '0 0 * * *', disabled: true, onChange });

    await act(async () => {
      fireEvent.click(
        screen.getByTestId(`schedular-${SchedularOptions.ON_DEMAND}`)
      );
    });

    expect(onChange).not.toHaveBeenCalled();
  });

  it('should sync internal state when the external value changes', async () => {
    const { rerender } = render(<ScheduleInterval value="" />);

    expect(screen.queryByTestId('cron-container')).not.toBeInTheDocument();

    await act(async () => {
      rerender(<ScheduleInterval value="0 0 * * 1" />);
    });

    expect(screen.getByTestId('cron-container')).toBeInTheDocument();
    expect(screen.getByTestId('frequency-week')).toHaveAttribute(
      'data-selected',
      'true'
    );
    expect(screen.getByTestId('day-options')).toHaveValue('1');
  });

  it('should restore the latest externally provided cron', async () => {
    const { rerender } = render(
      <ScheduleInterval includePeriodOptions={['week']} value="" />
    );

    await act(async () => {
      rerender(
        <ScheduleInterval includePeriodOptions={['week']} value="0 0 * * 3" />
      );
    });
    await act(async () => {
      fireEvent.click(
        screen.getByTestId(`schedular-${SchedularOptions.ON_DEMAND}`)
      );
    });
    await act(async () => {
      fireEvent.click(
        screen.getByTestId(`schedular-${SchedularOptions.SCHEDULE}`)
      );
    });

    expect(screen.getByTestId('day-options')).toHaveValue('3');
  });

  it('should render the human readable cron text when scheduled', async () => {
    await renderComponent({ value: '0 0 * * *' });

    expect(
      screen.getByText('label.entity-scheduled-to-run-value')
    ).toBeInTheDocument();
  });

  it('should not render the timezone picker when the owner stores no timezone', async () => {
    await renderComponent({ value: '0 0 * * *' });

    expect(screen.queryByTestId('timezone-select')).not.toBeInTheDocument();
    expect(screen.getByTestId('schedule-description')).not.toHaveTextContent(
      '('
    );
  });

  it('should render the timezone picker and name the zone in the description', async () => {
    await renderComponent({
      value: '0 0 * * *',
      timezone: 'Europe/Tallinn',
      onTimezoneChange: jest.fn(),
    });

    expect(screen.getByTestId('timezone-select')).toHaveValue('Europe/Tallinn');
    // Tallinn observes daylight saving: +02:00 in winter, +03:00 in summer.
    expect(screen.getByTestId('schedule-description')).toHaveTextContent(
      /\(UTC\+0[23]:00\)$/
    );
  });

  it('should emit the chosen timezone', async () => {
    const onTimezoneChange = jest.fn();
    await renderComponent({
      value: '0 0 * * *',
      timezone: 'Europe/Tallinn',
      onTimezoneChange,
    });

    fireEvent.change(screen.getByTestId('timezone-select'), {
      target: { value: 'Asia/Tokyo' },
    });

    expect(onTimezoneChange).toHaveBeenCalledWith('Asia/Tokyo');
  });

  it('should hand the zone back to the server default when the picker is cleared', async () => {
    const onTimezoneChange = jest.fn();
    await renderComponent({
      value: '0 0 * * *',
      timezone: 'Europe/Tallinn',
      onTimezoneChange,
    });

    fireEvent.click(screen.getByTestId('combobox-clear'));

    expect(onTimezoneChange).toHaveBeenCalledWith(undefined);
    expect(screen.getByTestId('timezone-select-input')).toHaveValue('');
  });

  it('should narrow the timezone list to the typed text and show all zones again for the selected one', async () => {
    await renderComponent({
      value: '0 0 * * *',
      timezone: 'Europe/Tallinn',
      onTimezoneChange: jest.fn(),
    });

    const allOptions = screen
      .getByTestId('timezone-select')
      .querySelectorAll('option').length;

    expect(allOptions).toBeGreaterThan(100);

    fireEvent.change(screen.getByTestId('timezone-select-input'), {
      target: { value: 'new_york' },
    });

    const narrowed = Array.from(
      screen.getByTestId('timezone-select').querySelectorAll('option')
    ).map((option) => option.value);

    expect(narrowed).toEqual(['America/New_York']);

    fireEvent.change(screen.getByTestId('timezone-select-input'), {
      target: { value: 'Europe/Tallinn' },
    });

    expect(
      screen.getByTestId('timezone-select').querySelectorAll('option').length
    ).toBe(allOptions);
  });

  it('should not render the timezone picker for an on-demand schedule', async () => {
    await renderComponent({
      value: '',
      timezone: 'Europe/Tallinn',
      onTimezoneChange: jest.fn(),
    });

    expect(screen.queryByTestId('timezone-select')).not.toBeInTheDocument();
  });
});
