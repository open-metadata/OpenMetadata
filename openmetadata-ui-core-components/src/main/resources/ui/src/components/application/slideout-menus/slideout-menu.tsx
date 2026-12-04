import { ButtonUtility } from '@/components/base/buttons/button-utility';
import { CloseButton } from '@/components/base/buttons/close-button';
import { useOverflowEdges } from '@/hooks/use-overflow-edges';
import { useCoreTranslation } from '@/i18n/useCoreTranslation';
import { XClose } from '@/icons';
import { cx } from '@/utils/cx';
import {
  type ComponentPropsWithRef,
  type CSSProperties,
  createContext,
  type MutableRefObject,
  type ReactNode,
  type RefAttributes,
  useContext,
  useEffect,
  useMemo,
  useState,
} from 'react';
import type {
  DialogProps as AriaDialogProps,
  ModalOverlayProps as AriaModalOverlayProps,
  ModalRenderProps as AriaModalRenderProps,
} from 'react-aria-components';
import {
  Dialog as AriaDialog,
  DialogTrigger as AriaDialogTrigger,
  Modal as AriaModal,
  ModalOverlay as AriaModalOverlay,
} from 'react-aria-components';

/**
 * - `default`: the bare panel used by previews, feeds and filters.
 * - `floating`: the creation drawer from the side drawer guide — inset 12px,
 *   radius 16, light scrim; fixed 72px header and footer around a 24px-padded
 *   body, with edge shadows while the body hides content.
 * - `attached`: the same anatomy docked edge to edge over the dark scrim, for
 *   long or multi-step forms.
 *
 * Below 768px the guide variants render edge to edge.
 */
export type SlideoutMenuVariant = 'default' | 'floating' | 'attached';

interface SlideoutLayout {
  variant: SlideoutMenuVariant;
  edges: { start: boolean; end: boolean };
  setEdges: (edges: { start: boolean; end: boolean }) => void;
}

const SlideoutLayoutContext = createContext<SlideoutLayout>({
  variant: 'default',
  edges: { start: false, end: false },
  setEdges: () => undefined,
});

// Mounted inside the Dialog so Header and Footer can shadow the edges that
// Content reports as scrolled.
const SlideoutLayoutProvider = ({
  variant,
  children,
}: {
  variant: SlideoutMenuVariant;
  children: ReactNode;
}) => {
  const [edges, setEdges] = useState({ start: false, end: false });
  const value = useMemo(() => ({ variant, edges, setEdges }), [variant, edges]);

  return (
    <SlideoutLayoutContext.Provider value={value}>
      {children}
    </SlideoutLayoutContext.Provider>
  );
};

interface ModalOverlayProps
  extends AriaModalOverlayProps,
    RefAttributes<HTMLDivElement> {}

export const ModalOverlay = (props: ModalOverlayProps) => {
  return (
    <AriaModalOverlay
      {...props}
      className={(state) =>
        cx(
          'tw:fixed tw:inset-0 tw:z-50 tw:flex tw:min-h-dvh tw:w-full tw:items-center tw:justify-end tw:bg-overlay/70 tw:pl-6 tw:outline-hidden tw:ease-linear tw:md:pl-10',
          state.isEntering && 'tw:duration-300 tw:animate-in tw:fade-in',
          state.isExiting && 'tw:duration-500 tw:animate-out tw:fade-out',
          typeof props.className === 'function'
            ? props.className(state)
            : props.className
        )
      }
    />
  );
};
ModalOverlay.displayName = 'ModalOverlay';

interface ModalProps
  extends AriaModalOverlayProps,
    RefAttributes<HTMLDivElement> {}

export const Modal = (props: ModalProps) => (
  <AriaModal
    {...props}
    className={(state) =>
      cx(
        'tw:inset-y-0 tw:right-0 tw:h-full tw:w-full tw:max-w-100 tw:shadow-overlay tw:transition',
        state.isEntering &&
          'tw:duration-300 tw:animate-in tw:slide-in-from-right',
        state.isExiting &&
          'tw:duration-500 tw:animate-out tw:slide-out-to-right',
        typeof props.className === 'function'
          ? props.className(state)
          : props.className
      )
    }
  />
);
Modal.displayName = 'Modal';

interface DialogProps extends AriaDialogProps, RefAttributes<HTMLElement> {}

export const Dialog = (props: DialogProps) => (
  <AriaDialog
    role="dialog"
    {...props}
    className={cx(
      // `outline-hidden` removed: the outline now draws this panel's border (it replaced a
      // ring, which WebKit does not pixel-snap), so suppressing it would erase the border.
      'tw:relative tw:flex tw:size-full tw:flex-col tw:items-start tw:gap-6 tw:overflow-y-auto tw:bg-overlay-surface tw:outline-1 tw:outline-secondary_alt',
      props.className
    )}
  />
);
Dialog.displayName = 'Dialog';

const variantStyles: Record<
  SlideoutMenuVariant,
  { overlay?: string; modal?: string; dialog?: string }
> = {
  default: {},
  // Header, Content and Footer carry their own rules, so the dialog stops
  // spacing and scrolling them; only Content scrolls.
  floating: {
    overlay: 'tw:pl-0 tw:md:p-3 tw:bg-overlay/30',
    modal: 'tw:max-w-full tw:shadow-2xl tw:md:rounded-2xl',
    dialog:
      'tw:items-stretch tw:gap-0 tw:overflow-hidden tw:outline-0 tw:border-l tw:border-secondary tw:md:rounded-2xl tw:md:border',
  },
  attached: {
    overlay: 'tw:pl-0 tw:md:pl-0',
    modal: 'tw:max-w-full',
    dialog:
      'tw:items-stretch tw:gap-0 tw:overflow-hidden tw:outline-0 tw:border-l tw:border-secondary',
  },
};

const GUIDE_DEFAULT_WIDTH = 560;

const getDefaultWidthStyle = (width?: number | string) =>
  width === undefined ? undefined : { maxWidth: width };

// Guide variants cap the width only from 768px, so below it they go edge to edge.
const getGuideWidthStyle = (width: number | string) =>
  ({
    '--slideout-width': typeof width === 'number' ? `${width}px` : width,
  } as CSSProperties);

interface SlideoutMenuProps
  extends Omit<AriaModalOverlayProps, 'children'>,
    RefAttributes<HTMLDivElement> {
  'aria-label'?: string;
  'aria-labelledby'?: string;
  children:
    | ReactNode
    | ((children: AriaModalRenderProps & { close: () => void }) => ReactNode);
  dialogClassName?: string;
  /** Max width. Guide variants default to 560 and apply it from 768px up. */
  width?: number | string;
  /** @default 'default' */
  variant?: SlideoutMenuVariant;
}

const Menu = ({
  'aria-label': ariaLabel,
  'aria-labelledby': ariaLabelledBy,
  children,
  dialogClassName,
  width,
  variant = 'default',
  ...props
}: SlideoutMenuProps) => {
  const styles = variantStyles[variant];
  const isGuide = variant !== 'default';
  const callerClassName = (
    state: AriaModalRenderProps & { defaultClassName: string | undefined }
  ) =>
    typeof props.className === 'function'
      ? props.className(state)
      : props.className;
  const widthStyle = isGuide
    ? getGuideWidthStyle(width ?? GUIDE_DEFAULT_WIDTH)
    : getDefaultWidthStyle(width);

  return (
    <ModalOverlay
      aria-label={ariaLabel}
      {...props}
      className={(state) => cx(styles.overlay, callerClassName(state))}>
      <Modal
        className={(state) =>
          cx(
            styles.modal,
            isGuide && 'tw:md:max-w-(--slideout-width)',
            callerClassName(state)
          )
        }
        style={widthStyle}>
        {(state) => (
          <Dialog
            aria-label={ariaLabel}
            aria-labelledby={ariaLabelledBy}
            className={cx(styles.dialog, dialogClassName)}
            data-variant={variant}>
            {({ close }) => (
              <SlideoutLayoutProvider variant={variant}>
                {typeof children === 'function'
                  ? children({ ...state, close })
                  : children}
              </SlideoutLayoutProvider>
            )}
          </Dialog>
        )}
      </Modal>
    </ModalOverlay>
  );
};
Menu.displayName = 'SlideoutMenu';

const Content = ({
  role = 'main',
  ref,
  ...props
}: ComponentPropsWithRef<'div'>) => {
  const { variant, setEdges } = useContext(SlideoutLayoutContext);
  const isGuide = variant !== 'default';
  const { ref: edgesRef, edges } = useOverflowEdges(isGuide, 'y');

  useEffect(() => {
    if (isGuide) {
      setEdges(edges);
    }
  }, [isGuide, edges, setEdges]);

  // Assigned by hand rather than with `mergeRefs`: app tests mock
  // `@react-aria/utils` down to the one export they need.
  const attachRef = (element: HTMLDivElement | null) => {
    (edgesRef as MutableRefObject<HTMLDivElement | null>).current = element;
    if (typeof ref === 'function') {
      ref(element);
    } else if (ref) {
      (ref as MutableRefObject<HTMLDivElement | null>).current = element;
    }
  };

  return (
    <div
      role={role}
      {...props}
      className={cx(
        // `relative` clips absolute descendants (hidden inputs) here, not in the scrolling dialog.
        'tw:relative tw:flex tw:size-full tw:flex-col tw:gap-6 tw:overflow-y-auto tw:overscroll-auto tw:px-4 tw:md:px-6',
        isGuide &&
          'tw:min-h-0 tw:flex-1 tw:overscroll-contain tw:p-6 tw:md:px-6',
        props.className
      )}
      ref={attachRef}
    />
  );
};
Content.displayName = 'SlideoutContent';

interface SlideoutHeaderProps extends ComponentPropsWithRef<'header'> {
  onClose?: () => void;
  /** Omit the built-in close control when the caller already supplies one. */
  showCloseButton?: boolean;
  /** `data-testid` for the built-in close control. */
  closeButtonTestId?: string;
}

const Header = ({
  className,
  children,
  onClose,
  showCloseButton = true,
  closeButtonTestId,
  ...props
}: SlideoutHeaderProps) => {
  const { t } = useCoreTranslation();
  const { variant, edges } = useContext(SlideoutLayoutContext);
  const isGuide = variant !== 'default';

  return (
    <header
      {...props}
      className={cx(
        isGuide
          ? 'tw:relative tw:z-10 tw:flex tw:min-h-18 tw:w-full tw:shrink-0 tw:items-center tw:gap-3 tw:border-b tw:border-secondary tw:py-4 tw:pr-5 tw:pl-6 tw:transition-shadow'
          : 'tw:relative tw:z-1 tw:w-full tw:px-4 tw:pt-6 tw:md:px-6 tw:pr-8',
        isGuide && edges.start && 'tw:shadow-md',
        className
      )}
      data-scrolled={isGuide ? edges.start : undefined}>
      {children}
      {showCloseButton &&
        (isGuide ? (
          // Inline after the caller's actions (hint toggle, ⋯ menu), the guide's order.
          <ButtonUtility
            className="tw:shrink-0"
            color="tertiary"
            data-testid={closeButtonTestId}
            icon={XClose}
            size="lg"
            tooltip={t('label.close')}
            onPress={onClose}
          />
        ) : (
          <CloseButton
            className="tw:absolute tw:top-1/2 tw:right-3 tw:shrink-0 tw:-translate-y-1/2"
            data-testid={closeButtonTestId}
            size="md"
            onClick={onClose}
          />
        ))}
    </header>
  );
};
Header.displayName = 'SlideoutHeader';

const Footer = (props: ComponentPropsWithRef<'footer'>) => {
  const { variant, edges } = useContext(SlideoutLayoutContext);
  const isGuide = variant !== 'default';

  return (
    <footer
      {...props}
      className={cx(
        'tw:w-full tw:border-t tw:border-subtle tw:p-4 tw:md:px-6',
        isGuide &&
          'tw:relative tw:z-10 tw:flex tw:min-h-18 tw:shrink-0 tw:items-center tw:gap-3 tw:border-secondary tw:px-6 tw:py-4 tw:transition-shadow',
        isGuide &&
          edges.end &&
          'tw:shadow-[0_-4px_8px_-2px_rgba(10,13,18,0.08)]',
        props.className
      )}
      data-scrolled={isGuide ? edges.end : undefined}
    />
  );
};
Footer.displayName = 'SlideoutFooter';

const SlideoutMenu = Menu as typeof Menu & {
  Trigger: typeof AriaDialogTrigger;
  Content: typeof Content;
  Header: typeof Header;
  Footer: typeof Footer;
};
SlideoutMenu.displayName = 'SlideoutMenu';

SlideoutMenu.Trigger = AriaDialogTrigger;
SlideoutMenu.Content = Content;
SlideoutMenu.Header = Header;
SlideoutMenu.Footer = Footer;

export { SlideoutMenu };
