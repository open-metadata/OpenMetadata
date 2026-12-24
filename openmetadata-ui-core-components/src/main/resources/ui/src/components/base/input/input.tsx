import { HintText } from '@/components/base/input/hint-text';
import { Label } from '@/components/base/input/label';
import { Tooltip } from '@/components/base/tooltip/tooltip';
import { cx, sortCx } from '@/utils/cx';
import { fontSizeClass } from '@/utils/tailwindClasses';
import { HelpCircle, InfoCircle } from '../../../icons';
import {
  type ComponentType,
  type HTMLAttributes,
  type ReactNode,
  type Ref,
  createContext,
  forwardRef,
  useContext,
} from 'react';
import type {
  InputProps as AriaInputProps,
  TextFieldProps as AriaTextFieldProps,
} from 'react-aria-components';
import {
  Group as AriaGroup,
  Input as AriaInput,
  TextField as AriaTextField,
} from 'react-aria-components';

export interface InputBaseProps extends TextFieldProps {
  /** Tooltip message on hover. */
  tooltip?: string;
  /**
   * Input size.
   * @default "sm"
   */
  size?: 'sm' | 'md';
  /**
   * Font size of the input text.
   * @default "md"
   */
  fontSize?: 'xs' | 'sm' | 'md' | 'lg' | 'xl';
  /** Placeholder text. */
  placeholder?: string;
  /** Increment used by numeric inputs. */
  step?: AriaInputProps['step'];
  'aria-valuemin'?: number;
  'aria-valuemax'?: number;
  /** Class name for the icon. */
  iconClassName?: string;
  /** Class name for the input. */
  inputClassName?: string;
  /** Class name for the input wrapper. */
  wrapperClassName?: string;
  /** Class name for the tooltip. */
  tooltipClassName?: string;
  /** Class name for the hint text. */
  hintClassName?: string;
  /** Keyboard shortcut to display. */
  shortcut?: string | boolean;
  ref?: Ref<HTMLInputElement>;
  groupRef?: Ref<HTMLDivElement>;
  /** Icon component to display on the left side of the input. */
  icon?: ComponentType<
    Pick<HTMLAttributes<HTMLOrSVGElement>, 'className' | 'aria-hidden'>
  >;
  /** Optional slot rendered inside the input group, after the input and before trailing icons. */
  trailingSlot?: ReactNode;
  /** Passes `data-testid` directly to the inner `<input>` element (not the wrapper). */
  inputDataTestId?: string;
  /**
   * Drop the field's own surface, border and focus outline, for an input that
   * sits inside a container which already draws them (e.g. a search bar).
   */
  borderless?: boolean;
}

const TextFieldContext = createContext<TextFieldProps>({});

// forwardRef rather than a `ref` prop: under React 18 a function component never
// receives `ref`, so a prop of that name is always undefined.
export const InputBase = forwardRef<
  HTMLInputElement,
  Omit<InputBaseProps, 'label' | 'hint' | 'ref'>
>(function InputBase(
  {
    tooltip,
    shortcut,
    groupRef,
    trailingSlot,
    inputDataTestId,
    borderless,
    size = 'sm',
    fontSize = 'sm',
    isInvalid,
    isDisabled,
    icon: Icon,
    placeholder,
    step,
    wrapperClassName,
    tooltipClassName,
    inputClassName,
    iconClassName,
    // Omit this prop to avoid invalid HTML attribute warning
    isRequired: _isRequired,
    ...inputProps
  },
  ref
) {
  // Check if the input has a leading icon or tooltip
  const hasTrailingIcon = tooltip || isInvalid;
  // Help tooltip and invalid marker both shown: the tooltip moves one slot left.
  const hasBothTrailingIcons = Boolean(tooltip && isInvalid);
  const hasLeadingIcon = Icon;

  // If the input is inside a `TextFieldContext`, use its context to simplify applying styles
  const context = useContext(TextFieldContext);

  const inputSize = context?.size || size;

  const sizes = sortCx({
    sm: {
      root: cx(
        'tw:px-3 tw:py-2',
        hasTrailingIcon && 'tw:pr-9',
        hasBothTrailingIcons && 'tw:pr-15',
        hasLeadingIcon && 'tw:pl-10'
      ),
      iconLeading: 'tw:left-3',
      iconTrailing: 'tw:right-3',
      tooltipBesideInvalid: 'tw:right-9',
      shortcut: 'tw:pr-2.5',
    },
    md: {
      root: cx(
        'tw:px-3.5 tw:py-2.5',
        hasTrailingIcon && 'tw:pr-9.5',
        hasBothTrailingIcons && 'tw:pr-16',
        hasLeadingIcon && 'tw:pl-10.5'
      ),
      iconLeading: 'tw:left-3.5',
      iconTrailing: 'tw:right-3.5',
      tooltipBesideInvalid: 'tw:right-9.5',
      shortcut: 'tw:pr-3',
    },
  });

  return (
    <AriaGroup
      {...{ isDisabled, isInvalid }}
      className={({ isFocusWithin, isFocusVisible, isDisabled, isInvalid }) =>
        cx(
          // Border is drawn with outline, not a ring: WebKit does not pixel-snap
          // box-shadow, so a ring thins/vanishes in Safari when zoomed out.
          'tw:relative tw:flex tw:w-full tw:flex-row tw:place-content-center tw:place-items-center tw:rounded-lg tw:bg-primary tw:shadow-xs tw:outline-1 tw:-outline-offset-1 tw:outline-primary tw:transition-[outline-color,outline-width] tw:duration-100 tw:ease-linear',

          isFocusWithin &&
            !isDisabled &&
            'tw:outline-2 tw:-outline-offset-2 tw:outline-brand',

          // Disabled state styles
          isDisabled &&
            'tw:cursor-not-allowed tw:bg-disabled_subtle tw:outline-disabled',
          'tw:group-disabled:cursor-not-allowed tw:group-disabled:bg-disabled_subtle tw:group-disabled:outline-disabled',

          // Invalid state styles
          isInvalid && 'tw:outline-error_subtle',
          'tw:group-invalid:outline-error_subtle',

          // Invalid state with focus-within styles
          isInvalid &&
            isFocusWithin &&
            'tw:outline-2 tw:-outline-offset-2 tw:outline-error',
          isFocusWithin &&
            'tw:group-invalid:outline-2 tw:group-invalid:-outline-offset-2 tw:group-invalid:outline-error',

          // Like a borderless Select: no surface at rest, but keyboard focus
          // keeps its outline so the field never loses its focus indicator.
          borderless && 'tw:bg-transparent tw:shadow-none',
          borderless && !isFocusVisible && 'tw:outline-0',

          context?.wrapperClassName,
          wrapperClassName
        )
      }
      ref={groupRef}>
      {/* Leading icon and Payment icon */}
      {Icon && (
        <Icon
          className={cx(
            'tw:pointer-events-none tw:absolute tw:size-5 tw:text-fg-quaternary',
            isDisabled && 'tw:text-fg-disabled',
            sizes[inputSize].iconLeading,
            context?.iconClassName,
            iconClassName
          )}
        />
      )}

      {/* Input field */}
      <AriaInput
        {...(inputProps as AriaInputProps)}
        className={cx(
          cx(
            'tw:m-0 tw:w-full tw:bg-transparent tw:text-primary tw:outline-hidden tw:placeholder:text-sm tw:placeholder:text-placeholder tw:autofill:rounded-lg tw:autofill:text-primary',
            fontSizeClass[fontSize]
          ),
          isDisabled && 'tw:cursor-not-allowed tw:text-disabled',
          sizes[inputSize].root,
          context?.inputClassName,
          inputClassName
        )}
        data-testid={inputDataTestId}
        placeholder={placeholder}
        ref={ref}
        step={step}
      />

      {/* Custom trailing slot (e.g. password reveal button) */}
      {trailingSlot}

      {/* Help tooltip; kept when invalid too, so the help text stays reachable. */}
      {tooltip && (
        <Tooltip
          placement="top"
          title={tooltip}
          triggerClassName={cx(
            'tw:absolute tw:cursor-pointer tw:text-fg-quaternary tw:transition tw:duration-200 tw:hover:text-fg-quaternary_hover tw:focus:text-fg-quaternary_hover',
            isInvalid
              ? sizes[inputSize].tooltipBesideInvalid
              : sizes[inputSize].iconTrailing,
            context?.tooltipClassName,
            tooltipClassName
          )}>
          <HelpCircle className="tw:size-4" />
        </Tooltip>
      )}

      {/* Invalid icon */}
      {isInvalid && (
        <InfoCircle
          className={cx(
            'tw:pointer-events-none tw:absolute tw:size-4 tw:text-fg-error-secondary',
            sizes[inputSize].iconTrailing,
            context?.tooltipClassName,
            tooltipClassName
          )}
        />
      )}

      {/* Shortcut */}
      {shortcut && (
        <div
          className={cx(
            'tw:pointer-events-none tw:absolute tw:inset-y-0.5 tw:right-0.5 tw:z-10 tw:flex tw:items-center tw:rounded-r-[inherit] tw:bg-linear-to-r tw:from-transparent tw:to-bg-primary tw:to-40% tw:pl-8',
            sizes[inputSize].shortcut
          )}>
          <span
            aria-hidden="true"
            className={cx(
              'tw:pointer-events-none tw:rounded tw:px-1 tw:py-px tw:text-xs tw:font-medium tw:text-quaternary tw:outline-1 tw:-outline-offset-1 tw:outline-secondary tw:select-none',
              isDisabled && 'tw:bg-transparent tw:text-disabled'
            )}>
            {typeof shortcut === 'string' ? shortcut : '⌘K'}
          </span>
        </div>
      )}
    </AriaGroup>
  );
});

InputBase.displayName = 'InputBase';

interface BaseProps {
  /** Label text for the input */
  label?: string;
  /** Helper text displayed below the input */
  hint?: ReactNode;
}

interface TextFieldProps
  extends BaseProps,
    AriaTextFieldProps,
    Pick<
      InputBaseProps,
      | 'size'
      | 'wrapperClassName'
      | 'inputClassName'
      | 'iconClassName'
      | 'tooltipClassName'
    > {
  ref?: Ref<HTMLDivElement>;
}

export const TextField = ({ className, ...props }: TextFieldProps) => {
  return (
    <TextFieldContext.Provider value={props}>
      <AriaTextField
        {...props}
        data-input-wrapper
        className={(state) =>
          cx(
            'tw:group tw:flex tw:h-max tw:w-full tw:flex-col tw:items-start tw:justify-start tw:gap-1.5',
            typeof className === 'function' ? className(state) : className
          )
        }
      />
    </TextFieldContext.Provider>
  );
};

TextField.displayName = 'TextField';

export interface InputProps extends InputBaseProps, BaseProps {
  /** Whether to hide required indicator from label */
  hideRequiredIndicator?: boolean;
}

/**
 * **What it is:** a text field with optional `label`, `hint`, `tooltip`, leading `icon` and
 * validation.
 *
 * **Use for** free text and search. **Don't use** for a fixed set of choices (`Select`) or long text
 * (`TextArea`).
 *
 * **Autocomplete** (ADR:2026-11-05-browser-autocomplete-only-on-form-fields): a search, filter or picker
 * input sets `autoComplete="off"`; only sign-in, sign-up, profile and password fields keep browser
 * autofill. `Input` has no `off` default on purpose, so a search must pass it.
 *
 * **In AI mode:** a search is `Input icon={Search} autoComplete="off"` — `size="sm"` in toolbars,
 * `size="md"` (`w-80`) in a page header. Form fields wire errors with `isInvalid` + `hint`.
 * Never force height or font size on it.
 *
 * **Typography:** label 14/500, value and placeholder 14/400, hint 14/400 tertiary.
 */
export const Input = forwardRef<HTMLInputElement, Omit<InputProps, 'ref'>>(
  function Input(
    {
      size = 'sm',
      fontSize = 'sm',
      'aria-valuemin': ariaValueMin,
      'aria-valuemax': ariaValueMax,
      'aria-label': ariaLabel,
      placeholder,
      step,
      icon: Icon,
      label,
      hint,
      shortcut,
      trailingSlot,
      inputDataTestId,
      borderless,
      hideRequiredIndicator,
      className,
      groupRef,
      tooltip,
      iconClassName,
      inputClassName,
      wrapperClassName,
      tooltipClassName,
      hintClassName,
      ...props
    },
    ref
  ) {
    return (
      <TextField
        aria-label={
          ariaLabel ??
          (label || props['aria-labelledby'] ? undefined : placeholder)
        }
        {...props}
        className={className}>
        {({ isRequired, isInvalid, isDisabled }) => (
          <>
            {label && (
              <Label
                isRequired={
                  hideRequiredIndicator ? !hideRequiredIndicator : isRequired
                }>
                {label}
              </Label>
            )}

            <InputBase
              aria-valuemax={ariaValueMax}
              aria-valuemin={ariaValueMin}
              ref={ref}
              {...{
                // The group only restyles the outline; the input text, leading
                // icon and trailing invalid marker read the field state here.
                isDisabled,
                isInvalid,
                groupRef,
                size,
                fontSize,
                placeholder,
                step,
                icon: Icon,
                shortcut,
                trailingSlot,
                inputDataTestId,
                borderless,
                iconClassName,
                inputClassName,
                wrapperClassName,
                tooltipClassName,
                tooltip,
              }}
            />

            {hint && (
              <HintText className={hintClassName} isInvalid={isInvalid}>
                {hint}
              </HintText>
            )}
          </>
        )}
      </TextField>
    );
  }
);

Input.displayName = 'Input';
