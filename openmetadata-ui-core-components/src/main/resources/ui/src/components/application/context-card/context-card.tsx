/*
 *  Copyright 2026 Collate.
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */
import type { ReactNode } from 'react';
import {
  Fragment,
  createContext,
  useContext,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { Link as AriaLink } from 'react-aria-components';
import { createPortal } from 'react-dom';
import { Badge } from '@/components/base/badges/badges';
import { Box } from '@/components/base/box/box';
import { Card } from '@/components/base/card/card';
import { Button } from '@/components/base/buttons/button';
import { ButtonUtility } from '@/components/base/buttons/button-utility';
import { Divider } from '@/components/base/divider/divider';
import { Skeleton } from '@/components/base/skeleton/skeleton';
import type { TypographyColor } from '@/components/foundations/typography';
import { Typography } from '@/components/foundations/typography';
import { useCoreTranslation } from '@/i18n/useCoreTranslation';
import { cx, sortCx } from '@/utils/cx';
import { isReactComponent } from '@/utils/is-react-component';
import {
  Alert,
  ChevronLeft,
  ChevronRight,
  Clock,
  Lock01,
} from '../../../icons';
import { Owner } from '../owner/owner';
import type {
  ContextCardDescriptionProps,
  ContextCardFamily,
  ContextCardHeaderProps,
  ContextCardPagerProps,
  ContextCardPill,
  ContextCardPillsProps,
  ContextCardProps,
  ContextCardRow,
  ContextCardRowsProps,
  ContextCardStatusProps,
  ContextCardStatusType,
  ContextCardStripProps,
  ContextCardToneProps,
  ContextCardTone,
  ContextCardVisualProps,
  ContextCardCodeProps,
} from './context-card.types';
import {
  UNAVAILABLE_VALUE,
  collapsePath,
  formatCompactNumber,
  formatStatusTime,
  getVisiblePills,
  getVisibleRows,
  splitChips,
  stripMarkdown,
} from './context-card.utils';

type CardColor =
  | 'blue'
  | 'gray-blue'
  | 'blue-light'
  | 'purple'
  | 'indigo'
  | 'fuchsia'
  | 'pink'
  | 'error'
  | 'warning'
  | 'success';

const FAMILY_COLOR: Record<ContextCardFamily, CardColor> = {
  data: 'blue',
  service: 'gray-blue',
  governance: 'blue-light',
  people: 'purple',
  quality: 'indigo',
  ai: 'fuchsia',
  app: 'pink',
};

// The wash is the design's gradient over bg-surface. It reads the same
// --tw-* variables the colour utilities compile to: the raw --color-* theme
// variables are self-referential and resolve to nothing in light mode, which
// drops the whole gradient. The icon tile is one step darker (-100) so it
// stands out from the wash. Class strings stay literal for Tailwind's scanner.
const COLOR_STYLES = sortCx({
  blue: {
    wash: 'tw:bg-[linear-gradient(180deg,var(--tw-color-utility-blue-50)_0,var(--tw-background-color-surface)_120px)]',
    tile: 'tw:bg-utility-blue-100 tw:text-utility-blue-600',
  },
  'gray-blue': {
    wash: 'tw:bg-[linear-gradient(180deg,var(--tw-color-utility-gray-blue-50)_0,var(--tw-background-color-surface)_120px)]',
    tile: 'tw:bg-utility-gray-blue-100 tw:text-utility-gray-blue-600',
  },
  'blue-light': {
    wash: 'tw:bg-[linear-gradient(180deg,var(--tw-color-utility-blue-light-50)_0,var(--tw-background-color-surface)_120px)]',
    tile: 'tw:bg-utility-blue-light-100 tw:text-utility-blue-light-600',
  },
  purple: {
    wash: 'tw:bg-[linear-gradient(180deg,var(--tw-color-utility-purple-50)_0,var(--tw-background-color-surface)_120px)]',
    tile: 'tw:bg-utility-purple-100 tw:text-utility-purple-600',
  },
  indigo: {
    wash: 'tw:bg-[linear-gradient(180deg,var(--tw-color-utility-indigo-50)_0,var(--tw-background-color-surface)_120px)]',
    tile: 'tw:bg-utility-indigo-100 tw:text-utility-indigo-600',
  },
  fuchsia: {
    wash: 'tw:bg-[linear-gradient(180deg,var(--tw-color-utility-fuchsia-50)_0,var(--tw-background-color-surface)_120px)]',
    tile: 'tw:bg-utility-fuchsia-100 tw:text-utility-fuchsia-600',
  },
  pink: {
    wash: 'tw:bg-[linear-gradient(180deg,var(--tw-color-utility-pink-50)_0,var(--tw-background-color-surface)_120px)]',
    tile: 'tw:bg-utility-pink-100 tw:text-utility-pink-600',
  },
  error: {
    wash: 'tw:bg-[linear-gradient(180deg,var(--tw-color-utility-error-50)_0,var(--tw-background-color-surface)_120px)]',
    tile: 'tw:bg-utility-error-100 tw:text-utility-error-600',
  },
  warning: {
    wash: 'tw:bg-[linear-gradient(180deg,var(--tw-color-utility-warning-50)_0,var(--tw-background-color-surface)_120px)]',
    tile: 'tw:bg-utility-warning-100 tw:text-utility-warning-600',
  },
  success: {
    wash: 'tw:bg-[linear-gradient(180deg,var(--tw-color-utility-success-50)_0,var(--tw-background-color-surface)_120px)]',
    tile: 'tw:bg-utility-success-100 tw:text-utility-success-600',
  },
});

// Outer halo in the status background, inner dot in the status foreground:
// two filled circles instead of a box-shadow halo, which WebKit does not snap.
const STATUS_DOT = sortCx({
  success: { halo: 'tw:bg-success-primary', dot: 'tw:bg-fg-success-secondary' },
  warning: { halo: 'tw:bg-warning-primary', dot: 'tw:bg-fg-warning-secondary' },
  error: { halo: 'tw:bg-error-primary', dot: 'tw:bg-fg-error-secondary' },
  deleted: { halo: 'tw:bg-error-primary', dot: 'tw:bg-fg-error-secondary' },
  brand: { halo: 'tw:bg-brand-primary', dot: 'tw:bg-fg-brand-secondary' },
  gray: { halo: 'tw:bg-tertiary', dot: 'tw:bg-fg-quaternary' },
});

const TONE_TEXT: Record<ContextCardTone, TypographyColor> = {
  error: 'danger',
  warning: 'warning',
  success: 'success',
};

const CardColorContext = createContext<CardColor>('blue');

const resolveColor = (family: ContextCardFamily, tone?: ContextCardTone) =>
  tone ?? FAMILY_COLOR[family];

// The strip sits below the card on a tinted frame, in the status colour.
const STRIP_STYLES = sortCx({
  error: {
    frame: 'tw:bg-utility-error-100',
    text: 'tw:text-error-primary',
    icon: 'tw:text-fg-error-primary',
  },
  warning: {
    frame: 'tw:bg-utility-warning-100',
    text: 'tw:text-warning-primary',
    icon: 'tw:text-fg-warning-primary',
  },
  success: {
    frame: 'tw:bg-utility-success-100',
    text: 'tw:text-success-primary',
    icon: 'tw:text-fg-success-primary',
  },
});

interface StripSlot {
  node: HTMLDivElement | null;
  setTone: (tone: ContextCardTone | null) => void;
}

const StripContext = createContext<StripSlot>({
  node: null,
  setTone: () => undefined,
});

// The tone a slot sets once its data has loaded (`ContextCard.Tone`); the
// root's own `tone` prop still wins.
const ToneContext = createContext<(tone: ContextCardTone | null) => void>(
  () => undefined
);

const ContextCardRoot = ({
  family,
  tone,
  children,
  className,
  ...props
}: ContextCardProps) => {
  const [slotTone, setSlotTone] = useState<ContextCardTone | null>(null);
  const effectiveTone = tone ?? slotTone ?? undefined;
  const color = resolveColor(family, effectiveTone);
  const [stripNode, setStripNode] = useState<HTMLDivElement | null>(null);
  const [stripTone, setStripTone] = useState<ContextCardTone | null>(null);
  const strip = useMemo(
    () => ({ node: stripNode, setTone: setStripTone }),
    [stripNode]
  );

  return (
    <CardColorContext.Provider value={color}>
      <ToneContext.Provider value={setSlotTone}>
        <StripContext.Provider value={strip}>
          <div
            className={cx(
              // Fixed width, height from content, never scrolls: no max-height
              // and no overflow. With a strip, the frame shows below the card in
              // the strip's tone.
              'tw:box-border tw:flex tw:w-89 tw:flex-col tw:rounded-3xl tw:shadow-lg',
              stripTone && STRIP_STYLES[stripTone].frame
            )}
            data-strip={stripTone ?? undefined}
            data-testid="context-card-frame">
            <div
              data-family={family}
              data-testid="context-card"
              data-tone={effectiveTone}
              {...props}
              className={cx(
                'tw:box-border tw:flex tw:w-full tw:flex-col tw:gap-3.5 tw:rounded-3xl tw:bg-surface tw:p-4.5 tw:text-primary',
                'tw:outline-1 tw:-outline-offset-1 tw:outline-secondary',
                // A preview: nothing inside reacts to the pointer (no chip, badge,
                // avatar or caller-supplied node can open a popover or show a
                // tooltip), except the card's own controls, which carry
                // `data-card-control`, and links, which go to the entity they
                // name (ADR:2026-12-11-the-entity-hover-card-links-what-it-names).
                // The surface itself keeps the pointer, so the hover card stays
                // open while the pointer is over it.
                // pointer-events is inherited, so a control or link must turn it
                // back on, or it takes `none` from its parent.
                'tw:[&_*:not([data-card-control],a[href])]:pointer-events-none tw:[&_:is([data-card-control],a[href])]:pointer-events-auto',
                COLOR_STYLES[color].wash,
                className
              )}>
              {children}
            </div>
            <div ref={setStripNode} />
          </div>
        </StripContext.Provider>
      </ToneContext.Provider>
    </CardColorContext.Provider>
  );
};

const StatusTime = ({ time }: { time: ContextCardStatusProps['time'] }) => {
  const { i18n } = useCoreTranslation();
  const formatted =
    time === undefined ? undefined : formatStatusTime(time, i18n.language);

  return formatted ? (
    <Box
      align="center"
      className="tw:shrink-0 tw:gap-1.25 tw:text-fg-quaternary">
      <Clock aria-hidden size={12} />
      <Typography color="secondary" size="text-xs">
        <time dateTime={new Date(time as Date).toISOString()}>
          {formatted.text}
        </time>
      </Typography>
    </Box>
  ) : null;
};

const StatusDot = ({ status }: { status: ContextCardStatusType }) => (
  <span
    aria-hidden
    className={cx(
      'tw:flex tw:size-3.5 tw:shrink-0 tw:items-center tw:justify-center tw:rounded-full',
      STATUS_DOT[status].halo
    )}
    data-status={status}
    data-testid="context-card-status-dot">
    <span className={cx('tw:size-2 tw:rounded-full', STATUS_DOT[status].dot)} />
  </span>
);

const ContextCardStatus = ({ status, label, time }: ContextCardStatusProps) => {
  const { t } = useCoreTranslation();
  const isDeleted = status === 'deleted';

  return (
    <Box
      align="center"
      data-testid="context-card-status"
      gap={2}
      justify="between">
      <Box align="center" className="tw:min-w-0" gap={2}>
        <StatusDot status={status} />
        <Typography
          ellipsis
          color={isDeleted ? 'danger' : undefined}
          size="text-xs"
          weight="medium">
          {label ?? (isDeleted ? t('label.deleted') : null)}
        </Typography>
      </Box>
      <StatusTime time={time} />
    </Box>
  );
};

const HeaderIcon = ({
  icon,
  iconSrc,
  typeLabel,
}: Pick<ContextCardHeaderProps, 'icon' | 'iconSrc' | 'typeLabel'>) => {
  const color = useContext(CardColorContext);
  const [failedSrc, setFailedSrc] = useState<string>();
  const logo = iconSrc && iconSrc !== failedSrc ? iconSrc : undefined;
  let tile = null;

  if (logo || isReactComponent(icon)) {
    const Icon = isReactComponent(icon) ? icon : undefined;
    tile = (
      <span
        aria-hidden={typeLabel ? undefined : true}
        aria-label={typeLabel}
        className={cx(
          'tw:flex tw:size-10 tw:shrink-0 tw:items-center tw:justify-center tw:rounded-xl',
          COLOR_STYLES[color].tile
        )}
        data-testid="context-card-icon-tile"
        role={typeLabel ? 'img' : undefined}>
        {logo ? (
          <img
            alt=""
            className="tw:size-6 tw:object-contain"
            data-testid="context-card-icon-logo"
            src={logo}
            onError={() => setFailedSrc(logo)}
          />
        ) : (
          Icon && <Icon className="tw:size-5" />
        )}
      </span>
    );
  } else if (icon) {
    // The avatar repeats the title's name, so the wrapper names the entity
    // type instead, the same as the glyph tile.
    tile = (
      <span
        aria-label={typeLabel}
        className="tw:flex tw:shrink-0"
        role={typeLabel ? 'img' : undefined}>
        {icon as ReactNode}
      </span>
    );
  }

  return tile;
};

const PathSegment = ({
  item,
}: {
  item: ReturnType<typeof collapsePath>[number];
}) =>
  item.isCollapsed ? (
    <Typography
      className="tw:shrink-0"
      color="secondary"
      data-testid="context-card-path-collapsed"
      size="text-xs">
      <span aria-hidden>…</span>
      <span className="tw:sr-only">{item.label}</span>
    </Typography>
  ) : (
    <Typography
      className="tw:max-w-30 tw:min-w-0"
      color="secondary"
      ellipsis={{ rows: 1 }}
      size="text-xs">
      {item.label}
    </Typography>
  );

const ContextCardHeader = ({
  icon,
  iconSrc,
  typeLabel,
  title,
  titleBadge,
  path = [],
}: ContextCardHeaderProps) => {
  const items = collapsePath(path);

  return (
    <Box align="center" data-testid="context-card-header" gap={3}>
      <HeaderIcon icon={icon} iconSrc={iconSrc} typeLabel={typeLabel} />
      <Box className="tw:min-w-0 tw:flex-1" direction="col" justify="center">
        <Box align="center" className="tw:min-w-0" gap={2} wrap="nowrap">
          <Typography
            className="tw:min-w-0"
            data-testid="context-card-title"
            ellipsis={{ rows: 1 }}
            size="text-lg"
            weight="semibold">
            {title}
          </Typography>
          {titleBadge && (
            <span
              className="tw:flex tw:shrink-0"
              data-testid="context-card-title-badge">
              {titleBadge}
            </span>
          )}
        </Box>
        {items.length > 0 && (
          <Box
            align="center"
            className="tw:min-w-0 tw:overflow-hidden"
            data-testid="context-card-path"
            gap={1}
            wrap="nowrap">
            {items.map((item, index) => (
              <Fragment key={`${index}-${item.label}`}>
                {index > 0 && (
                  <ChevronRight
                    aria-hidden
                    className="tw:shrink-0 tw:text-fg-quaternary"
                    size={12}
                  />
                )}
                <PathSegment item={item} />
              </Fragment>
            ))}
          </Box>
        )}
      </Box>
    </Box>
  );
};

const ContextCardDescription = ({
  text,
  viewMoreHref,
  onViewMore,
}: ContextCardDescriptionProps) => {
  const { t } = useCoreTranslation();
  const textRef = useRef<HTMLElement>(null);
  const [isClamped, setIsClamped] = useState(false);
  const visibleText = stripMarkdown(text);

  useLayoutEffect(() => {
    const element = textRef.current;
    const measure = () =>
      setIsClamped(
        !!element && element.scrollHeight > element.clientHeight + 1
      );
    measure();
    const observer = element ? new ResizeObserver(measure) : undefined;
    if (element) {
      observer?.observe(element);
    }

    return () => observer?.disconnect();
  }, [visibleText]);

  const canViewMore = isClamped && (viewMoreHref || onViewMore);

  return visibleText ? (
    <Box align="start" className="tw:gap-0.5" direction="col">
      <Typography
        as="p"
        color="secondary"
        data-testid="context-card-description"
        ellipsis={{ rows: 2 }}
        ref={textRef}
        size="text-sm">
        {visibleText}
      </Typography>
      {canViewMore && (
        <Button
          data-card-control
          color="link-color"
          data-testid="context-card-view-more"
          href={viewMoreHref}
          size="sm"
          onPress={onViewMore}>
          {t('label.view-more')}
        </Button>
      )}
    </Box>
  ) : null;
};

const PillValue = ({ pill }: { pill: ContextCardPill }) => {
  const { i18n } = useCoreTranslation();
  const valueClassName = cx(
    'tw:min-w-0',
    !pill.tone && pill.unavailableReason === undefined && 'tw:text-primary'
  );
  const color = pill.tone ? TONE_TEXT[pill.tone] : undefined;
  let value;

  if (pill.unavailableReason !== undefined) {
    value = (
      <Typography
        className="tw:min-w-0 tw:text-primary"
        data-testid="context-card-pill-value"
        ellipsis={{ rows: 1 }}
        size="text-xs"
        weight="semibold">
        {UNAVAILABLE_VALUE}
        {pill.unavailableReason && (
          <span className="tw:sr-only">{pill.unavailableReason}</span>
        )}
      </Typography>
    );
  } else if (typeof pill.value === 'number') {
    const formatted = formatCompactNumber(pill.value, i18n.language);
    value = (
      <Typography
        className={valueClassName}
        color={color}
        data-testid="context-card-pill-value"
        ellipsis={{ rows: 1 }}
        size="text-xs"
        weight="semibold">
        {formatted.text}
      </Typography>
    );
  } else if (pill.value instanceof Date) {
    value = (
      <Typography
        className={valueClassName}
        color={color}
        data-testid="context-card-pill-value"
        ellipsis={{ rows: 1 }}
        size="text-xs"
        weight="semibold">
        <time dateTime={pill.value.toISOString()}>
          {formatStatusTime(pill.value, i18n.language)?.text}
        </time>
      </Typography>
    );
  } else {
    value = (
      <Typography
        className={valueClassName}
        color={color}
        data-testid="context-card-pill-value"
        ellipsis={{ rows: 1 }}
        size="text-xs"
        weight="semibold">
        {pill.value}
      </Typography>
    );
  }

  return pill.href && pill.unavailableReason === undefined ? (
    <AriaLink
      className="tw:flex tw:min-w-0 tw:rounded-xs tw:underline-offset-2 tw:outline-focus-ring tw:hover:underline tw:focus-visible:outline-2 tw:focus-visible:outline-offset-1"
      data-testid="context-card-pill-link"
      href={pill.href}>
      {value}
    </AriaLink>
  ) : (
    value
  );
};

const ContextCardPills = ({ pills }: ContextCardPillsProps) => {
  const visible = getVisiblePills(pills);
  const isLoading = visible.some((pill) => pill.isLoading);

  return visible.length > 0 ? (
    <Box
      align="center"
      aria-busy={isLoading || undefined}
      className="tw:gap-1.5"
      data-testid="context-card-pills"
      wrap="wrap">
      {visible.map((pill, index) =>
        pill.isLoading ? (
          <span
            data-testid="context-card-pill-skeleton"
            key={pill.id ?? `${index}-${pill.label}`}>
            <Skeleton
              className="tw:rounded-lg"
              height={26}
              variant="rounded"
              width={96}
            />
          </span>
        ) : (
          <span
            className="tw:box-border tw:inline-flex tw:max-w-50 tw:items-center tw:gap-1 tw:rounded-lg tw:border tw:border-secondary tw:bg-secondary tw:px-2.25 tw:py-1 tw:text-xs"
            data-testid="context-card-pill"
            key={pill.id ?? `${index}-${pill.label}`}>
            <Typography
              className="tw:shrink-0"
              color="secondary"
              size="text-xs">
              {pill.label}:
            </Typography>
            <PillValue pill={pill} />
          </span>
        )
      )}
    </Box>
  ) : null;
};

const RowValue = ({ row }: { row: ContextCardRow }) => {
  let value;

  if (row.kind === 'people') {
    value = (
      <Owner
        avatarSize={24}
        interactive={row.isStatic ? false : 'links'}
        isCompactView={false}
        maxVisibleOwners={3}
        owners={row.people}
        showLabel={false}
      />
    );
  } else if (row.kind === 'chips') {
    const { shown, hidden } = splitChips(row.chips);
    value = (
      <>
        {shown.map((chip) => (
          <Fragment key={chip.id}>{chip.node}</Fragment>
        ))}
        {hidden.length > 0 && (
          <Badge
            color="gray"
            data-testid="context-card-chips-more"
            size="sm"
            type="color">
            +{hidden.length}
          </Badge>
        )}
      </>
    );
  } else {
    value = row.content;
  }

  return value;
};

const ContextCardRows = ({ rows }: ContextCardRowsProps) => {
  const visible = getVisibleRows(rows);

  return visible.length > 0 ? (
    <>
      <Divider dashed />
      <div
        className="tw:grid tw:grid-cols-[max-content_minmax(0,1fr)] tw:items-center tw:gap-x-3 tw:gap-y-2"
        data-testid="context-card-rows">
        {visible.map((row) => (
          <Fragment key={row.id}>
            <Typography
              className="tw:flex tw:min-h-6 tw:items-center tw:whitespace-nowrap"
              color="secondary"
              data-testid="context-card-row-label"
              size="text-xs">
              {row.label}
            </Typography>
            <Box
              align="center"
              className="tw:min-w-0 tw:gap-1.5"
              data-testid={`context-card-row-${row.id}`}
              wrap="wrap">
              <RowValue row={row} />
            </Box>
          </Fragment>
        ))}
      </div>
    </>
  ) : null;
};

const ContextCardVisual = ({
  children,
  direction = 'row',
}: ContextCardVisualProps) =>
  children ? (
    <Box
      align={direction === 'row' ? 'center' : 'stretch'}
      className="tw:gap-1.5"
      data-testid="context-card-visual"
      direction={direction}
      wrap={direction === 'row' ? 'wrap' : undefined}>
      {children}
    </Box>
  ) : null;

// Same surface as a pill. Line breaks collapse, so a multi-line query reads as one line.
const ContextCardCode = ({ children }: ContextCardCodeProps) =>
  children?.trim() ? (
    <code
      className="tw:box-border tw:block tw:min-w-0 tw:truncate tw:rounded-lg tw:border tw:border-secondary tw:bg-secondary tw:px-2.5 tw:py-2 tw:font-mono tw:text-xs tw:text-secondary"
      data-testid="context-card-code">
      {children}
    </code>
  ) : null;

const ContextCardPager = ({
  page,
  total,
  label,
  onPageChange,
}: ContextCardPagerProps) => {
  const { t } = useCoreTranslation();

  return (
    <Box
      align="center"
      className="tw:-mt-2 tw:-mr-1.5 tw:-mb-1"
      data-testid="context-card-pager"
      gap={2}
      justify="between">
      <Typography ellipsis color="secondary" size="text-xs" weight="semibold">
        {label}
      </Typography>
      <Box align="center" className="tw:shrink-0 tw:gap-0.5">
        <ButtonUtility
          data-card-control
          aria-label={t('label.previous')}
          color="tertiary"
          data-testid="context-card-pager-previous"
          icon={ChevronLeft}
          isDisabled={page <= 1}
          size="sm"
          onPress={() => onPageChange(page - 1)}
        />
        <Typography
          aria-live="polite"
          color="secondary"
          data-testid="context-card-pager-position"
          size="text-xs"
          weight="medium">
          {page} / {total}
        </Typography>
        <ButtonUtility
          data-card-control
          aria-label={t('label.next')}
          color="tertiary"
          data-testid="context-card-pager-next"
          icon={ChevronRight}
          isDisabled={page >= total}
          size="sm"
          onPress={() => onPageChange(page + 1)}
        />
      </Box>
    </Box>
  );
};

// A plain note, not an Alert: an Alert carries role="alert", which would
// announce the message every time the hover card opens. The card sits one step
// off the bg-surface card (ADR:2026-11-05-nested-cards-sit-one-step-off-their-panel).
const ContextCardNoAccess = () => {
  const { t } = useCoreTranslation();

  return (
    <Card
      className="tw:rounded-lg tw:px-3 tw:py-2.5"
      color="secondary"
      data-testid="context-card-no-access"
      variant="ghost">
      <Box align="center" className="tw:text-fg-quaternary" gap={2}>
        <Lock01 aria-hidden className="tw:shrink-0" size={14} />
        <Typography color="secondary" size="text-xs">
          {t('message.no-access-to-asset')}
        </Typography>
      </Box>
    </Card>
  );
};

/**
 * A one-line notice below the card, such as an open incident. It renders into
 * the frame outside the card surface and tints the frame in its tone, so it
 * can sit anywhere among the card's children.
 */
const ContextCardStrip = ({
  tone = 'error',
  children,
}: ContextCardStripProps) => {
  const { node, setTone } = useContext(StripContext);

  useLayoutEffect(() => {
    setTone(tone);

    return () => setTone(null);
  }, [setTone, tone]);

  return node
    ? createPortal(
        <Box
          align="center"
          className="tw:gap-1.75 tw:px-4 tw:pt-2.25 tw:pb-2.5"
          data-testid="context-card-strip"
          justify="center">
          <Alert
            aria-hidden
            className={cx('tw:shrink-0', STRIP_STYLES[tone].icon)}
            size={14}
          />
          <Typography
            ellipsis
            className={STRIP_STYLES[tone].text}
            size="text-xs"
            weight="semibold">
            {children}
          </Typography>
        </Box>,
        node
      )
    : null;
};

/**
 * Tints the card (wash and icon tile) in a status tone once its data says so,
 * such as a failed test case. Renders nothing; the card's `tone` prop wins.
 */
const ContextCardTone = ({ tone }: ContextCardToneProps) => {
  const setTone = useContext(ToneContext);

  useLayoutEffect(() => {
    setTone(tone);

    return () => setTone(null);
  }, [setTone, tone]);

  return null;
};

/**
 * The entity hover card's face: a 356 px soft card with a family-colour wash.
 * It renders without a trigger; `ContextHoverCard` puts it in a `HoverCard`.
 * Each slot applies its own rule, so callers pass data, not layout.
 */
export const ContextCard = Object.assign(ContextCardRoot, {
  Status: ContextCardStatus,
  Header: ContextCardHeader,
  Description: ContextCardDescription,
  Pills: ContextCardPills,
  Visual: ContextCardVisual,
  Code: ContextCardCode,
  Rows: ContextCardRows,
  Pager: ContextCardPager,
  NoAccess: ContextCardNoAccess,
  Strip: ContextCardStrip,
  Tone: ContextCardTone,
});
