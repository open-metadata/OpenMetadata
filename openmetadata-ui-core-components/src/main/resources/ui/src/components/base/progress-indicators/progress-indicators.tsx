import type { HTMLAttributes } from 'react';
import { cx } from '@/utils/cx';

export interface ProgressBarProps
  extends Pick<
    HTMLAttributes<HTMLDivElement>,
    'aria-label' | 'aria-labelledby' | 'aria-valuetext'
  > {
  /**
   * The current value of the progress bar.
   */
  value: number;
  /**
   * Optional value the bar is expected to reach, drawn as a lighter segment
   * from `value` up to it. Ignored when it is not above `value`. Describe both
   * values for assistive technology with `aria-valuetext`.
   */
  projectedValue?: number;
  /** Chart-series color; omitted bars use the semantic brand color. */
  color?: string;
  /**
   * The minimum value of the progress bar.
   * @default 0
   */
  min?: number;
  /**
   * The maximum value of the progress bar.
   * @default 100
   */
  max?: number;
  /**
   * Optional additional CSS class names for the progress bar container.
   */
  className?: string;
  /**
   * Optional additional CSS class names for the progress bar indicator element.
   */
  progressClassName?: string;
  /**
   * Optional function to format the displayed value.
   * It receives the raw value and the calculated percentage.
   */
  valueFormatter?: (
    value: number,
    valueInPercentage: number
  ) => string | number;
}

/**
 * A basic progress bar component.
 */
export const ProgressBarBase = ({
  value,
  projectedValue,
  color,
  min = 0,
  max = 100,
  className,
  progressClassName,
  'aria-label': ariaLabel,
  'aria-labelledby': ariaLabelledBy,
  'aria-valuetext': ariaValueText,
}: ProgressBarProps) => {
  const toPercentage = (v: number) => ((v - min) * 100) / (max - min);
  const percentage = toPercentage(value);
  const hasProjection = projectedValue !== undefined && projectedValue > value;

  return (
    <div
      aria-label={ariaLabel}
      aria-labelledby={ariaLabelledBy}
      aria-valuemax={max}
      aria-valuemin={min}
      aria-valuenow={value}
      aria-valuetext={ariaValueText}
      className={cx(
        'tw:relative tw:h-2 tw:w-full tw:overflow-hidden tw:rounded-md tw:bg-quaternary',
        className
      )}
      role="progressbar">
      {hasProjection && (
        <div
          className={cx(
            'tw:absolute tw:inset-0 tw:rounded-md tw:bg-fg-brand-primary tw:opacity-30 tw:transition tw:duration-75 tw:ease-linear',
            progressClassName
          )}
          data-testid="progress-bar-projection"
          style={{
            backgroundColor: color,
            transform: `translateX(-${100 - toPercentage(projectedValue)}%)`,
          }}
        />
      )}
      <div
        // Use transform instead of width to avoid layout thrashing (and for smoother animation)
        className={cx(
          'tw:relative tw:size-full tw:rounded-md tw:bg-fg-brand-primary tw:transition tw:duration-75 tw:ease-linear',
          progressClassName
        )}
        style={{
          backgroundColor: color,
          transform: `translateX(-${100 - percentage}%)`,
        }}
      />
    </div>
  );
};

type ProgressBarLabelPosition =
  | 'right'
  | 'bottom'
  | 'top-floating'
  | 'bottom-floating';

export interface ProgressIndicatorWithTextProps extends ProgressBarProps {
  /**
   * Specifies the layout of the text relative to the progress bar.
   * - `right`: Text is displayed to the right of the progress bar.
   * - `bottom`: Text is displayed below the progress bar, aligned to the right.
   * - `top-floating`: Text is displayed in a floating tooltip above the progress indicator.
   * - `bottom-floating`: Text is displayed in a floating tooltip below the progress indicator.
   */
  labelPosition?: ProgressBarLabelPosition;
}

/**
 * A progress bar component that displays the value text in various configurable layouts.
 */
export const ProgressBar = ({
  value,
  projectedValue,
  color,
  min = 0,
  max = 100,
  valueFormatter,
  labelPosition,
  className,
  progressClassName,
  'aria-label': ariaLabel,
  'aria-labelledby': ariaLabelledBy,
  'aria-valuetext': ariaValueText,
}: ProgressIndicatorWithTextProps) => {
  const percentage = ((value - min) * 100) / (max - min);
  const formattedValue = valueFormatter
    ? valueFormatter(value, percentage)
    : `${percentage.toFixed(0)}%`; // Default to rounded percentage

  const baseProgressBar = (
    <ProgressBarBase
      aria-label={ariaLabel}
      aria-labelledby={ariaLabelledBy}
      aria-valuetext={ariaValueText}
      className={className}
      color={color}
      max={max}
      min={min}
      progressClassName={progressClassName}
      projectedValue={projectedValue}
      value={value}
    />
  );

  switch (labelPosition) {
    case 'right':
      return (
        <div className="tw:flex tw:items-center tw:gap-3">
          {baseProgressBar}
          <span className="tw:shrink-0 tw:text-sm tw:font-medium tw:text-secondary tw:tabular-nums">
            {formattedValue}
          </span>
        </div>
      );
    case 'bottom':
      return (
        <div className="tw:flex tw:flex-col tw:items-end tw:gap-2">
          {baseProgressBar}
          <span className="tw:text-sm tw:font-medium tw:text-secondary tw:tabular-nums">
            {formattedValue}
          </span>
        </div>
      );
    case 'top-floating':
      return (
        <div className="tw:relative tw:flex tw:flex-col tw:items-end tw:gap-2">
          {baseProgressBar}
          <div
            className="tw:absolute tw:-top-2 tw:-translate-x-1/2 tw:-translate-y-full tw:rounded-lg tw:bg-primary_alt tw:px-3 tw:py-2 tw:shadow-lg tw:outline-1 tw:outline-secondary_alt"
            style={{ left: `${percentage}%` }}>
            <div className="tw:text-xs tw:font-semibold tw:text-secondary tw:tabular-nums">
              {formattedValue}
            </div>
          </div>
        </div>
      );
    case 'bottom-floating':
      return (
        <div className="tw:relative tw:flex tw:flex-col tw:items-end tw:gap-2">
          {baseProgressBar}
          <div
            className="tw:absolute tw:-bottom-2 tw:-translate-x-1/2 tw:translate-y-full tw:rounded-lg tw:bg-primary_alt tw:px-3 tw:py-2 tw:shadow-lg tw:outline-1 tw:outline-secondary_alt"
            style={{ left: `${percentage}%` }}>
            <div className="tw:text-xs tw:font-semibold tw:text-secondary">
              {formattedValue}
            </div>
          </div>
        </div>
      );
    default:
      // Fallback or default case, could render the basic progress bar or throw an error
      return baseProgressBar;
  }
};
