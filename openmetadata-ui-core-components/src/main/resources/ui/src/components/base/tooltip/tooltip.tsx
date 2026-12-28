import type {
  ButtonHTMLAttributes,
  ReactElement,
  ReactNode,
  Ref,
  RefAttributes,
} from 'react';
import type { Placement } from 'react-aria';
import { mergeProps, useFocusable } from 'react-aria';
import type {
  ButtonProps as AriaButtonProps,
  PressEvent,
  TooltipProps as AriaTooltipProps,
  TooltipTriggerComponentProps as AriaTooltipTriggerComponentProps,
} from 'react-aria-components';
import { mergeRefs } from '@react-aria/utils';
import { cloneElement, forwardRef, isValidElement, useRef } from 'react';
import {
  Button as AriaButton,
  OverlayArrow as AriaOverlayArrow,
  Tooltip as AriaTooltip,
  TooltipTrigger as AriaTooltipTrigger,
} from 'react-aria-components';
import { cx } from '@/utils/cx';

// HTML elements that are natively focusable and don't need an AriaButton wrapper.
// IMPORTANT: do NOT pass a container element whose children are interactive (e.g.
// a <div> containing a <button>). Tooltip only inspects the top-level element type;
// wrapping such a container would produce a button-in-button (invalid HTML / a11y).
// The caller is responsible for ensuring the direct child has no interactive descendants.
// 'button' is excluded: a native button gets the trigger's hover and focus
// handlers through NativeButtonTrigger instead of a wrapping AriaButton, which
// would nest one button inside another.
const NATIVELY_FOCUSABLE_HTML = new Set([
  'a',
  'details',
  'input',
  'select',
  'summary',
  'textarea',
]);

type TooltipVariant = 'dark' | 'light';

// `light` sits on the floating surface that cards and popovers use, so it is white in light mode
// and follows dark mode.
const VARIANT_STYLES: Record<
  TooltipVariant,
  { surface: string; title: string; description: string; arrow: string }
> = {
  dark: {
    surface: 'tw:bg-primary-solid tw:shadow-lg',
    title: 'tw:text-white',
    description: 'tw:text-tooltip-supporting-text',
    arrow: 'tw:fill-bg-primary-solid',
  },
  light: {
    surface:
      'tw:bg-floating tw:shadow-raised tw:outline-1 tw:outline-secondary_alt',
    title: 'tw:text-primary',
    description: 'tw:text-tertiary',
    arrow: 'tw:fill-bg-floating',
  },
};

interface TooltipProps
  extends AriaTooltipTriggerComponentProps,
    Omit<AriaTooltipProps, 'children' | 'placement'> {
  /**
   * Placement of the tooltip relative to the trigger. Accepts react-aria
   * values ("top", "bottom left", …).
   */
  placement?: Placement;
  /**
   * The title of the tooltip.
   */
  title: ReactNode;
  /**
   * The description of the tooltip.
   */
  description?: ReactNode;
  /**
   * Whether to show the arrow on the tooltip.
   *
   * @default false
   */
  arrow?: boolean;
  /**
   * Delay in milliseconds before the tooltip is shown.
   *
   * @default 300
   */
  delay?: number;
  /**
   * Optional className applied to the tooltip content container div.
   * Use this to override the default dark background, e.g. for a white tooltip.
   */
  containerClassName?: string;
  /**
   * `dark` is the default tooltip; `light` draws it on the floating surface, as a small card.
   *
   * @default 'dark'
   */
  variant?: TooltipVariant;
  /**
   * className forwarded to the auto-generated focusable wrapper that Tooltip
   * creates when its child is a non-focusable element (e.g. a plain span, an
   * SVG icon, or a bare div). Providing this prop also forces wrapping even
   * for React component children that would otherwise be passed through
   * directly.
   */
  triggerClassName?: string;
  /**
   * Press handler forwarded to the auto-generated focusable wrapper. Providing
   * this prop forces wrapping (same as triggerClassName).
   */
  onTriggerPress?: (e: PressEvent) => void;
  /**
   * Passed as `isDisabled` to the auto-generated focusable wrapper. Use
   * `triggerIsDisabled={false}` to keep the help-icon wrapper interactive
   * even when a surrounding form field is disabled.
   *
   * @default false
   */
  triggerIsDisabled?: boolean;
  /**
   * When true, renders a plain non-focusable span instead of the AriaButton
   * wrapper for non-focusable children. Use this when the tooltip trigger must
   * NOT be reachable by keyboard OR by programmatic focus (e.g. chips inside a
   * data-grid cell where keyboard focus belongs to the cell, not its children).
   * Mouse hover tooltips still work. Keyboard/focus tooltip triggering is
   * intentionally skipped.
   */
  excludeTriggerFromTabOrder?: boolean;
}

// Span trigger for disabled children and `excludeTriggerFromTabOrder`. A bare
// span never consumes TooltipTrigger's FocusableContext, so it got no hover
// handlers and the tooltip could not open. useFocusable reads that context
// (hover, aria, ref) without react-aria's `<Focusable>` component, whose
// development-only check calls getComputedStyle and throws when the span is
// rendered into a collection's window-less document (a disabled button in the
// Tabs `actions` slot). Unfocusable spans drop the tabIndex so nothing,
// including a focus trap restoring focus, can reach them.
const SpanTrigger = ({
  children,
  className,
  isFocusable,
}: {
  children: ReactNode;
  className?: string;
  isFocusable: boolean;
}) => {
  const ref = useRef<HTMLSpanElement>(null);
  const {
    focusableProps: { tabIndex: _tabIndex, ...triggerProps },
  } = useFocusable({}, ref);

  return (
    <span
      {...triggerProps}
      className={className}
      ref={ref}
      tabIndex={isFocusable ? 0 : undefined}>
      {children}
    </span>
  );
};

// A native <button> child is the trigger itself: useFocusable reads
// TooltipTrigger's FocusableContext (hover, focus, aria, ref) and the handlers
// are merged onto the button, chained with its own. Wrapping it in an
// AriaButton instead would nest a button inside a button.
type NativeButtonProps = ButtonHTMLAttributes<HTMLButtonElement> &
  RefAttributes<HTMLButtonElement>;

const NativeButtonTrigger = ({
  children,
}: {
  children: ReactElement<NativeButtonProps>;
}) => {
  const ref = useRef<HTMLButtonElement>(null);
  const { focusableProps } = useFocusable({}, ref);
  const childRef = (children as { ref?: Ref<HTMLButtonElement> }).ref;

  return cloneElement(children, {
    ...mergeProps(focusableProps, children.props),
    ref: mergeRefs(ref, childRef),
  });
};

/**
 * **What it is:** a short hint on hover or focus.
 *
 * **Use for** naming an icon-only control or explaining a truncated value. **Don't use** a native
 * `title` attribute, and don't put essential information only in a tooltip.
 *
 * **In AI mode:** plain `title`, `placement="top"`. Icon buttons get theirs through
 * `ButtonUtility tooltip`.
 *
 * **Typography:** title 12/600, description 12/500.
 */
export const Tooltip = ({
  title,
  description,
  children,
  arrow = false,
  delay,
  closeDelay = 0,
  trigger,
  isDisabled,
  isOpen,
  defaultOpen,
  offset = 6,
  crossOffset,
  placement = 'top',
  onOpenChange,
  containerClassName,
  triggerClassName,
  onTriggerPress,
  triggerIsDisabled = false,
  excludeTriggerFromTabOrder,
  variant = 'dark',
  ...tooltipProps
}: TooltipProps) => {
  const resolvedDelay = delay ?? 300;

  // A disabled control fires no pointer or focus events, so react-aria never
  // opens the tooltip on it - precisely backwards for the common case, where
  // the tooltip exists to explain *why* the control is disabled. The span
  // wrapper below gives disabled children a listener element for this reason.
  const isDisabledChild =
    isValidElement<{ isDisabled?: boolean; disabled?: boolean }>(children) &&
    Boolean(children.props.isDisabled ?? children.props.disabled);

  // Determine whether the child needs to be wrapped in a focusable AriaButton.
  // Non-focusable HTML string elements (span, div, svg, …) can't serve as
  // react-aria tooltip anchors on their own; wrap them automatically.
  // Providing triggerClassName or onTriggerPress is an explicit signal to wrap
  // even React component children (e.g. icon components).
  const shouldWrap = (() => {
    if (isDisabledChild) {
      return true;
    }
    if (triggerClassName !== undefined || onTriggerPress !== undefined) {
      return true;
    }
    if (!isValidElement(children)) {
      return false;
    }
    const type = children.type;

    return (
      typeof type === 'string' &&
      type !== 'button' &&
      !NATIVELY_FOCUSABLE_HTML.has(type)
    );
  })();

  const nativeButtonChild =
    !shouldWrap &&
    isValidElement<NativeButtonProps>(children) &&
    children.type === 'button'
      ? children
      : null;

  const disabledWrapClassName =
    // No `w-max`: that pinned the wrapper to max-content, so a disabled
    // full-width trigger shrank where the same trigger enabled would not.
    // `triggerClassName` still wins via cx if a consumer needs to set width.
    // The wrapper, not the disabled control, takes keyboard focus, so it draws
    // the design-system ring (else Chromium's default 1px auto outline shows).
    'tw:inline-flex tw:cursor-not-allowed tw:*:pointer-events-none tw:rounded-lg tw:outline-focus-ring tw:focus-visible:outline-2 tw:focus-visible:outline-offset-2';

  const trigger_ = shouldWrap ? (
    isDisabledChild ? (
      // A span rather than AriaButton: the child is already a button, and
      // nesting one inside another is invalid HTML. The child also has to stop
      // swallowing pointer events, or the wrapper never sees the hover.
      //
      // `excludeTriggerFromTabOrder` still applies here, and collapses to the
      // same shape as the non-disabled branch below: a span with no
      // `tabIndex`. Deliberately not `tabIndex={-1}` - that stays
      // programmatically focusable and so remains reachable by Ant Design's
      // FocusTrap.restoreFocus(), which is the problem that branch exists to
      // avoid. Opting out of the tab order costs the same keyboard affordance
      // there as here; the two paths make the same trade.
      <SpanTrigger
        className={cx(disabledWrapClassName, triggerClassName)}
        isFocusable={!excludeTriggerFromTabOrder}>
        {children}
      </SpanTrigger>
    ) : excludeTriggerFromTabOrder ? (
      // Use a plain span instead of AriaButton when the trigger is explicitly
      // excluded from the tab order. AriaButton with tabindex="-1" is still
      // programmatically focusable, so Ant Design FocusTrap.restoreFocus() can
      // accidentally land on it inside rdg cells. A span without a tabIndex
      // has no focusability at all — FocusTrap cannot reach it — and
      // SpanTrigger still wires the hover handlers.
      <SpanTrigger className={triggerClassName} isFocusable={false}>
        {children}
      </SpanTrigger>
    ) : (
      <AriaButton
        className={cx('tw:h-max tw:w-max tw:outline-hidden', triggerClassName)}
        isDisabled={triggerIsDisabled}
        onPress={onTriggerPress}>
        {children}
      </AriaButton>
    )
  ) : nativeButtonChild ? (
    <NativeButtonTrigger>{nativeButtonChild}</NativeButtonTrigger>
  ) : (
    children
  );

  const isTopOrBottomLeft = [
    'top left',
    'top end',
    'bottom left',
    'bottom end',
  ].includes(placement);
  const isTopOrBottomRight = [
    'top right',
    'top start',
    'bottom right',
    'bottom start',
  ].includes(placement);
  // Set negative cross offset for left and right placement to visually balance the tooltip.
  const calculatedCrossOffset = isTopOrBottomLeft
    ? -12
    : isTopOrBottomRight
    ? 12
    : 0;

  return (
    <AriaTooltipTrigger
      {...{
        trigger,
        delay: resolvedDelay,
        closeDelay,
        isDisabled,
        isOpen,
        defaultOpen,
        onOpenChange,
      }}>
      {trigger_}

      <AriaTooltip
        {...tooltipProps}
        className={({ isEntering, isExiting }) =>
          cx(
            // While it is first positioned, an overlay that flips (top → bottom)
            // can sit under the cursor for a frame; taking the pointer then ends
            // the hover and closes the tooltip. Ignore the pointer only until it
            // has entered, so a settled tooltip stays hoverable and clickable.
            isEntering && 'tw:ease-out tw:animate-in tw:pointer-events-none',
            isExiting && 'tw:ease-in tw:animate-out',
            // Wrap at spaces; break inside a word only when it alone overflows (long FQNs).
            // `w-max` keeps the measured width independent of the overlay's left
            // offset: shrink-to-fit near the viewport edge let react-aria measure a
            // narrower box than the one it paints, so the tooltip ran off-screen.
            'tw:w-max tw:wrap-anywhere'
          )
        }
        crossOffset={crossOffset ?? calculatedCrossOffset}
        offset={offset}
        placement={placement as Placement}>
        {({ isEntering, isExiting }) => (
          <>
            {arrow && (
              <AriaOverlayArrow>
                <svg
                  className={cx(
                    'tw:block tw:size-2.5 tw:in-placement-left:-rotate-90 tw:in-placement-right:rotate-90 tw:in-placement-top:rotate-0 tw:in-placement-bottom:rotate-180',
                    VARIANT_STYLES[variant].arrow
                  )}
                  viewBox="0 0 100 100">
                  <path d="M0,0 L35.858,35.858 Q50,50 64.142,35.858 L100,0 Z" />
                </svg>
              </AriaOverlayArrow>
            )}
            <div
              className={cx(
                'tw:z-50 tw:flex tw:max-w-xs tw:origin-(--trigger-anchor-point) tw:flex-col tw:items-start tw:gap-1 tw:rounded-lg tw:px-3 tw:will-change-transform',
                VARIANT_STYLES[variant].surface,
                description ? 'tw:py-3' : 'tw:py-2',
                containerClassName,

                isEntering &&
                  'tw:ease-out tw:animate-in tw:fade-in tw:zoom-in-95 tw:in-placement-left:slide-in-from-right-0.5 tw:in-placement-right:slide-in-from-left-0.5 tw:in-placement-top:slide-in-from-bottom-0.5 tw:in-placement-bottom:slide-in-from-top-0.5',
                isExiting &&
                  'tw:ease-in tw:animate-out tw:fade-out tw:zoom-out-95 tw:in-placement-left:slide-out-to-right-0.5 tw:in-placement-right:slide-out-to-left-0.5 tw:in-placement-top:slide-out-to-bottom-0.5 tw:in-placement-bottom:slide-out-to-top-0.5'
              )}>
              <span
                className={cx(
                  'tw:text-xs tw:font-semibold',
                  VARIANT_STYLES[variant].title
                )}>
                {title}
              </span>

              {description && (
                <span
                  className={cx(
                    'tw:text-xs tw:font-medium',
                    VARIANT_STYLES[variant].description
                  )}>
                  {description}
                </span>
              )}
            </div>
          </>
        )}
      </AriaTooltip>
    </AriaTooltipTrigger>
  );
};

type TooltipTriggerProps = AriaButtonProps;

/**
 * @deprecated Pass your child element directly to `<Tooltip>` instead.
 * `Tooltip` now auto-wraps non-focusable children and accepts
 * `triggerClassName` / `onTriggerPress` for the generated wrapper.
 * `TooltipTrigger` will be removed in a future release.
 *
 * AriaTooltipTrigger passes its hover/focus-open handlers down through
 * FocusableContext, not through cloned props or a plain ref — AriaButton never
 * reads that context (it only reads ButtonContext), so wrapping it directly
 * silently drops the tooltip's open/close wiring. forwardRef is required here
 * so the ref reaches the underlying DOM button.
 */
export const TooltipTrigger = forwardRef<
  HTMLButtonElement,
  TooltipTriggerProps
>(function TooltipTrigger({ children, className, ...buttonProps }, ref) {
  return (
    <AriaButton
      ref={ref}
      {...buttonProps}
      className={(values) =>
        cx(
          'tw:h-max tw:w-max tw:outline-hidden',
          typeof className === 'function' ? className(values) : className
        )
      }>
      {children}
    </AriaButton>
  );
});
