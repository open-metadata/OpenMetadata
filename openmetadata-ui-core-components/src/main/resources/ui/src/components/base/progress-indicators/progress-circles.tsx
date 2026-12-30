import { cx as clx, sortCx } from '@/utils/cx';

interface ProgressBarProps {
  /** Names the progress bar when no visible label does. */
  'aria-label'?: string;
  value: number;
  min?: number;
  max?: number;
  size: 'xxs' | 'xs' | 'sm' | 'md' | 'lg';
  label?: string;
  /** Status colors belong to the data, independently of the default brand treatment. */
  color?: 'brand' | 'success' | 'error' | 'warning' | 'purple';
  valueFormatter?: (
    value: number,
    valueInPercentage: number
  ) => string | number;
}

const colors = sortCx({
  brand: { stroke: 'tw:stroke-fg-brand-primary', text: 'tw:text-primary' },
  success: {
    stroke: 'tw:stroke-fg-success-primary',
    text: 'tw:text-success-primary',
  },
  error: {
    stroke: 'tw:stroke-fg-error-primary',
    text: 'tw:text-error-primary',
  },
  warning: {
    stroke: 'tw:stroke-fg-warning-primary',
    text: 'tw:text-warning-primary',
  },
  purple: {
    stroke: 'tw:stroke-utility-purple-500',
    text: 'tw:text-utility-purple-500',
  },
});

const sizes = sortCx({
  xxs: {
    strokeWidth: 6,
    radius: 29,
    valueClass: 'tw:text-sm tw:font-semibold tw:text-primary',
    labelClass: 'tw:text-xs tw:font-medium tw:text-tertiary',
    halfCircleTextPosition: 'tw:absolute tw:bottom-0.5 tw:text-center',
  },
  xs: {
    strokeWidth: 16,
    radius: 72,
    valueClass: 'tw:text-display-xs tw:font-semibold tw:text-primary',
    labelClass: 'tw:text-xs tw:font-medium tw:text-tertiary',
    halfCircleTextPosition: 'tw:absolute tw:bottom-0.5 tw:text-center',
  },
  sm: {
    strokeWidth: 20,
    radius: 90,
    valueClass: 'tw:text-display-sm tw:font-semibold tw:text-primary',
    labelClass: 'tw:text-xs tw:font-medium tw:text-tertiary',
    halfCircleTextPosition: 'tw:absolute tw:bottom-1 tw:text-center',
  },
  md: {
    strokeWidth: 24,
    radius: 108,
    valueClass: 'tw:text-display-md tw:font-semibold tw:text-primary',
    labelClass: 'tw:text-sm tw:font-medium tw:text-tertiary',
    halfCircleTextPosition: 'tw:absolute tw:bottom-1 tw:text-center',
  },
  lg: {
    strokeWidth: 28,
    radius: 126,
    valueClass: 'tw:text-display-lg tw:font-semibold tw:text-primary',
    labelClass: 'tw:text-sm tw:font-medium tw:text-tertiary',
    halfCircleTextPosition: 'tw:absolute tw:bottom-0 tw:text-center',
  },
});

export const ProgressBarCircle = ({
  'aria-label': ariaLabel,
  value,
  min = 0,
  max = 100,
  size,
  label,
  valueFormatter,
  color = 'brand',
}: ProgressBarProps) => {
  const percentage = Math.round(((value - min) * 100) / (max - min));

  const sizeConfig = sizes[size];

  const { strokeWidth, radius, valueClass, labelClass } = sizeConfig;

  const diameter = 2 * (radius + strokeWidth / 2);
  const width = diameter;
  const height = diameter;
  const viewBox = `0 0 ${width} ${height}`;
  const cx = diameter / 2;
  const cy = diameter / 2;

  const textPosition = label
    ? 'tw:absolute tw:text-center'
    : 'tw:absolute tw:text-primary';
  const strokeDashoffset = 100 - percentage;

  return (
    <div className="tw:flex tw:flex-col tw:items-center tw:gap-0.5">
      <div
        aria-label={ariaLabel}
        aria-valuemax={max}
        aria-valuemin={min}
        aria-valuenow={value}
        className="tw:relative tw:flex tw:w-max tw:items-center tw:justify-center"
        role="progressbar">
        <svg
          className="tw:-rotate-90"
          height={height}
          viewBox={viewBox}
          width={width}>
          {/* Background circle */}
          <circle
            className="tw:stroke-bg-quaternary"
            cx={cx}
            cy={cy}
            fill="none"
            pathLength="100"
            r={radius}
            strokeDasharray="100"
            strokeLinecap="round"
            strokeWidth={strokeWidth}
          />

          {/* Foreground circle */}
          <circle
            className={colors[color].stroke}
            cx={cx}
            cy={cy}
            fill="none"
            pathLength="100"
            r={radius}
            strokeDasharray="100"
            strokeDashoffset={strokeDashoffset}
            strokeLinecap="round"
            strokeWidth={strokeWidth}
          />
        </svg>
        {label && size !== 'xxs' ? (
          <div className="tw:absolute tw:text-center">
            <div className={labelClass}>{label}</div>
            <div className={clx(valueClass, colors[color].text)}>
              {valueFormatter
                ? valueFormatter(value, percentage)
                : `${percentage}%`}
            </div>
          </div>
        ) : (
          <span className={clx(textPosition, valueClass, colors[color].text)}>
            {valueFormatter
              ? valueFormatter(value, percentage)
              : `${percentage}%`}
          </span>
        )}
      </div>

      {label && size === 'xxs' && <div className={labelClass}>{label}</div>}
    </div>
  );
};

export const ProgressBarHalfCircle = ({
  value,
  color = 'brand',
  min = 0,
  max = 100,
  size,
  label,
  valueFormatter,
}: ProgressBarProps) => {
  const percentage = Math.round(((value - min) * 100) / (max - min));

  const sizeConfig = sizes[size];

  const {
    strokeWidth,
    radius,
    valueClass,
    labelClass,
    halfCircleTextPosition,
  } = sizeConfig;

  const width = 2 * (radius + strokeWidth / 2);
  const height = radius + strokeWidth;
  const viewBox = `0 0 ${width} ${height}`;
  const cx = '50%';
  const cy = radius + strokeWidth / 2;

  const strokeDashoffset = -50 - (100 - percentage) / 2;

  return (
    <div className="tw:flex tw:flex-col tw:items-center tw:gap-0.5">
      <div
        aria-valuemax={max}
        aria-valuemin={min}
        aria-valuenow={value}
        className="tw:relative tw:flex tw:w-max tw:items-center tw:justify-center"
        role="progressbar">
        <svg height={height} viewBox={viewBox} width={width}>
          {/* Background half-circle */}
          <circle
            className="tw:stroke-bg-quaternary"
            cx={cx}
            cy={cy}
            fill="none"
            pathLength="100"
            r={radius}
            strokeDasharray="100"
            strokeDashoffset="-50"
            strokeLinecap="round"
            strokeWidth={strokeWidth}
          />

          {/* Foreground half-circle */}
          <circle
            className={clx(
              'tw:origin-center tw:-scale-x-100',
              colors[color].stroke
            )}
            cx={cx}
            cy={cy}
            fill="none"
            pathLength="100"
            r={radius}
            strokeDasharray="100"
            strokeDashoffset={strokeDashoffset}
            strokeLinecap="round"
            strokeWidth={strokeWidth}
          />
        </svg>

        {label && size !== 'xxs' ? (
          <div className={halfCircleTextPosition}>
            <div className={labelClass}>{label}</div>
            <div className={clx(valueClass, colors[color].text)}>
              {valueFormatter
                ? valueFormatter(value, percentage)
                : `${percentage}%`}
            </div>
          </div>
        ) : (
          <span className={clx(halfCircleTextPosition, valueClass)}>
            {valueFormatter
              ? valueFormatter(value, percentage)
              : `${percentage}%`}
          </span>
        )}
      </div>

      {label && size === 'xxs' && <div className={labelClass}>{label}</div>}
    </div>
  );
};
