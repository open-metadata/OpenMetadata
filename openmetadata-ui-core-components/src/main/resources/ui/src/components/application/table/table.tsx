import type {
  ComponentPropsWithRef,
  HTMLAttributes,
  ReactNode,
  Ref,
  TdHTMLAttributes,
  ThHTMLAttributes,
} from 'react';
import { createContext, forwardRef, isValidElement, useContext } from 'react';
import { useCoreTranslation } from '@/i18n/useCoreTranslation';
import {
  ArrowDown,
  ChevronSelectorVertical,
  Copy01,
  Edit01,
  HelpCircle,
  Trash01,
} from '../../../icons';
import type {
  CellProps as AriaCellProps,
  ColumnProps as AriaColumnProps,
  RowProps as AriaRowProps,
  TableHeaderProps as AriaTableHeaderProps,
  TableProps as AriaTableProps,
} from 'react-aria-components';
import {
  Checkbox as AriaCheckbox,
  Cell as AriaCell,
  Collection as AriaCollection,
  Column as AriaColumn,
  Row as AriaRow,
  Table as AriaTable,
  TableBody as AriaTableBody,
  TableHeader as AriaTableHeader,
  useTableOptions,
} from 'react-aria-components';
import { ScrollShadow } from '@/components/application/scroll-shadow/scroll-shadow';
import { Badge } from '@/components/base/badges/badges';
import { Checkbox } from '@/components/base/checkbox/checkbox';
import { RadioButtonBase } from '@/components/base/radio-buttons/radio-buttons';
import { Dropdown } from '@/components/base/dropdown/dropdown';
import { Tooltip } from '@/components/base/tooltip/tooltip';
import { cx, sortCx } from '@/utils/cx';
import { borderAfter } from '@/utils/tailwindClasses';

export const TableRowActionsDropdown = () => {
  const { t } = useCoreTranslation();

  return (
    <Dropdown.Root>
      <Dropdown.DotsButton />

      <Dropdown.Popover className="tw:w-min">
        <Dropdown.Menu>
          <Dropdown.Item icon={Edit01}>
            <span className="tw:pr-4">{t('label.edit', 'Edit')}</span>
          </Dropdown.Item>
          <Dropdown.Item icon={Copy01}>
            <span className="tw:pr-4">{t('label.copy-link', 'Copy link')}</span>
          </Dropdown.Item>
          <Dropdown.Item icon={Trash01}>
            <span className="tw:pr-4">{t('label.delete', 'Delete')}</span>
          </Dropdown.Item>
        </Dropdown.Menu>
      </Dropdown.Popover>
    </Dropdown.Root>
  );
};

/**
 * `compact` matches the density of the AntD tables this component replaces —
 * entity pages show 20+ rows at a time and the `sm`/`md` heights push a third of
 * them below the fold.
 */
type TableSize = 'compact' | 'sm' | 'md';

const DEFAULT_TABLE_SIZE: TableSize = 'md';

/**
 * Every size-dependent class in one place, keyed by size rather than derived
 * through a chain of ternaries at each use. Adding `lg` is then a matter of one
 * more entry here — with the compiler naming any slot left unfilled — instead of
 * hunting down each `size === …` and guessing which branch the new size wants.
 * Same shape as `input.tsx`'s `sizes` map.
 */
/**
 * Kept out of `TABLE_SIZES`: `sortCx` widens its values to `string`, which would
 * lose the literal union the control's own prop expects.
 */
const SELECTION_CONTROL_SIZE: Record<TableSize, 'sm' | 'md'> = {
  compact: 'sm',
  sm: 'sm',
  md: 'md',
};

interface TableSizeStyles {
  cardHeader: string;
  cardTitle: string;
  headerHeight: string;
  headerSelectionColumn: string;
  headPadding: string;
  rowHeight: string;
  rowSelectionCell: string;
  cellPadding: string;
}

const TABLE_SIZES: Record<TableSize, TableSizeStyles> = sortCx({
  compact: {
    cardHeader: 'tw:py-5 tw:md:px-6',
    cardTitle: 'tw:text-lg',
    headerHeight: 'tw:h-8',
    headerSelectionColumn: 'tw:w-9 tw:md:pl-5',
    headPadding: 'tw:px-4',
    rowHeight: 'tw:h-10',
    rowSelectionCell: 'tw:md:pl-5',
    cellPadding: 'tw:px-4 tw:py-2',
  },
  sm: {
    cardHeader: 'tw:py-4 tw:md:px-5',
    cardTitle: 'tw:text-md',
    headerHeight: 'tw:h-9',
    headerSelectionColumn: 'tw:w-9 tw:md:pl-5',
    headPadding: 'tw:px-6',
    rowHeight: 'tw:h-14',
    rowSelectionCell: 'tw:md:pl-5',
    cellPadding: 'tw:px-5 tw:py-3',
  },
  md: {
    cardHeader: 'tw:py-5 tw:md:px-6',
    cardTitle: 'tw:text-lg',
    headerHeight: 'tw:h-11',
    headerSelectionColumn: 'tw:w-11 tw:md:pl-6',
    headPadding: 'tw:px-6',
    rowHeight: 'tw:h-18',
    rowSelectionCell: 'tw:md:pl-6',
    cellPadding: 'tw:px-6 tw:py-4',
  },
});

/**
 * Defaults to `null` rather than a filled-in object: a non-null default would
 * make `useContext` always return a size, and an explicit `size` prop could
 * never win over it.
 */
const TableContext = createContext<{
  size: TableSize;
  stickyHeader: boolean;
  highlightRowOnHover?: boolean;
} | null>(null);

export type TableCardVariant = 'default' | 'muted';

/**
 * Row surface of a muted table, shared by every muted table container so a fix
 * lands once (ADR:2026-10-27-settings-modal-surfaces-use-the-muted-step). Only
 * the outermost table is repainted; tables nested in an expanded row keep theirs.
 * The default `bg-secondary` hover is the muted row's own step, hence the
 * translucent one, painted on the cells only so it never stacks with a row
 * tint. Clamped markdown fades into `--markdown-clamp-fade-color`,
 * which the unlayered tbody LESS default pins to bg-surface (hence the `!`).
 * Rows marked `data-no-hover` (a `Table` with `highlightRowOnHover={false}`)
 * are skipped by both hover rules.
 */
export const MUTED_TABLE_SURFACE_CLASSES = [
  'tw:dark:[&_table:not(table_table)]:bg-primary_alt',
  'tw:[&_tbody:not(table_table_tbody):not([data-empty])>tr:not([data-no-hover]):hover>td]:bg-primary_hover',
  'tw:dark:[&_tbody:not(table_table_tbody)]:[--markdown-clamp-fade-color:var(--tw-color-bg-secondary)]!',
  'tw:dark:[&_tbody:not(table_table_tbody)>tr:not([data-no-hover]):hover]:[--markdown-clamp-fade-color:color-mix(in_srgb,var(--tw-color-bg-secondary),white_6%)]!',
].join(' ');

// An 8%-white muted edge lands on the modal's own colour, so the frame (header
// top included) takes the header divider's solid border-primary in dark.
const TABLE_CARD_VARIANTS: Record<TableCardVariant, string> = sortCx({
  default: 'tw:bg-surface tw:after:outline-subtle',
  muted: cx(
    'tw:bg-primary_alt tw:after:outline-secondary tw:dark:after:outline-primary',
    MUTED_TABLE_SURFACE_CLASSES
  ),
});

const TableCardRoot = ({
  children,
  className,
  size = 'md',
  variant = 'default',
  ...props
}: HTMLAttributes<HTMLDivElement> & {
  size?: TableSize;
  variant?: TableCardVariant;
}) => {
  return (
    <TableContext.Provider value={{ size, stickyHeader: false }}>
      <div
        {...props}
        className={cx(
          // The edge is an overlay above the content: an inset outline on the
          // card itself is painted over by a `stickyHeader` thead (sticky,
          // z-10, opaque), so the frame vanished along the header. `isolate`
          // keeps the overlay's z-index inside the card.
          'tw:relative tw:isolate tw:overflow-hidden tw:rounded-xl tw:shadow-card tw:after:z-20',
          TABLE_CARD_VARIANTS[variant],
          borderAfter,
          className
        )}>
        {children}
      </div>
    </TableContext.Provider>
  );
};

interface TableCardHeaderProps {
  /** The title of the table card header. */
  title: string;
  /** The badge displayed next to the title. */
  badge?: ReactNode;
  /** The description of the table card header. */
  description?: string;
  /** The content displayed after the title and badge. */
  contentTrailing?: ReactNode;
  /** The class name of the table card header. */
  className?: string;
}

const TableCardHeader = ({
  title,
  badge,
  description,
  contentTrailing,
  className,
}: TableCardHeaderProps) => {
  const { size } = useContext(TableContext) ?? { size: DEFAULT_TABLE_SIZE };

  return (
    <div
      className={cx(
        'tw:relative tw:flex tw:flex-col tw:items-start tw:gap-4 tw:border-b tw:border-subtle tw:bg-surface tw:px-4 tw:md:flex-row',
        TABLE_SIZES[size].cardHeader,
        className
      )}>
      <div className="tw:flex tw:flex-1 tw:flex-col tw:gap-0.5">
        <div className="tw:flex tw:items-center tw:gap-2">
          <h2
            className={cx(
              'tw:font-semibold tw:text-primary',
              TABLE_SIZES[size].cardTitle
            )}>
            {title}
          </h2>
          {badge ? (
            isValidElement(badge) ? (
              badge
            ) : (
              <Badge color="brand" size="sm">
                {badge}
              </Badge>
            )
          ) : null}
        </div>
        {description && (
          <p className="tw:text-sm tw:text-tertiary">{description}</p>
        )}
      </div>
      {contentTrailing}
    </div>
  );
};

interface TableRootProps
  extends AriaTableProps,
    Omit<ComponentPropsWithRef<'table'>, 'className' | 'slot' | 'style'> {
  size?: TableSize;
  stickyHeader?: boolean;
  containerStyle?: React.CSSProperties;
  containerClassName?: string;
  /**
   * `muted` frames the table's own container on the muted step, for a table
   * that cannot sit in a `TableCard` (whose overflow-hidden stops a
   * `stickyHeader` sticking).
   */
  variant?: TableCardVariant;
  /**
   * Shadows whichever edge hides columns while the table scrolls horizontally —
   * the only scroll cue where the scrollbar is an overlay (macOS). @default false
   */
  scrollShadows?: boolean;
  /**
   * Tints a row on hover. Turn it off for a read-only table whose rows have no
   * action, where the tint suggests a click that does nothing. @default true
   */
  highlightRowOnHover?: boolean;
}

const TableRoot = ({
  className,
  size,
  stickyHeader = false,
  containerStyle,
  containerClassName,
  variant = 'default',
  scrollShadows = false,
  highlightRowOnHover = true,
  ...props
}: TableRootProps) => {
  const context = useContext(TableContext);
  // An explicit prop wins; otherwise inherit an enclosing TableCard's size.
  const resolvedSize = size ?? context?.size ?? DEFAULT_TABLE_SIZE;

  const scrollerClassName = cx(
    'tw:overflow-x-auto',
    variant === 'muted' &&
      cx(
        'tw:border tw:border-secondary tw:dark:border-primary tw:bg-primary_alt',
        MUTED_TABLE_SURFACE_CLASSES
      ),
    containerClassName
  );
  const table = (
    <AriaTable
      className={(state) =>
        cx(
          'tw:w-full tw:overflow-x-hidden tw:dark:bg-surface',
          typeof className === 'function' ? className(state) : className
        )
      }
      {...props}
    />
  );

  return (
    <TableContext.Provider
      value={{ size: resolvedSize, stickyHeader, highlightRowOnHover }}>
      {scrollShadows ? (
        <ScrollShadow className={scrollerClassName} style={containerStyle}>
          {table}
        </ScrollShadow>
      ) : (
        <div className={scrollerClassName} style={containerStyle}>
          {table}
        </div>
      )}
    </TableContext.Provider>
  );
};
TableRoot.displayName = 'Table';

interface TableHeaderProps<T extends object>
  extends AriaTableHeaderProps<T>,
    Omit<
      ComponentPropsWithRef<'thead'>,
      'children' | 'className' | 'slot' | 'style'
    > {
  bordered?: boolean;
}

const TableHeader = <T extends object>({
  columns,
  children,
  bordered = true,
  className,
  ...props
}: TableHeaderProps<T>) => {
  const { size, stickyHeader } = useContext(TableContext) ?? {
    size: DEFAULT_TABLE_SIZE,
    stickyHeader: false,
  };
  const { selectionBehavior, selectionMode } = useTableOptions();

  return (
    <AriaTableHeader
      {...props}
      className={(state) =>
        cx(
          'tw:bg-secondary',
          stickyHeader ? 'tw:sticky tw:top-0 tw:z-10' : 'tw:relative',
          TABLE_SIZES[size].headerHeight,

          // Row border—using an "after" pseudo-element to avoid the border taking up space.
          bordered &&
            'tw:[&>tr>th]:after:pointer-events-none tw:[&>tr>th]:after:absolute tw:[&>tr>th]:after:inset-x-0 tw:[&>tr>th]:after:bottom-0 tw:[&>tr>th]:after:h-px tw:[&>tr>th]:after:bg-border-secondary tw:[&>tr>th]:focus-visible:after:bg-transparent',
          // Dark: the 8% white divider resolves to the body-row surface under the darker
          // header band, so the edge vanishes; border-primary keeps it visible.
          bordered && 'tw:dark:[&>tr>th]:after:bg-border-primary',

          typeof className === 'function' ? className(state) : className
        )
      }>
      {selectionBehavior === 'toggle' && (
        <AriaColumn
          className={cx(
            'tw:relative tw:py-2 tw:pr-0 tw:pl-4',
            TABLE_SIZES[size].headerSelectionColumn
          )}>
          {selectionMode === 'multiple' && (
            <div className="tw:flex tw:items-start">
              <Checkbox size={SELECTION_CONTROL_SIZE[size]} slot="selection" />
            </div>
          )}
        </AriaColumn>
      )}
      <AriaCollection items={columns}>{children}</AriaCollection>
    </AriaTableHeader>
  );
};

TableHeader.displayName = 'TableHeader';

interface TableHeadProps
  extends AriaColumnProps,
    Omit<
      ThHTMLAttributes<HTMLTableCellElement>,
      'children' | 'className' | 'style' | 'id' | 'align'
    > {
  label?: string;
  tooltip?: string;
  /** Aligns the header content, e.g. `center` over a column of centred icons. @default 'start' */
  align?: 'start' | 'center' | 'end';
  /**
   * Wraps a long `label` instead of keeping it on one line, for a column whose
   * width is capped (it would otherwise spill into the next header). @default false
   */
  wrapLabel?: boolean;
}

const HEAD_ALIGN_CLASS = {
  start: '',
  center: 'tw:justify-center',
  end: 'tw:justify-end',
};

const TableHead = ({
  className,
  tooltip,
  label,
  align = 'start',
  wrapLabel = false,
  children,
  ...props
}: TableHeadProps) => {
  const { selectionBehavior } = useTableOptions();
  const { size } = useContext(TableContext) ?? { size: DEFAULT_TABLE_SIZE };

  return (
    <AriaColumn
      {...props}
      className={(state) =>
        cx(
          // Focus indicator drawn with outline, not a ring (WebKit does not pixel-snap
          // box-shadow). `outline-hidden` is gone — it would suppress this indicator.
          // `ring-offset-bg-primary` is dropped: it set an offset *colour* while
          // --tw-ring-offset-width defaults to 0px, so it never rendered.
          'tw:relative tw:p-0 tw:py-2 tw:focus-visible:z-1 tw:focus-visible:outline-2 tw:focus-visible:-outline-offset-2 tw:focus-visible:outline-focus-ring',
          TABLE_SIZES[size].headPadding,
          selectionBehavior === 'toggle' && 'tw:nth-2:pl-3',
          state.allowsSorting && 'tw:cursor-pointer',
          typeof className === 'function' ? className(state) : className
        )
      }>
      {(state) => (
        // Layout only — a real Group (role="group") here makes Chromium
        // compute an EMPTY accessible name for the columnheader, breaking
        // every getByRole('columnheader', { name }) locator.
        <div
          className={cx(
            'tw:flex tw:items-center tw:gap-1',
            wrapLabel && 'tw:min-w-0',
            HEAD_ALIGN_CLASS[align]
          )}>
          <div
            className={cx(
              'tw:flex tw:items-center tw:gap-1',
              wrapLabel && 'tw:min-w-0'
            )}>
            {label && (
              <span
                className={cx(
                  'tw:text-xs tw:font-semibold tw:text-quaternary',
                  wrapLabel
                    ? 'tw:text-start tw:whitespace-normal tw:wrap-anywhere'
                    : 'tw:whitespace-nowrap'
                )}>
                {label}
              </span>
            )}
            {typeof children === 'function' ? children(state) : children}
          </div>

          {tooltip && (
            <Tooltip
              placement="top"
              title={tooltip}
              triggerClassName="tw:cursor-pointer tw:text-fg-quaternary tw:transition tw:duration-100 tw:ease-linear tw:hover:text-fg-quaternary_hover tw:focus:text-fg-quaternary_hover">
              <HelpCircle className="tw:size-4" />
            </Tooltip>
          )}

          {state.allowsSorting &&
            (state.sortDirection ? (
              <ArrowDown
                className={cx(
                  'tw:size-3 tw:stroke-[3px] tw:text-fg-quaternary',
                  state.sortDirection === 'ascending' && 'tw:rotate-180'
                )}
              />
            ) : (
              <ChevronSelectorVertical
                className="tw:text-fg-quaternary"
                size={12}
              />
            ))}
        </div>
      )}
    </AriaColumn>
  );
};
TableHead.displayName = 'TableHead';

interface TableRowProps<T extends object>
  extends AriaRowProps<T>,
    Omit<
      ComponentPropsWithRef<'tr'>,
      'children' | 'className' | 'onClick' | 'slot' | 'style' | 'id'
    > {
  highlightSelectedRow?: boolean;
  /**
   * Hides the per-row selection cell that `selectionBehavior="toggle"`
   * otherwise injects. Use for full-width synthetic rows (e.g. section
   * group headers) whose single child cell spans every column — including
   * the selection column — via `colSpan`. Without this the row would emit
   * both the selection cell and the spanning cell, and react-aria's
   * `TableCollection` throws `Cell count must match column count`.
   */
  hideSelectionCell?: boolean;
}

const TableRow = <T extends object>({
  columns,
  children,
  className,
  highlightSelectedRow = true,
  hideSelectionCell = false,
  ...props
}: TableRowProps<T>) => {
  const { size, highlightRowOnHover = true } = useContext(TableContext) ?? {
    size: DEFAULT_TABLE_SIZE,
  };
  const { selectionBehavior, selectionMode } = useTableOptions();
  const { t } = useCoreTranslation();

  return (
    <AriaRow
      {...props}
      className={(state) =>
        cx(
          // No `after:` utilities on the row itself: the variant injects
          // `content: ''`, and a content box inside a table-row is wrapped in
          // an anonymous table cell — a phantom column that Chrome 151's
          // fixed-layout algorithm counts when splitting leftover width, so
          // every table came up one column-share short of its own right edge.
          'tw:relative tw:outline-focus-ring tw:transition-colors tw:focus-visible:outline-2 tw:focus-visible:-outline-offset-2',
          highlightRowOnHover && 'tw:[&:hover]:bg-secondary',
          TABLE_SIZES[size].rowHeight,
          props.onAction && 'tw:cursor-pointer',
          highlightSelectedRow &&
            'tw:selected:bg-secondary tw:dark:selected:bg-primary_hover',

          // Clamped markdown fades into this colour; in dark it has to follow the
          // row to bg-secondary or it paints a surface-coloured band. Light keeps
          // the tbody default. Real :hover — rows without an action never get
          // react-aria's data-hovered.
          highlightRowOnHover &&
            'tw:dark:[&:hover]:[--markdown-clamp-fade-color:var(--tw-color-bg-secondary)]',
          highlightSelectedRow &&
            'tw:dark:selected:[--markdown-clamp-fade-color:var(--tw-color-bg-secondary)]',

          // Row border—using an "after" pseudo-element to avoid the border taking up space.
          'tw:[&>td]:after:pointer-events-none tw:[&>td]:after:absolute tw:[&>td]:after:inset-x-0 tw:[&>td]:after:bottom-0 tw:[&>td]:after:h-px tw:[&>td]:after:w-full tw:[&>td]:after:bg-border-secondary tw:last:[&>td]:after:hidden tw:[&>td]:focus-visible:after:opacity-0 tw:focus-visible:[&>td]:after:opacity-0',

          typeof className === 'function' ? className(state) : className
        )
      }
      data-no-hover={highlightRowOnHover ? undefined : ''}>
      {selectionBehavior === 'toggle' && !hideSelectionCell && (
        <AriaCell
          className={cx(
            'tw:relative tw:py-2 tw:pr-0 tw:pl-4',
            TABLE_SIZES[size].rowSelectionCell
          )}>
          <div className="tw:flex tw:items-end">
            {selectionMode === 'single' ? (
              // A single-selection table reads as a radio group: picking a row
              // clears the previous pick. React Aria still wires the control
              // through the `selection` slot, so the visual is swapped rather
              // than the behaviour.
              //
              // Known limitation: the `selection` slot only accepts a
              // checkbox, so this announces as "checkbox" while looking like a
              // radio. ARIA does not allow role="radio" on an
              // input[type=checkbox], and React Aria has no radio-based table
              // selection, so the honest options are a checkbox that announces
              // wrongly or re-implementing selection, focus and keyboard
              // handling outside the table's own state. The label at least says
              // only one row can be picked, so the announcement is not
              // misleading about the affordance.
              <AriaCheckbox
                aria-label={t('label.select-only-one-row', 'Select one row')}
                className="tw:flex tw:items-center tw:outline-hidden"
                slot="selection">
                {({ isSelected, isDisabled, isFocusVisible }) => (
                  <RadioButtonBase
                    isDisabled={isDisabled}
                    isFocusVisible={isFocusVisible}
                    isSelected={isSelected}
                    size={SELECTION_CONTROL_SIZE[size]}
                  />
                )}
              </AriaCheckbox>
            ) : (
              <Checkbox size={SELECTION_CONTROL_SIZE[size]} slot="selection" />
            )}
          </div>
        </AriaCell>
      )}
      <AriaCollection items={columns}>{children}</AriaCollection>
    </AriaRow>
  );
};

TableRow.displayName = 'TableRow';

interface TableCellProps
  extends AriaCellProps,
    Omit<
      TdHTMLAttributes<HTMLTableCellElement>,
      'children' | 'className' | 'style' | 'id'
    > {
  ref?: Ref<HTMLTableCellElement>;
}

const TableCell = forwardRef<HTMLTableCellElement, Omit<TableCellProps, 'ref'>>(
  function TableCell({ className, children, ...props }, ref) {
    const { size } = useContext(TableContext) ?? { size: DEFAULT_TABLE_SIZE };
    const { selectionBehavior } = useTableOptions();

    return (
      <AriaCell
        {...props}
        className={(state) =>
          cx(
            'tw:relative tw:text-sm tw:text-tertiary tw:outline-focus-ring tw:focus-visible:z-1 tw:focus-visible:outline-2 tw:focus-visible:-outline-offset-2',
            TABLE_SIZES[size].cellPadding,

            selectionBehavior === 'toggle' && 'tw:nth-2:pl-3',

            typeof className === 'function' ? className(state) : className
          )
        }
        ref={ref}>
        {children}
      </AriaCell>
    );
  }
);
TableCell.displayName = 'TableCell';

const TableCard = {
  Root: TableCardRoot,
  Header: TableCardHeader,
};

/**
 * **What it is:** a data table: `Table.Header` > `Table.Head`, `Table.Body` > `Table.Row` >
 * `Table.Cell`; wrap it in `TableCard.Root` for the bordered frame.
 *
 * **Use for** lists that need columns, sorting or bulk actions. **Don't use** for a handful of items
 * with no columns (`Card` list).
 *
 * **Surface:** `TableCard.Root` keeps the default variant on a page; `variant="muted"` only inside
 * the settings modal and incident views
 * (ADR:2026-10-27-settings-modal-surfaces-use-the-muted-step,
 * ADR:2026-10-28-incident-tables-and-filters-use-the-muted-step).
 *
 * **In AI mode:** `TableCard.Root size="compact"` > `Table size="compact"` (or `sm`), column
 * titles through `Table.Head label`, then
 * `PaginationCardWithControls`. The first cell is an icon + name (14/500) + meta (12/400
 * tertiary); status is `BadgeWithDot sm`; row actions are `ButtonUtility lg`.
 *
 * **Hover:** rows tint on hover; pass `highlightRowOnHover={false}` on `Table` for a read-only
 * table whose rows have no action.
 *
 * **Typography:** column header 12/600 (pass `label`, don't hand-write the header text), cell
 * 14/400.
 */
const Table = TableRoot as typeof TableRoot & {
  Body: typeof AriaTableBody;
  Cell: typeof TableCell;
  Head: typeof TableHead;
  Header: typeof TableHeader;
  Row: typeof TableRow;
};
Table.Body = AriaTableBody;
Table.Cell = TableCell;
Table.Head = TableHead;
Table.Header = TableHeader;
Table.Row = TableRow;

export { Table, TableCard };
