import { Tooltip } from '@/components/base/tooltip/tooltip';
import { cx, sortCx } from '@/utils/cx';
import { isReactComponent } from '@/utils/is-react-component';
import { borderAfter } from '@/utils/tailwindClasses';
import type {
  AnchorHTMLAttributes,
  ButtonHTMLAttributes,
  DetailedHTMLProps,
  FC,
  ReactNode,
} from 'react';
import { forwardRef, isValidElement } from 'react';
import type {
  ButtonProps as AriaButtonProps,
  LinkProps as AriaLinkProps,
} from 'react-aria-components';
import type { Placement } from 'react-aria';
import { Button as AriaButton, Link as AriaLink } from 'react-aria-components';

/** The spinner a loading button draws in place of its icon. */
export const ButtonLoadingIcon = ({ className }: { className?: string }) => (
  <svg
    className={className}
    data-icon="loading"
    fill="none"
    viewBox="0 0 20 20">
    {/* Background circle */}
    <circle
      className="tw:stroke-current tw:opacity-30"
      cx="10"
      cy="10"
      fill="none"
      r="8"
      strokeWidth="2"
    />
    {/* Spinning circle */}
    <circle
      className="tw:origin-center tw:animate-spin tw:stroke-current"
      cx="10"
      cy="10"
      fill="none"
      r="8"
      strokeDasharray="12.5 50"
      strokeLinecap="round"
      strokeWidth="2"
    />
  </svg>
);

export const styles = sortCx({
  common: {
    // A link button drops the button box by default; `boxed` keeps it.
    linkUnboxed: 'tw:justify-normal tw:rounded tw:p-0!',
    root: [
      'tw:group tw:relative tw:inline-flex tw:h-max tw:cursor-pointer tw:items-center tw:justify-center tw:whitespace-nowrap tw:transition tw:duration-100 tw:ease-linear tw:before:absolute',
      // When button is used within `InputGroup`
      'tw:in-data-input-wrapper:shadow-xs tw:in-data-input-wrapper:focus:!z-50 tw:in-data-input-wrapper:in-data-leading:-mr-px tw:in-data-input-wrapper:in-data-leading:rounded-r-none tw:in-data-input-wrapper:in-data-leading:before:rounded-r-none tw:in-data-input-wrapper:in-data-trailing:-ml-px tw:in-data-input-wrapper:in-data-trailing:rounded-l-none tw:in-data-input-wrapper:in-data-trailing:before:rounded-l-none',
      // Disabled styles. They skip `data-loading`: callers often pass
      // `isDisabled={loading}`, and the disabled palette must not cover the loading fill.
      'tw:disabled:not-data-loading:cursor-not-allowed tw:disabled:not-data-loading:text-fg-disabled',
      // The masked highlight fades the disabled border into dark surfaces.
      'tw:dark:disabled:not-data-loading:before:hidden tw:dark:disabled:not-data-loading:after:outline-disabled',
      // Icon styles
      'tw:disabled:not-data-loading:*:data-icon:text-fg-disabled_subtle',
      // Same as `icon` but for SSR icons that cannot be passed to the client as functions.
      'tw:*:data-icon:pointer-events-none tw:*:data-icon:size-5 tw:*:data-icon:shrink-0 tw:*:data-icon:transition-inherit-all',
      // Smaller frames scale the 20-grid glyph down; keep its drawn line weight.
      // `**` reaches shapes nested in `<g>`, which does not inherit vector-effect.
      'tw:*:data-icon:**:[vector-effect:non-scaling-stroke]',
    ].join(' '),
    focusOutline:
      'tw:outline-brand tw:focus-visible:outline-2 tw:focus-visible:outline-offset-2',
    icon: 'tw:pointer-events-none tw:size-5 tw:shrink-0 tw:transition-inherit-all',
  },
  // Heights and icon frames follow the Figma "Icons in buttons" spec
  // (ADR:2026-10-13-core-icons-and-buttons-follow-the-figma-icon-spec).
  // Leading and trailing icons share one frame per height: 16 at xs, 18 at
  // sm–lg, 20 at xl. At xs–lg the icon-only padding (also inside an
  // InputGroup) is 1px wider than text padding so the smaller frame keeps the
  // button height. The visible icon→label gap is 6px at every size, also
  // inside an InputGroup: `gap-1` plus the label's `px-0.5`; unboxed links
  // drop that padding, so `linkRoot` is `gap-1.5`. Icons draw in the middle 16
  // of 20 units, so the spec's fixed 2px frame padding needs svg padding on
  // smaller frames: 18 → 0.25px (14px glyph), 16 → 0.5px (12px).
  sizes: {
    // Compact — 28px; 16px icon frame.
    xs: {
      root: [
        'tw:gap-1 tw:rounded-md tw:px-2 tw:py-1.25 tw:text-xs tw:font-medium tw:before:rounded-[5px] tw:data-icon-only:p-1.5',
        'tw:in-data-input-wrapper:px-2.5 tw:in-data-input-wrapper:py-1.5 tw:in-data-input-wrapper:data-icon-only:p-1.75',
        'tw:*:data-icon:size-4 tw:*:data-icon:p-[0.5px]',
      ].join(' '),
      linkRoot: 'tw:gap-1.5',
    },
    // X-Small — 32px; 18px icon frame.
    sm: {
      root: [
        'tw:gap-1 tw:rounded-lg tw:px-3 tw:py-1.5 tw:text-sm tw:font-medium tw:before:rounded-[7px] tw:data-icon-only:p-1.75',
        'tw:*:data-icon:size-4.5 tw:*:data-icon:p-[0.25px]',
      ].join(' '),
      linkRoot: 'tw:gap-1.5',
    },
    // Small — 36px; 18px icon frame.
    md: {
      root: [
        'tw:gap-1 tw:rounded-lg tw:px-3 tw:py-2 tw:text-sm tw:font-medium tw:before:rounded-[7px] tw:data-icon-only:p-2.25',
        'tw:in-data-input-wrapper:px-3.5 tw:in-data-input-wrapper:py-2.5 tw:in-data-input-wrapper:data-icon-only:p-2.75',
        'tw:*:data-icon:size-4.5 tw:*:data-icon:p-[0.25px]',
      ].join(' '),
      linkRoot: 'tw:gap-1.5',
    },
    // Medium — 40px; 18px icon frame.
    lg: {
      root: [
        'tw:gap-1 tw:rounded-lg tw:px-3.5 tw:py-2.5 tw:text-sm tw:font-medium tw:before:rounded-[7px] tw:data-icon-only:p-2.75',
        'tw:in-data-input-wrapper:px-4 tw:in-data-input-wrapper:text-md tw:in-data-input-wrapper:data-icon-only:p-3.25',
        'tw:*:data-icon:size-4.5 tw:*:data-icon:p-[0.25px]',
      ].join(' '),
      linkRoot: 'tw:gap-1.5',
    },
    // Large — 44px; 20px icon frame.
    xl: {
      root: 'tw:gap-1 tw:rounded-lg tw:px-4 tw:py-2.5 tw:text-md tw:font-medium tw:before:rounded-[7px] tw:data-icon-only:p-3',
      linkRoot: 'tw:gap-1.5',
    },
  },

  colors: {
    primary: {
      root: [
        'tw:bg-brand-solid tw:text-white tw:shadow-xs-skeuomorphic tw:hover:bg-brand-solid_hover tw:data-loading:bg-brand-solid_hover',
        `${borderAfter} tw:after:outline-transparent`,
        // Inner border gradient
        'tw:before:absolute tw:before:inset-px tw:before:border tw:before:border-white/12 tw:before:mask-b-from-0%',
        // Disabled styles
        'tw:disabled:not-data-loading:bg-disabled tw:disabled:not-data-loading:shadow-xs tw:disabled:not-data-loading:after:outline-disabled_subtle',
        // Icon styles
        'tw:*:data-icon:text-white',
      ].join(' '),
    },
    secondary: {
      root: [
        'tw:bg-surface tw:text-secondary tw:shadow-xs-skeuomorphic tw:hover:bg-primary_hover tw:dark:hover:bg-raised tw:hover:text-secondary_hover tw:data-loading:bg-primary_hover tw:dark:data-loading:bg-raised',
        `${borderAfter} tw:after:outline-primary`,
        // Disabled styles
        'tw:dark:disabled:not-data-loading:bg-disabled tw:disabled:not-data-loading:shadow-xs tw:disabled:not-data-loading:after:outline-disabled_subtle',
        // Icon styles
        'tw:*:data-icon:text-utility-gray-500 tw:hover:*:data-icon:text-utility-gray-600',
      ].join(' '),
    },
    tertiary: {
      root: [
        'tw:text-tertiary tw:hover:bg-primary_hover tw:hover:text-tertiary_hover tw:data-loading:bg-primary_hover',
        // Icon styles
        'tw:*:data-icon:text-utility-gray-500 tw:hover:*:data-icon:text-utility-gray-600',
      ].join(' '),
    },
    'link-gray': {
      root: [
        'tw:text-tertiary tw:hover:text-tertiary_hover',
        // Inner text underline
        'tw:*:data-text:underline tw:*:data-text:decoration-transparent tw:*:data-text:underline-offset-2 tw:hover:*:data-text:decoration-current',
        // Icon styles
        'tw:*:data-icon:text-utility-gray-500 tw:hover:*:data-icon:text-utility-gray-600',
      ].join(' '),
    },
    // Primary text for a link that is the heading of a card (e.g. lineage node
    // titles), where link-gray's tertiary text washes out.
    'link-primary': {
      root: [
        'tw:text-primary tw:hover:text-secondary_hover',
        // Inner text underline
        'tw:*:data-text:underline tw:*:data-text:decoration-transparent tw:*:data-text:underline-offset-2 tw:hover:*:data-text:decoration-current',
        // Icon styles
        'tw:*:data-icon:text-fg-secondary tw:hover:*:data-icon:text-fg-secondary_hover',
      ].join(' '),
    },
    'link-color': {
      root: [
        // Dark keeps light frozen (brand-secondary) but flips to the blue link
        // tone (blue-300) per the dark-mode palette guideline — links are blue,
        // not the gray brand-secondary text step.
        'tw:text-brand-secondary tw:hover:text-brand-secondary_hover tw:dark:text-link tw:dark:hover:text-link-hover',
        // Inner text underline
        'tw:*:data-text:underline tw:*:data-text:decoration-transparent tw:*:data-text:underline-offset-2 tw:hover:*:data-text:decoration-current',
        // Icon styles
        'tw:*:data-icon:text-utility-brand-600 tw:hover:*:data-icon:text-utility-brand-700 tw:dark:*:data-icon:text-link tw:dark:hover:*:data-icon:text-link-hover',
        // A link sits in running text, so its leading icon takes the 18px frame.
        'tw:*:data-[icon=leading]:size-4.5 tw:*:data-[icon=leading]:p-[0.25px]',
      ].join(' '),
    },
    'primary-destructive': {
      root: [
        // Dark fill softened to 90% opacity per the palette guideline — scoped to
        // this button so the shared `bg-error-solid` token stays opaque for
        // badges, error FeaturedIcons, and other solid-error consumers.
        'tw:bg-error-solid tw:text-white tw:shadow-xs-skeuomorphic tw:outline-error tw:hover:bg-error-solid_hover tw:data-loading:bg-error-solid_hover tw:dark:bg-error-solid/90 tw:dark:hover:bg-error-solid_hover/90 tw:dark:data-loading:bg-error-solid_hover/90',
        `${borderAfter} tw:after:outline-transparent`,
        // Inner border gradient
        'tw:before:absolute tw:before:inset-px tw:before:border tw:before:border-white/12 tw:before:mask-b-from-0%',
        // Disabled styles
        'tw:disabled:not-data-loading:bg-disabled tw:disabled:not-data-loading:shadow-xs tw:disabled:not-data-loading:after:outline-disabled_subtle',
        // Icon styles
        'tw:*:data-icon:text-button-destructive-primary-icon tw:hover:*:data-icon:text-button-destructive-primary-icon_hover',
      ].join(' '),
    },
    'secondary-destructive': {
      root: [
        'tw:bg-surface tw:text-error-primary tw:shadow-xs-skeuomorphic tw:outline-error tw:hover:bg-error-primary tw:hover:text-error-primary_hover tw:data-loading:bg-error-primary',
        `${borderAfter} tw:after:outline-error_subtle`,
        // Disabled styles
        'tw:disabled:not-data-loading:bg-surface tw:dark:disabled:not-data-loading:bg-disabled tw:disabled:not-data-loading:shadow-xs tw:disabled:not-data-loading:after:outline-disabled_subtle',
        // Icon styles
        'tw:*:data-icon:text-fg-error-secondary tw:hover:*:data-icon:text-fg-error-primary',
      ].join(' '),
    },
    'tertiary-destructive': {
      root: [
        'tw:text-error-primary tw:outline-error tw:hover:bg-error-primary tw:hover:text-error-primary_hover tw:data-loading:bg-error-primary',
        // Icon styles
        'tw:*:data-icon:text-fg-error-secondary tw:hover:*:data-icon:text-fg-error-primary',
      ].join(' '),
    },
    'link-destructive': {
      root: [
        'tw:text-error-primary tw:outline-error tw:hover:text-error-primary_hover',
        // Inner text underline
        'tw:*:data-text:underline tw:*:data-text:decoration-transparent tw:*:data-text:underline-offset-2 tw:hover:*:data-text:decoration-current',
        // Icon styles
        'tw:*:data-icon:text-fg-error-secondary tw:hover:*:data-icon:text-fg-error-primary',
      ].join(' '),
    },
    'secondary-success': {
      root: [
        'tw:bg-surface tw:text-success-primary tw:shadow-xs-skeuomorphic',
        `${borderAfter} tw:after:outline-utility-success-300`,
        'tw:hover:bg-success-primary tw:hover:text-success-primary tw:data-loading:bg-success-primary',
        'tw:disabled:not-data-loading:bg-surface tw:dark:disabled:not-data-loading:bg-disabled tw:disabled:not-data-loading:shadow-xs tw:disabled:not-data-loading:after:outline-disabled_subtle',
        'tw:*:data-icon:text-success-primary',
      ].join(' '),
    },
    'secondary-warning': {
      root: [
        'tw:bg-surface tw:text-warning-primary tw:shadow-xs-skeuomorphic',
        `${borderAfter} tw:after:outline-utility-warning-300`,
        'tw:hover:bg-warning-primary tw:hover:text-warning-primary tw:data-loading:bg-warning-primary',
        'tw:disabled:not-data-loading:bg-surface tw:dark:disabled:not-data-loading:bg-disabled tw:disabled:not-data-loading:shadow-xs tw:disabled:not-data-loading:after:outline-disabled_subtle',
        'tw:*:data-icon:text-warning-primary',
      ].join(' '),
    },
    // Neutral text on a warning outline: the action inside a warning notice, which already
    // carries the colour, so the button only echoes it in its edge.
    'secondary-warning-outline': {
      root: [
        'tw:bg-surface tw:text-secondary tw:shadow-xs-skeuomorphic',
        `${borderAfter} tw:after:outline-utility-warning-300`,
        'tw:hover:bg-primary_hover tw:hover:text-secondary_hover tw:data-loading:bg-primary_hover',
        'tw:disabled:not-data-loading:bg-surface tw:dark:disabled:not-data-loading:bg-disabled tw:disabled:not-data-loading:shadow-xs tw:disabled:not-data-loading:after:outline-disabled_subtle',
        'tw:*:data-icon:text-utility-gray-500',
      ].join(' '),
    },
    'secondary-brand': {
      root: [
        'tw:bg-surface tw:text-brand-secondary tw:shadow-xs-skeuomorphic',
        `${borderAfter} tw:after:outline-brand`,
        'tw:hover:bg-brand-primary tw:hover:text-brand-secondary_hover tw:data-loading:bg-brand-primary',
        'tw:disabled:not-data-loading:bg-surface tw:dark:disabled:not-data-loading:bg-disabled tw:disabled:not-data-loading:shadow-xs tw:disabled:not-data-loading:after:outline-disabled_subtle',
        'tw:*:data-icon:text-brand-secondary',
      ].join(' '),
    },
  },
});

/**
 * Common props shared between button and anchor variants
 */
export interface CommonProps {
  /** Disables the button and shows a disabled state */
  isDisabled?: boolean;
  /** Shows a loading spinner and disables the button */
  isLoading?: boolean;
  /** The size variant of the button */
  size?: keyof typeof styles.sizes;
  /** The color variant of the button */
  color?: keyof typeof styles.colors;
  /** Icon component or element to show before the text */
  iconLeading?: FC<{ className?: string }> | ReactNode;
  /** Icon component or element to show after the text */
  iconTrailing?: FC<{ className?: string }> | ReactNode;
  /** Removes horizontal padding from the text content */
  noTextPadding?: boolean;
  /** When true, keeps the text visible during loading state */
  showTextWhileLoading?: boolean;
  /**
   * Keeps a `link-*` button's size padding, height and radius instead of
   * collapsing it to an inline text box, so it lines up with regular buttons
   * beside it (antd's `type="link"`).
   */
  boxed?: boolean;
  /** Fully rounded ends, for a button inside a pill-shaped notice or toolbar */
  pill?: boolean;
  /** Truncates the button text with an ellipsis when it overflows */
  ellipsis?: boolean;
  /**
   * Lets the text wrap onto more lines instead of staying on one, for link buttons whose label
   * is a sentence (a task title, an entity reference) that can be wider than its container.
   */
  wrap?: boolean;
  /** Omits the default focus outline when the surrounding UI intentionally does not use one */
  hideFocusOutline?: boolean;
  /** Tooltip text shown on hover/focus */
  tooltip?: string;
  /** Placement of the tooltip relative to the button */
  tooltipPlacement?: Placement;
}

/**
 * Props for the button variant (non-link)
 */
export interface ButtonProps
  extends CommonProps,
    DetailedHTMLProps<
      Omit<ButtonHTMLAttributes<HTMLButtonElement>, 'color' | 'slot'>,
      HTMLButtonElement
    > {
  /** Slot name for react-aria component */
  slot?: AriaButtonProps['slot'];
  /** Handler called when the button is pressed */
  onPress?: AriaButtonProps['onPress'];
  /** Handler called when a press interaction starts */
  onPressStart?: AriaButtonProps['onPressStart'];
  /** Handler called when a press interaction ends */
  onPressEnd?: AriaButtonProps['onPressEnd'];
  /** Handler called when the press state changes */
  onPressChange?: AriaButtonProps['onPressChange'];
  /** Handler called when a press is released over the target */
  onPressUp?: AriaButtonProps['onPressUp'];
  /** Whether to exclude the button from the sequential tab order */
  excludeFromTabOrder?: AriaButtonProps['excludeFromTabOrder'];
}

/**
 * Props for the link variant (anchor tag)
 */
interface LinkProps
  extends CommonProps,
    DetailedHTMLProps<
      Omit<AnchorHTMLAttributes<HTMLAnchorElement>, 'color'>,
      HTMLAnchorElement
    > {
  /** Options for the configured client side router. */
  routerOptions?: AriaLinkProps['routerOptions'];
}

/** Union type of button and link props */
export type Props = ButtonProps | LinkProps;

/**
 * **What it is:** every text button and link-styled action. `color` sets the emphasis, `size` the
 * height, `iconLeading`/`iconTrailing` an icon.
 *
 * **Use for** actions with a text label. **Don't use** for icon-only actions (`ButtonUtility`), for
 * a choice between options (`ButtonGroup`, `Tabs`), or for navigation inside text (a link).
 *
 * **Emphasis:** one `primary` per area (create, save, run); `secondary` for the others;
 * `tertiary` for low-emphasis actions in dense areas; `link-color` for "see all"/"view" links;
 * `*-destructive` for delete.
 *
 * **In AI mode:** `size="sm"` nearly everywhere; `size="md"` only for the create
 * button in a page header, to match the `md` search beside it. Most used: `secondary sm`,
 * `primary sm` with `iconLeading={Plus}`, `link-color sm` with `iconTrailing={ArrowRight}`.
 *
 * **Typography:** 14/500 at `sm`, `md`, `lg`. Avoid `xs` (12px) and `xl` (16px).
 *
 * **Compose with:** grouped in `Box gap={2}` or `gap={3}`, secondary before primary, in
 * `PageHeader actions`, `Dialog.Footer` and `Alert`.
 */
export const Button = forwardRef<HTMLButtonElement | HTMLAnchorElement, Props>(
  function Button(
    {
      size = 'md',
      color = 'primary',
      children,
      className,
      hideFocusOutline,
      noTextPadding,
      boxed,
      ellipsis,
      pill,
      wrap,
      iconLeading: IconLeading,
      iconTrailing: IconTrailing,
      isDisabled: disabled,
      isLoading: loading,
      showTextWhileLoading,
      tooltip,
      tooltipPlacement = 'top',
      ...otherProps
    }: Props,
    ref
  ) {
    const href = 'href' in otherProps ? otherProps.href : undefined;
    const Component = href ? AriaLink : AriaButton;

    // A count of 0 is a label too, so test for presence rather than truthiness.
    const hasText =
      children !== undefined &&
      children !== null &&
      children !== false &&
      children !== '';
    const isIcon = (IconLeading || IconTrailing) && !hasText;
    const isLinkType = [
      'link-gray',
      'link-primary',
      'link-color',
      'link-destructive',
    ].includes(color);
    const isUnboxedLink = isLinkType && !boxed;
    noTextPadding = isUnboxedLink || noTextPadding;

    let props = {};

    if (href) {
      props = {
        ...otherProps,

        href: disabled ? undefined : href,
      };
    } else {
      props = {
        ...otherProps,

        type: otherProps.type || 'button',
        isPending: loading,
      };
    }

    const button = (
      <Component
        // Lets app-wide anchor rules (hover underline and colour) skip buttons
        // rendered as links, which style their own states.
        data-button
        data-icon-only={isIcon ? true : undefined}
        data-loading={loading ? true : undefined}
        // `Component` is `typeof AriaButton | typeof AriaLink`, chosen at runtime by
        // `href`. TS can't narrow which branch applies here, so it wants a ref that
        // satisfies both `RefObject<HTMLButtonElement>` and `RefObject<HTMLAnchorElement>`
        // simultaneously (an intersection), which `ref`'s real type — a union — can never
        // satisfy. The cast is safe: at runtime the ref always lands on whichever concrete
        // DOM node `Component` actually renders.
        ref={ref as never}
        {...props}
        className={cx(
          styles.common.root,
          // A base reset also suppresses the native outline when React Aria's
          // data-focus-visible state is absent, such as a forced browser pseudo-state.
          hideFocusOutline ? 'tw:outline-none' : styles.common.focusOutline,
          styles.sizes[size].root,
          styles.colors[color].root,
          // link-color keeps its 18px leading frame at xs, where the size's
          // icon-only padding is sized for a 16px frame; this keeps it 28px
          // (30px inside an InputGroup). A trailing-only icon stays 16px.
          color === 'link-color' &&
            size === 'xs' &&
            IconLeading &&
            'tw:data-icon-only:p-1.25 tw:in-data-input-wrapper:data-icon-only:p-1.5',
          isUnboxedLink && styles.common.linkUnboxed,
          isUnboxedLink && styles.sizes[size].linkRoot,
          ellipsis && 'tw:min-w-0',
          pill && 'tw:rounded-full tw:before:rounded-full',
          wrap &&
            'tw:min-w-0 tw:justify-start tw:text-start tw:whitespace-normal',
          (loading || (href && (disabled || loading))) &&
            'tw:pointer-events-none',
          // If in `loading` state, hide everything except the loading icon
          // (and text if `showTextWhileLoading` is true).
          loading &&
            (showTextWhileLoading
              ? 'tw:[&>*:not([data-icon=loading]):not([data-text])]:hidden'
              : 'tw:[&>*:not([data-icon=loading])]:invisible'),
          className
        )}
        isDisabled={disabled}>
        {/* Leading icon */}
        {isValidElement(IconLeading) && IconLeading}
        {isReactComponent(IconLeading) && (
          <IconLeading className={styles.common.icon} data-icon="leading" />
        )}

        {loading && (
          <ButtonLoadingIcon
            className={cx(
              styles.common.icon,
              !showTextWhileLoading &&
                'tw:absolute tw:top-1/2 tw:left-1/2 tw:-translate-x-1/2 tw:-translate-y-1/2'
            )}
          />
        )}

        {hasText && (
          <span
            data-text
            className={cx(
              // Only the underline is the span's own colour. Transitioning the
              // inherited `color` as well restarts every frame of the root's
              // colour transition, so the label lags the background.
              'tw:transition-[text-decoration-color] tw:duration-100 tw:ease-linear',
              !noTextPadding && 'tw:px-0.5',
              ellipsis && 'tw:truncate tw:min-w-0',
              wrap && 'tw:min-w-0 tw:wrap-break-word'
            )}>
            {children}
          </span>
        )}

        {/* Trailing icon */}
        {isValidElement(IconTrailing) && IconTrailing}
        {isReactComponent(IconTrailing) && (
          <IconTrailing className={styles.common.icon} data-icon="trailing" />
        )}
      </Component>
    );

    if (tooltip) {
      return (
        <Tooltip
          isDisabled={disabled}
          placement={tooltipPlacement}
          title={tooltip}>
          {button}
        </Tooltip>
      );
    }

    return button;
  }
);
