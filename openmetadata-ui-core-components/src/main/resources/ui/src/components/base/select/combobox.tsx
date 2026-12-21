import type { ReactNode, RefObject, RefAttributes, UIEvent } from 'react';
import {
  isValidElement,
  useContext,
  useLayoutEffect,
  useMemo,
  useRef,
} from 'react';
import { ChevronDown, Search as SearchIcon, XClose } from '../../../icons';
import type {
  ComboBoxProps as AriaComboBoxProps,
  GroupProps as AriaGroupProps,
  ListBoxProps as AriaListBoxProps,
  PopoverProps as AriaPopoverProps,
} from 'react-aria-components';
import {
  Button as AriaButton,
  ComboBox as AriaComboBox,
  Group as AriaGroup,
  Input as AriaInput,
  ComboBoxStateContext,
} from 'react-aria-components';
import { Avatar } from '@/components/base/avatar/avatar';
import { HintText } from '@/components/base/input/hint-text';
import { Label } from '@/components/base/input/label';
import {
  SELECT_VIRTUALIZATION_THRESHOLD,
  SelectListBox,
} from './select-list-box';
import { Popover } from '@/components/base/select/popover';
import {
  type SelectCommonProps,
  SelectContext,
  SelectEmptyState,
  type SelectItemType,
  SelectLoadingState,
  sizes,
} from '@/components/base/select/select';
import { useCoreTranslation } from '@/i18n/useCoreTranslation';
import { cx } from '@/utils/cx';
import { isReactComponent } from '@/utils/is-react-component';
import { fontSizeClass } from '@/utils/tailwindClasses';

interface ComboBoxProps
  extends Omit<AriaComboBoxProps<SelectItemType>, 'children' | 'items'>,
    RefAttributes<HTMLDivElement>,
    SelectCommonProps {
  shortcut?: boolean;
  items?: SelectItemType[];
  popoverClassName?: string;
  /**
   * Where the options open relative to the input. Defaults to `bottom`, which
   * centres them: right while they are as wide as the input. A caller that
   * widens them with `popoverClassName` passes `bottom start` so they keep the
   * input's leading edge instead of overhanging it on both sides.
   */
  popoverPlacement?: AriaPopoverProps['placement'];
  shortcutClassName?: string;
  showSearchIcon?: boolean;
  /** Shows a button that clears the typed text and the selection. */
  allowClear?: boolean;
  /**
   * A new remote search is pending: the list shows only a loading row, hiding earlier results so
   * none can be picked. Not for paging in more results.
   */
  isLoading?: boolean;
  children: AriaListBoxProps<SelectItemType>['children'];
}

interface ComboBoxValueProps extends AriaGroupProps {
  size: 'sm' | 'md';
  fontSize: 'xs' | 'sm' | 'md' | 'lg' | 'xl';
  inputRef: RefObject<HTMLInputElement>;
  isDisabled?: boolean;
  triggerRef: RefObject<HTMLDivElement>;
  showSearchIcon: boolean;
  shortcut: boolean;
  allowClear: boolean;
  placeholder?: string;
  shortcutClassName?: string;
}

const ComboBoxValue = ({
  size,
  fontSize,
  inputRef,
  isDisabled = false,
  triggerRef,
  showSearchIcon,
  shortcut,
  allowClear,
  placeholder,
  shortcutClassName,
  onPointerDown,
  ...otherProps
}: ComboBoxValueProps) => {
  const { t } = useCoreTranslation();
  const state = useContext(ComboBoxStateContext);

  const value = state?.selectedItem?.value || null;
  const inputValue = state?.inputValue || null;

  const first = inputValue?.split(value?.supportingText)?.[0] || '';
  const last = inputValue?.split(first)[1];
  const Icon = value?.icon;
  const showClear = allowClear && Boolean(inputValue) && !isDisabled;
  const inputPadding = cx(
    showSearchIcon ? 'tw:pl-10' : size === 'sm' ? 'tw:pl-3' : 'tw:pl-3.5',
    shortcut ? 'tw:pr-16' : size === 'sm' ? 'tw:pr-9' : 'tw:pr-10',
    showClear && (shortcut ? 'tw:pr-22' : 'tw:pr-16')
  );

  const handlePointerDown: AriaGroupProps['onPointerDown'] = (event) => {
    onPointerDown?.(event);

    if (isDisabled || event.defaultPrevented) {
      return;
    }

    if (event.target instanceof HTMLElement && event.target.closest('button')) {
      return;
    }

    inputRef.current?.focus();
    state?.open(null, 'input');
  };

  return (
    <AriaGroup
      {...otherProps}
      className={({ isFocusWithin, isDisabled }) =>
        cx(
          // Border drawn with outline, not a ring (WebKit does not pixel-snap box-shadow,
          // so rings thin/vanish in Safari when zoomed out). `outline-hidden` is gone — the
          // outline IS the border and focus indicator. `transition-shadow` animated only
          // box-shadow, so it must name the outline properties now.
          'tw:relative tw:flex tw:w-full tw:cursor-text tw:items-center tw:gap-2 tw:rounded-lg tw:bg-primary tw:shadow-xs tw:outline-1 tw:-outline-offset-1 tw:outline-primary tw:transition-[outline-color,outline-width] tw:duration-100 tw:ease-linear',
          isDisabled && 'tw:cursor-not-allowed tw:bg-disabled_subtle',
          isFocusWithin && 'tw:outline-2 tw:-outline-offset-2 tw:outline-brand',
          size === 'sm' ? 'tw:min-h-9' : 'tw:min-h-10',
          sizes[size].root
        )
      }
      ref={triggerRef}
      onPointerDown={handlePointerDown}>
      {({ isDisabled }) => (
        <>
          <div
            aria-hidden="true"
            className={cx(
              'tw:pointer-events-none tw:z-0 tw:flex tw:w-full tw:items-center tw:gap-2 tw:truncate',
              shortcut ? 'tw:pr-12' : 'tw:pr-5',
              // Keep the visible text clear of the clear button.
              showClear && (shortcut ? 'tw:pr-18' : 'tw:pr-12')
            )}>
            {showSearchIcon && (
              <SearchIcon className="tw:size-5 tw:shrink-0 tw:text-fg-quaternary" />
            )}
            {inputValue && (
              <span className="tw:flex tw:w-full tw:items-center tw:gap-2 tw:truncate">
                {/* Match Select value rendering: avatar wins, then component icons, then rendered React nodes. */}
                {value?.avatarUrl ? (
                  <Avatar alt={value.label} size="xs" src={value.avatarUrl} />
                ) : isReactComponent(Icon) ? (
                  <Icon data-icon aria-hidden="true" />
                ) : isValidElement(Icon) ? (
                  (Icon as ReactNode)
                ) : null}

                <section className="tw:flex tw:w-full tw:gap-2 tw:truncate">
                  <p
                    className={cx(
                      'tw:truncate tw:text-primary',
                      fontSizeClass[fontSize],
                      isDisabled && 'tw:text-disabled'
                    )}>
                    {first}
                  </p>
                  {last && (
                    <p
                      className={cx(
                        'tw:text-tertiary',
                        fontSizeClass[fontSize],
                        isDisabled && 'tw:text-disabled'
                      )}>
                      {last}
                    </p>
                  )}
                </section>
              </span>
            )}
          </div>

          {/* The visual layer above owns selected-value rendering so icons and
              supporting text remain aligned; the native input only supplies
              interaction and must stay transparent in every state. */}
          <AriaInput
            className={cx(
              'tw:absolute tw:inset-0 tw:z-10 tw:size-full tw:appearance-none tw:rounded-[inherit] tw:bg-transparent tw:text-transparent tw:caret-text-primary tw:placeholder:text-placeholder tw:focus:outline-hidden tw:disabled:cursor-not-allowed tw:disabled:placeholder:text-disabled',
              inputPadding,
              fontSizeClass[fontSize]
            )}
            placeholder={placeholder}
            ref={inputRef}
          />

          {showClear && (
            <AriaButton
              aria-label={t('label.clear')}
              className={cx(
                'tw:absolute tw:inset-y-0 tw:z-20 tw:flex tw:cursor-pointer tw:items-center tw:justify-center tw:px-1 tw:text-fg-quaternary tw:outline-focus-ring tw:hover:text-fg-quaternary_hover tw:focus-visible:outline-2',
                shortcut
                  ? 'tw:right-14'
                  : size === 'sm'
                  ? 'tw:right-8'
                  : 'tw:right-9'
              )}
              data-testid="combobox-clear"
              // Opt out of the ComboBox's ButtonContext so this is not the menu trigger.
              slot={null}
              onPress={() => {
                state?.setSelectedKey(null);
                state?.setInputValue('');
                inputRef.current?.focus();
              }}>
              <XClose aria-hidden="true" className="tw:size-4" />
            </AriaButton>
          )}

          {shortcut ? (
            <div
              className={cx(
                'tw:pointer-events-none tw:absolute tw:inset-y-0.5 tw:right-0.5 tw:z-20 tw:flex tw:items-center tw:rounded-r-[inherit] tw:bg-linear-to-r tw:from-transparent tw:to-bg-primary tw:to-40% tw:pl-8',
                isDisabled && 'tw:to-bg-disabled_subtle',
                sizes[size].shortcut,
                shortcutClassName
              )}>
              <span
                aria-hidden="true"
                className={cx(
                  'tw:pointer-events-none tw:rounded tw:px-1 tw:py-px tw:text-xs tw:font-medium tw:text-quaternary tw:outline-1 tw:-outline-offset-1 tw:outline-secondary tw:select-none',
                  isDisabled && 'tw:bg-transparent tw:text-disabled'
                )}>
                ⌘K
              </span>
            </div>
          ) : (
            <AriaButton
              aria-label="Show options"
              className={cx(
                'tw:absolute tw:inset-y-0 tw:right-0 tw:z-20 tw:flex tw:items-center tw:justify-center tw:rounded-r-[inherit] tw:text-fg-quaternary tw:outline-hidden tw:disabled:cursor-not-allowed tw:disabled:text-fg-disabled',
                size === 'sm' ? 'tw:w-9' : 'tw:w-10'
              )}>
              <ChevronDown
                aria-hidden="true"
                className={cx(
                  'tw:shrink-0',
                  size === 'sm' ? 'tw:size-4 tw:stroke-[2.5px]' : 'tw:size-5'
                )}
              />
            </AriaButton>
          )}
        </>
      )}
    </AriaGroup>
  );
};

export const ComboBox = ({
  placeholder = 'Search',
  shortcut = true,
  size = 'sm',
  fontSize = 'md',
  showSearchIcon = true,
  allowClear = false,
  children,
  items,
  shortcutClassName,
  emptyState,
  entityLabel,
  isLoading,
  popoverPlacement,
  ...otherProps
}: ComboBoxProps) => {
  const triggerRef = useRef<HTMLDivElement>(null);
  const inputRef = useRef<HTMLInputElement>(null);

  const selectContextValue = useMemo(
    () => ({ fontSize, size }),
    [fontSize, size]
  );

  const isVirtualized = (items?.length ?? 0) > SELECT_VIRTUALIZATION_THRESHOLD;

  // Crossing the threshold moves scrolling from the popover to a newly mounted listbox. The offset is carried over so
  // a caller that loads the next page at the end of the list keeps the user there instead of jumping back to the top.
  // Typing or reopening starts a different list, which opens at the top: a client-filtered caller crosses the
  // threshold when its search is cleared.
  const listBoxRef = useRef<HTMLDivElement>(null);
  const scrollTopRef = useRef(0);
  const { onInputChange, onOpenChange } = otherProps;

  const handleScroll = (event: UIEvent<HTMLElement>) => {
    scrollTopRef.current = event.currentTarget.scrollTop;
  };

  const handleInputChange = (value: string) => {
    scrollTopRef.current = 0;
    onInputChange?.(value);
  };

  const handleOpenChange: typeof onOpenChange = (isOpen, menuTrigger) => {
    if (isOpen) {
      scrollTopRef.current = 0;
    }
    onOpenChange?.(isOpen, menuTrigger);
  };

  useLayoutEffect(() => {
    if (isVirtualized && listBoxRef.current) {
      listBoxRef.current.scrollTop = scrollTopRef.current;
    }
  }, [isVirtualized]);

  return (
    <SelectContext.Provider value={selectContextValue}>
      {/* items must live on the ComboBox (not the inner ListBox) so React
          Aria owns the collection. Using controlled `items` (not defaultItems)
          ensures that callers who manage their own item list — e.g. async
          loaders that call setItems() after a fetch — see updates reflected in
          the dropdown.  The previous `defaultItems` form only initialised the
          internal collection once and silently ignored subsequent prop changes
          (standard uncontrolled-state behaviour). With `items` being
          controlled, callers that want client-side filtering must do it
          themselves before passing items in. */}
      <AriaComboBox
        // A pending search hides the previous results, so none can be picked.
        items={isLoading ? [] : items}
        menuTrigger="focus"
        {...otherProps}
        // Without this react-aria keeps an empty list closed, so neither loading nor
        // the empty state would show. Passing isLoading at all marks an async caller,
        // whose list must stay open once a search comes back empty.
        allowsEmptyCollection={
          otherProps.allowsEmptyCollection ??
          (isLoading !== undefined || entityLabel !== undefined)
        }
        onInputChange={handleInputChange}
        onOpenChange={handleOpenChange}>
        {(state) => (
          <div className="tw:flex tw:flex-col tw:gap-1.5">
            {otherProps.label && (
              <Label isRequired={state.isRequired} tooltip={otherProps.tooltip}>
                {otherProps.label}
              </Label>
            )}

            <ComboBoxValue
              allowClear={allowClear}
              fontSize={fontSize}
              inputRef={inputRef}
              isDisabled={otherProps.isDisabled}
              placeholder={placeholder}
              shortcut={shortcut}
              shortcutClassName={shortcutClassName}
              showSearchIcon={showSearchIcon}
              size={size}
              triggerRef={triggerRef}
            />

            <Popover
              {...(popoverPlacement && { placement: popoverPlacement })}
              className={cx(
                isVirtualized && 'tw:overflow-hidden tw:py-0',
                otherProps.popoverClassName
              )}
              size={size}
              triggerRef={triggerRef}
              onScroll={isVirtualized ? undefined : handleScroll}>
              <SelectListBox
                ref={listBoxRef}
                renderEmptyState={() =>
                  isLoading ? (
                    <SelectLoadingState />
                  ) : (
                    <SelectEmptyState
                      emptyState={emptyState}
                      entityLabel={entityLabel}
                    />
                  )
                }
                size={size}
                virtualize={isVirtualized}
                onScroll={isVirtualized ? handleScroll : undefined}>
                {isLoading ? [] : children}
              </SelectListBox>
            </Popover>

            {otherProps.hint && (
              <HintText isInvalid={state.isInvalid}>{otherProps.hint}</HintText>
            )}
          </div>
        )}
      </AriaComboBox>
    </SelectContext.Provider>
  );
};
