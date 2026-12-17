import { Tooltip } from '@/components/base/tooltip/tooltip';
import { Dot } from '@/components/foundations/dot-icon';
import { cx } from '@/utils/cx';
import { XClose } from '../../../icons';
import type {
  CSSProperties,
  HTMLAttributes,
  KeyboardEventHandler,
  MouseEventHandler,
  ReactNode,
} from 'react';
import type { Placement } from 'react-aria';
import { Link as AriaLink } from 'react-aria-components';
import type {
  BadgeColors,
  BadgeTypeToColorMap,
  BadgeTypes,
  FlagTypes,
  IconComponentType,
  Sizes,
} from './badge-types';
import { badgeTypes } from './badge-types';

export const filledColors: Record<
  BadgeColors,
  { root: string; addon: string; addonButton: string }
> = {
  gray: {
    root: 'tw:bg-utility-gray-50 tw:text-utility-gray-700 tw:outline-utility-gray-200',
    addon: 'tw:text-utility-gray-500',
    addonButton:
      'tw:hover:bg-utility-gray-100 tw:text-utility-gray-500 tw:hover:text-utility-gray-600',
  },
  brand: {
    root: 'tw:bg-utility-brand-50 tw:text-utility-brand-700 tw:outline-utility-brand-200',
    addon: 'tw:text-utility-brand-500',
    addonButton:
      'tw:hover:bg-utility-brand-100 tw:text-utility-brand-400 tw:hover:text-utility-brand-500',
  },
  error: {
    root: 'tw:bg-utility-error-50 tw:text-utility-error-700 tw:outline-utility-error-200',
    addon: 'tw:text-utility-error-500',
    addonButton:
      'tw:hover:bg-utility-error-100 tw:text-utility-error-400 tw:hover:text-utility-error-500',
  },
  warning: {
    root: 'tw:bg-utility-warning-50 tw:text-utility-warning-700 tw:outline-utility-warning-200',
    addon: 'tw:text-utility-warning-500',
    addonButton:
      'tw:hover:bg-utility-warning-100 tw:text-utility-warning-400 tw:hover:text-utility-warning-500',
  },
  success: {
    root: 'tw:bg-utility-success-50 tw:text-utility-success-700 tw:outline-utility-success-200',
    addon: 'tw:text-utility-success-500',
    addonButton:
      'tw:hover:bg-utility-success-100 tw:text-utility-success-400 tw:hover:text-utility-success-500',
  },
  'gray-blue': {
    root: 'tw:bg-utility-gray-blue-50 tw:text-utility-gray-blue-700 tw:outline-utility-gray-blue-200',
    addon: 'tw:text-utility-gray-blue-500',
    addonButton:
      'tw:hover:bg-utility-gray-blue-100 tw:text-utility-gray-blue-400 tw:hover:text-utility-gray-blue-500',
  },
  'blue-light': {
    root: 'tw:bg-utility-blue-light-50 tw:text-utility-blue-light-700 tw:outline-utility-blue-light-200',
    addon: 'tw:text-utility-blue-light-500',
    addonButton:
      'tw:hover:bg-utility-blue-light-100 tw:text-utility-blue-light-400 tw:hover:text-utility-blue-light-500',
  },
  blue: {
    root: 'tw:bg-utility-blue-50 tw:text-utility-blue-700 tw:outline-utility-blue-200',
    addon: 'tw:text-utility-blue-500',
    addonButton:
      'tw:hover:bg-utility-blue-100 tw:text-utility-blue-400 tw:hover:text-utility-blue-500',
  },
  indigo: {
    root: 'tw:bg-utility-indigo-50 tw:text-utility-indigo-700 tw:outline-utility-indigo-200',
    addon: 'tw:text-utility-indigo-500',
    addonButton:
      'tw:hover:bg-utility-indigo-100 tw:text-utility-indigo-400 tw:hover:text-utility-indigo-500',
  },
  purple: {
    root: 'tw:bg-utility-purple-50 tw:text-utility-purple-700 tw:outline-utility-purple-200',
    addon: 'tw:text-utility-purple-500',
    addonButton:
      'tw:hover:bg-utility-purple-100 tw:text-utility-purple-400 tw:hover:text-utility-purple-500',
  },
  pink: {
    root: 'tw:bg-utility-pink-50 tw:text-utility-pink-700 tw:outline-utility-pink-200',
    addon: 'tw:text-utility-pink-500',
    addonButton:
      'tw:hover:bg-utility-pink-100 tw:text-utility-pink-400 tw:hover:text-utility-pink-500',
  },
  orange: {
    root: 'tw:bg-utility-orange-50 tw:text-utility-orange-700 tw:outline-utility-orange-200',
    addon: 'tw:text-utility-orange-500',
    addonButton:
      'tw:hover:bg-utility-orange-100 tw:text-utility-orange-400 tw:hover:text-utility-orange-500',
  },
  'blue-dark': {
    root: 'tw:bg-utility-blue-dark-50 tw:text-utility-gray-700 tw:outline-utility-gray-blue-200',
    addon: 'tw:text-utility-gray-700',
    addonButton:
      'tw:hover:bg-utility-blue-dark-100 tw:text-utility-gray-700 tw:hover:text-utility-blue-dark-500',
  },
};

const addonOnlyColors = Object.fromEntries(
  Object.entries(filledColors).map(([key, value]) => [
    key,
    { root: '', addon: value.addon },
  ])
) as Record<BadgeColors, { root: string; addon: string }>;

// Status colors use their semantic `bg-*-solid` roles; the rest use the
// theme-aware `utility-*-600` step. Both carry light and dark values.
const solidColors: Record<BadgeColors, string> = {
  gray: 'tw:bg-utility-gray-600',
  brand: 'tw:bg-brand-solid',
  error: 'tw:bg-error-solid',
  warning: 'tw:bg-warning-solid',
  success: 'tw:bg-success-solid',
  'gray-blue': 'tw:bg-utility-gray-blue-600',
  'blue-light': 'tw:bg-utility-blue-light-600',
  blue: 'tw:bg-utility-blue-600',
  indigo: 'tw:bg-utility-indigo-600',
  purple: 'tw:bg-utility-purple-600',
  pink: 'tw:bg-utility-pink-600',
  orange: 'tw:bg-utility-orange-600',
  'blue-dark': 'tw:bg-utility-blue-dark-600',
};

const withPillTypes = {
  [badgeTypes.pillColor]: {
    common:
      'tw:size-max tw:flex tw:items-center tw:whitespace-nowrap tw:rounded-full',
    styles: filledColors,
  },
  [badgeTypes.badgeColor]: {
    common:
      'tw:size-max tw:flex tw:items-center tw:whitespace-nowrap tw:rounded-md',
    styles: filledColors,
  },
  [badgeTypes.badgeModern]: {
    common:
      'tw:size-max tw:flex tw:items-center tw:whitespace-nowrap tw:rounded-md tw:shadow-xs',
    styles: {
      gray: {
        root: 'tw:bg-surface tw:text-secondary tw:outline-subtle',
        addon: 'tw:text-utility-gray-500',
        addonButton:
          'tw:hover:bg-utility-gray-100 tw:text-utility-gray-500 tw:hover:text-utility-gray-600',
      },
    },
  },
};

const withBadgeTypes = {
  [badgeTypes.pillColor]: {
    common:
      'tw:size-max tw:flex tw:items-center tw:whitespace-nowrap tw:rounded-full',
    styles: filledColors,
  },
  [badgeTypes.badgeColor]: {
    common:
      'tw:size-max tw:flex tw:items-center tw:whitespace-nowrap tw:rounded-md',
    styles: filledColors,
  },
  [badgeTypes.badgeModern]: {
    common:
      'tw:size-max tw:flex tw:items-center tw:whitespace-nowrap tw:rounded-md tw:bg-surface tw:text-secondary tw:outline-subtle tw:shadow-xs',
    styles: addonOnlyColors,
  },
};

export type BadgeColor<T extends BadgeTypes> = BadgeTypeToColorMap<
  typeof withPillTypes
>[T];

interface BadgeProps<T extends BadgeTypes>
  extends Omit<HTMLAttributes<HTMLSpanElement>, 'color' | 'style'> {
  type?: T;
  size?: Sizes;
  color?: BadgeColor<T>;
  children: ReactNode;
  className?: string;
  bordered?: boolean;
  /**
   * `solid` paints an opaque fill with on-solid text, for a badge laid over
   * imagery such as a count on an avatar, where the translucent dark-mode
   * tint of `tinted` lets the image show through.
   */
  variant?: 'tinted' | 'solid';
  style?: CSSProperties;
  'data-testid'?: string;
  /** Tooltip text shown on hover/focus */
  tooltip?: string;
  /** Placement of the tooltip relative to the badge */
  tooltipPlacement?: Placement;
  /**
   * When provided, the badge renders as a link to this URL instead of a
   * `<span>` — the entire visible badge (including padding) becomes the
   * clickable/focusable target, not just its children.
   */
  href?: string;
}

/**
 * **What it is:** a small non-interactive label. `BadgeWithDot` adds a status dot, `BadgeWithIcon`
 * an icon, `BadgeWithButton` a remove button.
 *
 * **Use for** status (`BadgeWithDot`), counts next to a title, categories and "Beta"/"Preview"
 * markers. **Don't use** for anything clickable — use `Button` or `Tag`.
 *
 * **Status colours:** `success` enabled/succeeded, `gray` paused/inactive, `error` failed,
 * `warning` needs attention, `brand` informational.
 *
 * **In AI mode:** `size="sm"` always; `type="pill-color"` for
 * status, `type="color"` for neutral labels; a count is `Badge color="gray" size="sm"` beside a
 * section title.
 *
 * **Typography:** `size="sm"` is 12px — always pass it (the default `md` is 14px). Never
 * `size="xs"` (10px).
 */
export const Badge = <T extends BadgeTypes>(props: BadgeProps<T>) => {
  const {
    type = 'pill-color',
    size = 'md',
    color = 'gray',
    bordered = true,
    variant = 'tinted',
    children,
    tooltip,
    tooltipPlacement = 'top',
    className,
    style,
    href,
    'data-testid': dataTestId,
    ...rest
  } = props;
  const colors = withPillTypes[type];
  const isSolid = variant === 'solid';
  const Component = href ? AriaLink : 'span';

  const pillSizes = {
    xs: 'tw:py-0.5 tw:px-1.5 tw:text-[10px] tw:leading-4',
    sm: 'tw:py-0.5 tw:px-2 tw:text-xs',
    md: 'tw:py-0.5 tw:px-2.5 tw:text-sm',
    lg: 'tw:py-1 tw:px-3 tw:text-sm',
  };
  const badgeSizes = {
    xs: 'tw:py-0.5 tw:px-1 tw:text-[10px] tw:leading-4',
    sm: 'tw:py-0.5 tw:px-1.5 tw:text-xs',
    md: 'tw:py-0.5 tw:px-2 tw:text-sm',
    lg: 'tw:py-1 tw:px-2.5 tw:text-sm tw:rounded-lg',
  };

  const sizes = {
    [badgeTypes.pillColor]: pillSizes,
    [badgeTypes.badgeColor]: badgeSizes,
    [badgeTypes.badgeModern]: badgeSizes,
  };

  const badge = (
    <Component
      {...(rest as object)}
      // `href` only exists on `AriaLink`'s props — `Component` is `'span' |
      // typeof AriaLink`, so TS can't narrow which one applies here; safe
      // since `href` is only ever set when `Component` is `AriaLink`.
      className={cx(
        colors.common,
        // Never wider than its container: a long label truncates instead of spilling out of it.
        'tw:max-w-full',
        sizes[type][size],
        isSolid
          ? cx(solidColors[color as BadgeColors], 'tw:text-primary_on-brand')
          : colors.styles[color].root,
        bordered && !isSolid && 'tw:outline-1 tw:-outline-offset-1',
        // A linked badge must look identical to a non-linked one: no underline,
        // and the color root's text class sets its color. `tw:text-inherit` here
        // would win the tailwind-merge conflict and drop that color.
        href && 'tw:no-underline',
        // As a link it is a Tab stop, so keyboard focus must show.
        href &&
          'tw:focus-visible:outline-2 tw:focus-visible:outline-offset-2 tw:focus-visible:outline-focus-ring',
        className
      )}
      data-testid={dataTestId}
      href={href as never}
      style={style}>
      {typeof children === 'string' ? (
        <span className="tw:min-w-0 tw:truncate">{children}</span>
      ) : (
        children
      )}
    </Component>
  );

  if (tooltip) {
    return (
      // A badge is decorative: a span trigger keeps it out of the tab order and
      // never nests a button inside a clickable parent. min-w-0/max-w-full let
      // the trigger shrink with the row so a long label still truncates; w-fit stops a
      // flex-column parent stretching it, which centred the tooltip on the row.
      <Tooltip
        excludeTriggerFromTabOrder
        placement={tooltipPlacement}
        title={tooltip}
        triggerClassName="tw:inline-flex tw:w-fit tw:min-w-0 tw:max-w-full">
        {badge}
      </Tooltip>
    );
  }

  return badge;
};

interface BadgeWithDotProps<T extends BadgeTypes> {
  type?: T;
  size?: Sizes;
  color?: BadgeTypeToColorMap<typeof withBadgeTypes>[T];
  bordered?: boolean;
  className?: string;
  children: ReactNode;
}

export const BadgeWithDot = <T extends BadgeTypes>(
  props: BadgeWithDotProps<T>
) => {
  const {
    size = 'md',
    color = 'gray',
    type = 'pill-color',
    bordered = true,
    className,
    children,
  } = props;

  const colors = withBadgeTypes[type];

  const pillSizes = {
    xs: 'tw:gap-0.5 tw:py-0.5 tw:pl-1 tw:pr-1.5 tw:text-[10px] tw:leading-4',
    sm: 'tw:gap-1 tw:py-0.5 tw:pl-1.5 tw:pr-2 tw:text-xs',
    md: 'tw:gap-1.5 tw:py-0.5 tw:pl-2 tw:pr-2.5 tw:text-sm',
    lg: 'tw:gap-1.5 tw:py-1 tw:pl-2.5 tw:pr-3 tw:text-sm',
  };

  const badgeSizes = {
    xs: 'tw:gap-0.5 tw:py-0.5 tw:px-1 tw:text-[10px] tw:leading-4',
    sm: 'tw:gap-1 tw:py-0.5 tw:px-1.5 tw:text-xs',
    md: 'tw:gap-1.5 tw:py-0.5 tw:px-2 tw:text-sm',
    lg: 'tw:gap-1.5 tw:py-1 tw:px-2.5 tw:text-sm tw:rounded-lg',
  };

  const sizes = {
    [badgeTypes.pillColor]: pillSizes,
    [badgeTypes.badgeColor]: badgeSizes,
    [badgeTypes.badgeModern]: badgeSizes,
  };

  return (
    <span
      className={cx(
        colors.common,
        sizes[type][size],
        colors.styles[color].root,
        bordered && 'tw:outline-1 tw:-outline-offset-1',
        className
      )}>
      <Dot className={colors.styles[color].addon} size="sm" />
      {children}
    </span>
  );
};

interface BadgeWithIconProps<T extends BadgeTypes> {
  type?: T;
  size?: Sizes;
  color?: BadgeTypeToColorMap<typeof withBadgeTypes>[T];
  iconLeading?: IconComponentType;
  iconTrailing?: IconComponentType;
  children: ReactNode;
  bordered?: boolean;
  className?: string;
}

export const BadgeWithIcon = <T extends BadgeTypes>(
  props: BadgeWithIconProps<T>
) => {
  const {
    size = 'md',
    color = 'gray',
    type = 'pill-color',
    bordered = true,
    iconLeading: IconLeading,
    iconTrailing: IconTrailing,
    children,
    className,
  } = props;

  const colors = withBadgeTypes[type];

  const icon = IconLeading ? 'leading' : 'trailing';

  const pillSizes = {
    xs: {
      trailing:
        'tw:gap-0.5 tw:py-0.5 tw:pl-1.5 tw:pr-1 tw:text-[10px] tw:leading-4 tw:font-medium',
      leading:
        'tw:gap-0.5 tw:py-0.5 tw:pr-1.5 tw:pl-1 tw:text-[10px] tw:leading-4 tw:font-medium',
    },
    sm: {
      trailing:
        'tw:gap-0.5 tw:py-0.5 tw:pl-2 tw:pr-1.5 tw:text-xs tw:font-medium',
      leading:
        'tw:gap-0.5 tw:py-0.5 tw:pr-2 tw:pl-1.5 tw:text-xs tw:font-medium',
    },
    md: {
      trailing:
        'tw:gap-1 tw:py-0.5 tw:pl-2.5 tw:pr-2 tw:text-sm tw:font-medium',
      leading: 'tw:gap-1 tw:py-0.5 tw:pr-2.5 tw:pl-2 tw:text-sm tw:font-medium',
    },
    lg: {
      trailing: 'tw:gap-1 tw:py-1 tw:pl-3 tw:pr-2.5 tw:text-sm tw:font-medium',
      leading: 'tw:gap-1 tw:py-1 tw:pr-3 tw:pl-2.5 tw:text-sm tw:font-medium',
    },
  };
  const badgeSizes = {
    xs: {
      trailing:
        'tw:gap-0.5 tw:py-0.5 tw:pl-1.5 tw:pr-1 tw:text-[10px] tw:leading-4 tw:font-medium',
      leading:
        'tw:gap-0.5 tw:py-0.5 tw:pr-1.5 tw:pl-1 tw:text-[10px] tw:leading-4 tw:font-medium',
    },
    sm: {
      trailing:
        'tw:gap-0.5 tw:py-0.5 tw:pl-2 tw:pr-1.5 tw:text-xs tw:font-medium',
      leading:
        'tw:gap-0.5 tw:py-0.5 tw:pr-2 tw:pl-1.5 tw:text-xs tw:font-medium',
    },
    md: {
      trailing:
        'tw:gap-1 tw:py-0.5 tw:pl-2 tw:pr-1.5 tw:text-sm tw:font-medium',
      leading: 'tw:gap-1 tw:py-0.5 tw:pr-2 tw:pl-1.5 tw:text-sm tw:font-medium',
    },
    lg: {
      trailing:
        'tw:gap-1 tw:py-1 tw:pl-2.5 tw:pr-2 tw:text-sm tw:font-medium tw:rounded-lg',
      leading:
        'tw:gap-1 tw:py-1 tw:pr-2.5 tw:pl-2 tw:text-sm tw:font-medium tw:rounded-lg',
    },
  };

  const sizes = {
    [badgeTypes.pillColor]: pillSizes,
    [badgeTypes.badgeColor]: badgeSizes,
    [badgeTypes.badgeModern]: badgeSizes,
  };

  return (
    <span
      className={cx(
        colors.common,
        sizes[type][size][icon],
        colors.styles[color].root,
        bordered && 'tw:outline-1 tw:-outline-offset-1',
        className
      )}>
      {IconLeading && (
        <IconLeading
          className={cx(colors.styles[color].addon, 'tw:size-3 tw:stroke-3')}
        />
      )}
      {children}
      {IconTrailing && (
        <IconTrailing
          className={cx(colors.styles[color].addon, 'tw:size-3 tw:stroke-3')}
        />
      )}
    </span>
  );
};

interface BadgeWithFlagProps<T extends BadgeTypes> {
  type?: T;
  size?: Sizes;
  flag?: FlagTypes;
  color?: BadgeTypeToColorMap<typeof withPillTypes>[T];
  bordered?: boolean;
  children: ReactNode;
}

export const BadgeWithFlag = <T extends BadgeTypes>(
  props: BadgeWithFlagProps<T>
) => {
  const {
    size = 'md',
    color = 'gray',
    flag = 'AU',
    type = 'pill-color',
    bordered = true,
    children,
  } = props;

  const colors = withPillTypes[type];

  const pillSizes = {
    xs: 'tw:gap-0.5 tw:py-0.5 tw:pl-0.5 tw:pr-1.5 tw:text-[10px] tw:leading-4 tw:font-medium',
    sm: 'tw:gap-1 tw:py-0.5 tw:pl-0.75 tw:pr-2 tw:text-xs tw:font-medium',
    md: 'tw:gap-1.5 tw:py-0.5 tw:pl-1 tw:pr-2.5 tw:text-sm tw:font-medium',
    lg: 'tw:gap-1.5 tw:py-1 tw:pl-1.5 tw:pr-3 tw:text-sm tw:font-medium',
  };
  const badgeSizes = {
    xs: 'tw:gap-0.5 tw:py-0.5 tw:pl-0.5 tw:pr-1 tw:text-[10px] tw:leading-4 tw:font-medium',
    sm: 'tw:gap-1 tw:py-0.5 tw:pl-1 tw:pr-1.5 tw:text-xs tw:font-medium',
    md: 'tw:gap-1.5 tw:py-0.5 tw:pl-1.5 tw:pr-2 tw:text-sm tw:font-medium',
    lg: 'tw:gap-1.5 tw:py-1 tw:pl-2 tw:pr-2.5 tw:text-sm tw:font-medium tw:rounded-lg',
  };

  const sizes = {
    [badgeTypes.pillColor]: pillSizes,
    [badgeTypes.badgeColor]: badgeSizes,
    [badgeTypes.badgeModern]: badgeSizes,
  };

  return (
    <span
      className={cx(
        colors.common,
        sizes[type][size],
        colors.styles[color].root,
        bordered && 'tw:outline-1 tw:-outline-offset-1'
      )}>
      <img
        alt={`${flag} flag`}
        className="tw:size-4 tw:max-w-none tw:rounded-full"
        src={`https://www.untitledui.com/images/flags/${flag}.svg`}
      />
      {children}
    </span>
  );
};

interface BadgeWithImageProps<T extends BadgeTypes> {
  type?: T;
  size?: Sizes;
  imgSrc: string;
  color?: BadgeTypeToColorMap<typeof withPillTypes>[T];
  bordered?: boolean;
  children: ReactNode;
}

export const BadgeWithImage = <T extends BadgeTypes>(
  props: BadgeWithImageProps<T>
) => {
  const {
    size = 'md',
    color = 'gray',
    type = 'pill-color',
    bordered = true,
    imgSrc,
    children,
  } = props;

  const colors = withPillTypes[type];

  const pillSizes = {
    xs: 'tw:gap-0.5 tw:py-0.5 tw:pl-0.5 tw:pr-1.5 tw:text-[10px] tw:leading-4 tw:font-medium',
    sm: 'tw:gap-1 tw:py-0.5 tw:pl-0.75 tw:pr-2 tw:text-xs tw:font-medium',
    md: 'tw:gap-1.5 tw:py-0.5 tw:pl-1 tw:pr-2.5 tw:text-sm tw:font-medium',
    lg: 'tw:gap-1.5 tw:py-1 tw:pl-1.5 tw:pr-3 tw:text-sm tw:font-medium',
  };
  const badgeSizes = {
    xs: 'tw:gap-0.5 tw:py-0.5 tw:pl-0.5 tw:pr-1 tw:text-[10px] tw:leading-4 tw:font-medium',
    sm: 'tw:gap-1 tw:py-0.5 tw:pl-1 tw:pr-1.5 tw:text-xs tw:font-medium',
    md: 'tw:gap-1.5 tw:py-0.5 tw:pl-1.5 tw:pr-2 tw:text-sm tw:font-medium',
    lg: 'tw:gap-1.5 tw:py-1 tw:pl-2 tw:pr-2.5 tw:text-sm tw:font-medium tw:rounded-lg',
  };

  const sizes = {
    [badgeTypes.pillColor]: pillSizes,
    [badgeTypes.badgeColor]: badgeSizes,
    [badgeTypes.badgeModern]: badgeSizes,
  };

  return (
    <span
      className={cx(
        colors.common,
        sizes[type][size],
        colors.styles[color].root,
        bordered && 'tw:outline-1 tw:-outline-offset-1'
      )}>
      <img
        alt="Badge"
        className="tw:size-4 tw:max-w-none tw:rounded-full"
        src={imgSrc}
      />
      {children}
    </span>
  );
};

interface BadgeWithButtonProps<T extends BadgeTypes>
  extends Omit<HTMLAttributes<HTMLSpanElement>, 'color' | 'style' | 'onClick'> {
  type?: T;
  size?: Sizes;
  icon?: IconComponentType;
  color?: BadgeTypeToColorMap<typeof withPillTypes>[T];
  bordered?: boolean;
  children: ReactNode;
  className?: string;
  style?: CSSProperties;
  /**
   * The label for the button.
   */
  buttonLabel?: string;
  /**
   * The click event handler for the button.
   */
  onButtonClick?: MouseEventHandler<HTMLButtonElement>;
  /**
   * The keydown event handler for the button.
   */
  onButtonKeyDown?: KeyboardEventHandler<HTMLButtonElement>;
  /**
   * Whether the button is disabled.
   */
  isDisabled?: boolean;
  'data-testid'?: string;
  /**
   * The data-testid for the button.
   */
  buttonTestId?: string;
  /** Tooltip text shown on hover/focus */
  tooltip?: string;
  /** Placement of the tooltip relative to the badge */
  tooltipPlacement?: Placement;
}

export const BadgeWithButton = <T extends BadgeTypes>(
  props: BadgeWithButtonProps<T>
) => {
  const {
    size = 'md',
    color = 'gray',
    type = 'pill-color',
    bordered = true,
    icon: Icon = XClose,
    buttonLabel,
    buttonTestId,
    children,
    isDisabled,
    onButtonClick,
    onButtonKeyDown,
    tooltip,
    tooltipPlacement = 'top',
    className,
    style,
    'data-testid': dataTestId,
    ...rest
  } = props;

  const colors = withPillTypes[type];

  const pillSizes = {
    xs: 'tw:gap-0.5 tw:py-0.5 tw:pl-1.5 tw:pr-0.5 tw:text-[10px] tw:leading-4 tw:font-medium',
    sm: 'tw:gap-0.5 tw:py-0.5 tw:pl-2 tw:pr-0.75 tw:text-xs tw:font-medium',
    md: 'tw:gap-0.5 tw:py-0.5 tw:pl-2.5 tw:pr-1 tw:text-sm tw:font-medium',
    lg: 'tw:gap-0.5 tw:py-1 tw:pl-3 tw:pr-1.5 tw:text-sm tw:font-medium',
  };
  const badgeSizes = {
    xs: 'tw:gap-0.5 tw:py-0.5 tw:pl-1 tw:pr-0.5 tw:text-[10px] tw:leading-4 tw:font-medium',
    sm: 'tw:gap-0.5 tw:py-0.5 tw:pl-1.5 tw:pr-0.75 tw:text-xs tw:font-medium',
    md: 'tw:gap-0.5 tw:py-0.5 tw:pl-2 tw:pr-1 tw:text-sm tw:font-medium',
    lg: 'tw:gap-0.5 tw:py-1 tw:pl-2.5 tw:pr-1.5 tw:text-sm tw:font-medium tw:rounded-lg',
  };

  const sizes = {
    [badgeTypes.pillColor]: pillSizes,
    [badgeTypes.badgeColor]: badgeSizes,
    [badgeTypes.badgeModern]: badgeSizes,
  };

  // The tooltip wraps only `children` (label/icon content), never the whole span —
  // the span also contains the delete <button>, and Tooltip must not wrap a
  // container whose children include an interactive element (see tooltip.tsx).
  const content = tooltip ? (
    <Tooltip placement={tooltipPlacement} title={tooltip}>
      <span className="tw:contents">{children}</span>
    </Tooltip>
  ) : (
    children
  );

  return (
    <span
      {...rest}
      className={cx(
        colors.common,
        sizes[type][size],
        colors.styles[color].root,
        bordered && 'tw:outline-1 tw:-outline-offset-1',
        className
      )}
      data-testid={dataTestId}
      style={style}>
      {content}
      <button
        aria-label={buttonLabel}
        className={cx(
          'tw:flex tw:items-center tw:justify-center tw:p-0.5 tw:outline-focus-ring tw:transition tw:duration-100 tw:ease-linear tw:focus-visible:outline-2',
          isDisabled
            ? 'tw:cursor-not-allowed tw:opacity-50'
            : 'tw:cursor-pointer',
          colors.styles[color].addonButton,
          type === 'pill-color' ? 'tw:rounded-full' : 'tw:rounded-[3px]'
        )}
        data-testid={buttonTestId}
        disabled={isDisabled}
        type="button"
        onClick={onButtonClick}
        onKeyDown={onButtonKeyDown}>
        <Icon className="tw:p-[0.5px] tw:transition-inherit-all" size={16} />
      </button>
    </span>
  );
};

interface BadgeIconProps<T extends BadgeTypes> {
  type?: T;
  size?: Sizes;
  icon: IconComponentType;
  color?: BadgeTypeToColorMap<typeof withPillTypes>[T];
  bordered?: boolean;
  children?: ReactNode;
}

export const BadgeIcon = <T extends BadgeTypes>(props: BadgeIconProps<T>) => {
  const {
    size = 'md',
    color = 'gray',
    type = 'pill-color',
    bordered = true,
    icon: Icon,
  } = props;

  const colors = withPillTypes[type];

  const pillSizes = {
    xs: 'tw:p-1',
    sm: 'tw:p-1.25',
    md: 'tw:p-1.5',
    lg: 'tw:p-2',
  };

  const badgeSizes = {
    xs: 'tw:p-1',
    sm: 'tw:p-1.25',
    md: 'tw:p-1.5',
    lg: 'tw:p-2 tw:rounded-lg',
  };

  const sizes = {
    [badgeTypes.pillColor]: pillSizes,
    [badgeTypes.badgeColor]: badgeSizes,
    [badgeTypes.badgeModern]: badgeSizes,
  };

  return (
    <span
      className={cx(
        colors.common,
        sizes[type][size],
        colors.styles[color].root,
        bordered && 'tw:outline-1 tw:-outline-offset-1'
      )}>
      <Icon
        className={cx('tw:size-3 tw:stroke-[3px]', colors.styles[color].addon)}
      />
    </span>
  );
};
