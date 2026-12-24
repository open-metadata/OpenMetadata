import { ButtonUtility } from '@/components/base/buttons/button-utility';
import { CloseButton } from '@/components/base/buttons/close-button';
import { useOverflowEdges } from '@/hooks/use-overflow-edges';
import { useCoreTranslation } from '@/i18n/useCoreTranslation';
import { XClose } from '@/icons';
import { cx } from '@/utils/cx';
import {
  type ComponentPropsWithRef,
  type ComponentPropsWithoutRef,
  type CSSProperties,
  createContext,
  forwardRef,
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
  Heading as AriaHeading,
  Modal as AriaModal,
  ModalOverlay as AriaModalOverlay,
} from 'react-aria-components';

/**
 * - `default`: the bare panel used by previews, feeds and filters.
 * - `floating`: the creation drawer from the side drawer guide — inset 12px,
 *   radius 16, the shared `bg-overlay/50` backdrop; fixed 72px header and footer around a 24px-padded
 *   body, with edge shadows while the body hides content. Edge to edge below
 *   768px.
 */
export type SlideoutMenuVariant = 'default' | 'floating';

interface SlideoutLayout {
  isFloating: boolean;
  edges: { start: boolean; end: boolean };
  setEdges: (edges: { start: boolean; end: boolean }) => void;
}

const SlideoutLayoutContext = createContext<SlideoutLayout>({
  isFloating: false,
  edges: { start: false, end: false },
  setEdges: () => undefined,
});

// Mounted inside the Dialog so Header and Footer can shadow the edges that
// Content reports as scrolled.
const SlideoutLayoutProvider = ({
  isFloating,
  children,
}: {
  isFloating: boolean;
  children: ReactNode;
}) => {
  const [edges, setEdges] = useState({ start: false, end: false });
  const value = useMemo(
    () => ({ isFloating, edges, setEdges }),
    [isFloating, edges]
  );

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
          'tw:fixed tw:inset-0 tw:z-50 tw:flex tw:min-h-dvh tw:w-full tw:items-center tw:justify-end tw:bg-overlay/50 tw:pl-6 tw:outline-hidden tw:ease-linear tw:md:pl-10',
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
    overlay: 'tw:pl-0 tw:md:p-3',
    modal: 'tw:max-w-full tw:shadow-2xl tw:md:rounded-2xl',
    dialog:
      'tw:items-stretch tw:gap-0 tw:overflow-hidden tw:outline-0 tw:border-l tw:border-secondary tw:md:rounded-2xl tw:md:border',
  },
};

const FLOATING_DEFAULT_WIDTH = 560;

interface SlideoutMenuProps
  extends Omit<AriaModalOverlayProps, 'children'>,
    RefAttributes<HTMLDivElement> {
  'aria-label'?: string;
  'aria-labelledby'?: string;
  children:
    | ReactNode
    | ((children: AriaModalRenderProps & { close: () => void }) => ReactNode);
  dialogClassName?: string;
  /** Max width. `floating` defaults to 560 and applies it from 768px up. */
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
  const isFloating = variant === 'floating';
  const floatingWidth = width ?? FLOATING_DEFAULT_WIDTH;
  const callerClassName = (
    state: AriaModalRenderProps & { defaultClassName: string | undefined }
  ) =>
    typeof props.className === 'function'
      ? props.className(state)
      : props.className;
  // `floating` caps the width only from 768px, so below it the drawer goes edge to edge.
  const floatingStyle = {
    '--slideout-width':
      typeof floatingWidth === 'number' ? `${floatingWidth}px` : floatingWidth,
  } as CSSProperties;
  const defaultStyle = width === undefined ? undefined : { maxWidth: width };

  return (
    <ModalOverlay
      aria-label={ariaLabel}
      {...props}
      className={(state) => cx(styles.overlay, callerClassName(state))}>
      <Modal
        className={(state) =>
          cx(
            styles.modal,
            isFloating && 'tw:md:max-w-(--slideout-width)',
            callerClassName(state)
          )
        }
        style={isFloating ? floatingStyle : defaultStyle}>
        {(state) => (
          <Dialog
            aria-label={ariaLabel}
            aria-labelledby={ariaLabelledBy}
            className={cx(styles.dialog, dialogClassName)}
            data-variant={variant}>
            {({ close }) => (
              <SlideoutLayoutProvider isFloating={isFloating}>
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

const Content = forwardRef<HTMLDivElement, ComponentPropsWithoutRef<'div'>>(
  function SlideoutContent({ role = 'main', ...props }, forwardedRef) {
    const { isFloating, setEdges } = useContext(SlideoutLayoutContext);
    const { ref: edgesRef, edges } = useOverflowEdges(isFloating, 'y');

    useEffect(() => {
      if (isFloating) {
        setEdges(edges);
      }
    }, [isFloating, edges, setEdges]);

    // Assigned by hand rather than with `mergeRefs`: app tests mock
    // `@react-aria/utils` down to the one export they need.
    const attachRef = (element: HTMLDivElement | null) => {
      (edgesRef as MutableRefObject<HTMLDivElement | null>).current = element;
      if (typeof forwardedRef === 'function') {
        forwardedRef(element);
      } else if (forwardedRef) {
        forwardedRef.current = element;
      }
    };

    return (
      <div
        role={role}
        {...props}
        className={cx(
          // `relative` clips absolute descendants (hidden inputs) here, not in the scrolling dialog.
          'tw:relative tw:flex tw:size-full tw:flex-col tw:gap-6 tw:overflow-y-auto tw:overscroll-auto tw:px-4 tw:md:px-6',
          isFloating &&
            'tw:min-h-0 tw:flex-1 tw:overscroll-contain tw:p-6 tw:md:px-6',
          props.className
        )}
        ref={attachRef}
      />
    );
  }
);
Content.displayName = 'SlideoutContent';

interface SlideoutHeaderProps
  extends Omit<ComponentPropsWithRef<'header'>, 'title'> {
  /**
   * A string renders as the 16/500 one-line heading, which names the dialog when the menu has no
   * `aria-label`. A node renders as given, for a caller that brings its own heading.
   */
  title?: ReactNode;
  /** One 14/400 line under the title, cut with an ellipsis. */
  subtitle?: ReactNode;
  /** Shown before the title, such as a `FeaturedIcon`. */
  icon?: ReactNode;
  /** `data-testid` for a string title's heading. */
  titleTestId?: string;
  onClose?: () => void;
  /** Omit the built-in close control when the caller already supplies one. */
  showCloseButton?: boolean;
  /** `data-testid` for the built-in close control. */
  closeButtonTestId?: string;
}

// One header type for every drawer: a 16/500 title over a 14/400 subtitle.
const SlideoutHeading = ({
  title,
  subtitle,
  icon,
  titleTestId,
}: Pick<
  SlideoutHeaderProps,
  'title' | 'subtitle' | 'icon' | 'titleTestId'
>) => (
  <div className="tw:flex tw:min-w-0 tw:flex-1 tw:items-center tw:gap-3">
    {icon}
    <div className="tw:flex tw:min-w-0 tw:flex-col">
      {typeof title === 'string' ? (
        <AriaHeading
          // `m-0`: the app's legacy base CSS gives every heading a 0.5em bottom margin.
          className="tw:m-0 tw:truncate tw:text-md tw:font-medium tw:text-primary"
          data-testid={titleTestId}
          level={2}
          slot="title">
          {title}
        </AriaHeading>
      ) : (
        // A node is the caller's own heading: wrapping it would nest headings.
        title
      )}
      {subtitle && (
        // A div, so a rich subtitle (a path, inline badges) stays valid markup.
        <div className="tw:truncate tw:text-sm tw:text-secondary">
          {subtitle}
        </div>
      )}
    </div>
  </div>
);

const Header = ({
  className,
  children,
  title,
  subtitle,
  icon,
  titleTestId,
  onClose,
  showCloseButton = true,
  closeButtonTestId,
  ...props
}: SlideoutHeaderProps) => {
  const { t } = useCoreTranslation();
  const { isFloating, edges } = useContext(SlideoutLayoutContext);

  return (
    <header
      {...props}
      className={cx(
        isFloating
          ? 'tw:relative tw:z-10 tw:flex tw:min-h-18 tw:w-full tw:shrink-0 tw:items-center tw:gap-3 tw:border-b tw:border-secondary tw:py-4 tw:pr-5 tw:pl-6 tw:text-primary tw:transition-shadow'
          : 'tw:relative tw:z-1 tw:w-full tw:px-4 tw:pt-6 tw:md:px-6 tw:pr-8',
        isFloating && edges.start && 'tw:shadow-edge-top',
        className
      )}
      data-scrolled={isFloating ? edges.start : undefined}>
      {(title || subtitle || icon) && (
        <SlideoutHeading
          icon={icon}
          subtitle={subtitle}
          title={title}
          titleTestId={titleTestId}
        />
      )}
      {children}
      {showCloseButton &&
        (isFloating ? (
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
  const { isFloating, edges } = useContext(SlideoutLayoutContext);

  return (
    <footer
      {...props}
      className={cx(
        'tw:w-full tw:border-t tw:border-subtle tw:p-4 tw:md:px-6',
        isFloating &&
          'tw:relative tw:z-10 tw:flex tw:min-h-18 tw:shrink-0 tw:items-center tw:gap-3 tw:border-secondary tw:px-6 tw:py-4 tw:transition-shadow',
        isFloating && edges.end && 'tw:shadow-edge-bottom',
        props.className
      )}
      data-scrolled={isFloating ? edges.end : undefined}
    />
  );
};
Footer.displayName = 'SlideoutFooter';

/**
 * **What it is:** a side drawer with `SlideoutMenu.Header`, `.Content` and `.Footer`.
 *
 * **Use for** detail, history or a secondary form while the page stays visible. **Don't** hand-roll a
 * fixed `div` with a backdrop.
 *
 * **Variant:** `variant="floating"` is the side drawer guide's creation drawer (app forms get it
 * through `useFormDrawer`); `default` for detail and history.
 *
 * **Header:** pass `title`, `subtitle` and `icon` to `SlideoutMenu.Header` rather than composing your
 * own: it sets the drawer's 16/500 title and 14/400 secondary subtitle, and the title names the
 * dialog. Children follow as header actions.
 *
 * **In AI mode:** `width` 520–640.
 */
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
