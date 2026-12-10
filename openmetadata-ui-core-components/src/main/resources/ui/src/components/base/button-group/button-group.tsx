import { cx, sortCx } from '@/utils/cx';
import { isReactComponent } from '@/utils/is-react-component';
import { borderAfter } from '@/utils/tailwindClasses';
import {
  type FC,
  type PropsWithChildren,
  type ReactNode,
  type RefAttributes,
  createContext,
  isValidElement,
  useContext,
  useMemo,
} from 'react';
import {
  ToggleButton as AriaToggleButton,
  ToggleButtonGroup as AriaToggleButtonGroup,
  type ToggleButtonGroupProps,
  type ToggleButtonProps,
} from 'react-aria-components';

export const styles = sortCx({
  common: {
    root: [
      // `tw:relative` anchors the ::after border overlay (the element's own outline is
      // reserved for the focus ring). No absolutely-positioned children, so it is inert.
      'tw:group/button-group tw:relative tw:inline-flex tw:h-max tw:cursor-pointer tw:items-center tw:bg-primary tw:font-semibold tw:whitespace-nowrap tw:text-secondary tw:shadow-skeuomorphic tw:outline-brand tw:transition tw:duration-100 tw:ease-linear',
      `${borderAfter} tw:after:outline-primary`,
      // Hover and focus styles
      'tw:hover:bg-primary_hover tw:hover:text-secondary_hover tw:focus-visible:z-10 tw:focus-visible:outline-2 tw:focus-visible:outline-offset-2',
      // Disabled styles
      'tw:disabled:cursor-not-allowed tw:disabled:bg-primary tw:disabled:text-disabled',
      // Selected styles
      'tw:selected:bg-active tw:selected:text-secondary_hover tw:selected:disabled:bg-disabled_subtle',
    ].join(' '),
    icon: 'tw:pointer-events-none tw:text-utility-gray-500 tw:transition-[inherit] tw:group-hover/button-group:text-utility-gray-600 tw:group-selected/button-group:text-current tw:group-disabled/button-group:text-fg-disabled_subtle',
  },

  sizes: {
    sm: {
      root: 'tw:gap-1.5 tw:px-3.5 tw:py-2 tw:text-sm tw:not-last:pr-[calc(calc(theme(--spacing)*3.5)+1px)] tw:first:rounded-l-lg tw:last:rounded-r-lg tw:data-icon-leading:pl-3 tw:data-icon-only:p-2',
      icon: 'tw:size-4',
    },
    md: {
      root: 'tw:gap-1.5 tw:px-4 tw:py-2.5 tw:text-sm tw:not-last:pr-[calc(calc(theme(--spacing)*4)+1px)] tw:first:rounded-l-lg tw:last:rounded-r-lg tw:data-icon-leading:pl-3.5 tw:data-icon-only:px-3',
      icon: 'tw:size-5',
    },
    lg: {
      root: 'tw:gap-2 tw:px-4.5 tw:py-2.5 tw:text-md tw:not-last:pr-[calc(calc(theme(--spacing)*4.5)+1px)] tw:first:rounded-l-lg tw:last:rounded-r-lg tw:data-icon-leading:pl-4 tw:data-icon-only:p-3',
      icon: 'tw:size-5',
    },
  },
});

type ButtonSize = keyof typeof styles.sizes;

const ButtonGroupContext = createContext<{ size: ButtonSize }>({ size: 'md' });

interface ButtonGroupItemProps
  extends ToggleButtonProps,
    RefAttributes<HTMLButtonElement> {
  iconLeading?: FC<{ className?: string }> | ReactNode;
  iconTrailing?: FC<{ className?: string }> | ReactNode;
  onClick?: () => void;
  className?: string;
}

export const ButtonGroupItem = ({
  iconLeading: IconLeading,
  iconTrailing: IconTrailing,
  children,
  className,
  ...otherProps
}: PropsWithChildren<ButtonGroupItemProps>) => {
  const context = useContext(ButtonGroupContext);

  if (!context) {
    throw new Error(
      'ButtonGroupItem must be used within a ButtonGroup component'
    );
  }

  const { size } = context;

  const isIcon = (IconLeading || IconTrailing) && !children;

  return (
    <AriaToggleButton
      {...otherProps}
      className={cx(styles.common.root, styles.sizes[size].root, className)}
      data-icon-leading={IconLeading ? true : undefined}
      data-icon-only={isIcon ? true : undefined}>
      {isReactComponent(IconLeading) && (
        <IconLeading
          className={cx(styles.common.icon, styles.sizes[size].icon)}
        />
      )}
      {isValidElement(IconLeading) && IconLeading}

      {children}

      {isReactComponent(IconTrailing) && (
        <IconTrailing
          className={cx(styles.common.icon, styles.sizes[size].icon)}
        />
      )}
      {isValidElement(IconTrailing) && IconTrailing}
    </AriaToggleButton>
  );
};

interface ButtonGroupProps
  extends Omit<ToggleButtonGroupProps, 'orientation'>,
    RefAttributes<HTMLDivElement> {
  size?: ButtonSize;
  className?: string;
}

/**
 * **What it is:** a segmented control of two to five options.
 *
 * **Use for** switching a view (grid / list) or a short range (7d / 30d / 90d). **Don't** build
 * segmented filters from raw buttons.
 *
 * **In AI mode:** `size="sm"`, at the right end of a list toolbar.
 */
export const ButtonGroup = ({
  children,
  size = 'md',
  className,
  ...otherProps
}: ButtonGroupProps) => {
  const contextValue = useMemo(() => ({ size }), [size]);

  return (
    <ButtonGroupContext.Provider value={contextValue}>
      <AriaToggleButtonGroup
        className={cx(
          'tw:relative tw:z-0 tw:inline-flex tw:w-max tw:-space-x-px tw:rounded-lg tw:shadow-xs',
          className
        )}
        selectionMode="single"
        {...otherProps}>
        {children}
      </AriaToggleButtonGroup>
    </ButtonGroupContext.Provider>
  );
};
