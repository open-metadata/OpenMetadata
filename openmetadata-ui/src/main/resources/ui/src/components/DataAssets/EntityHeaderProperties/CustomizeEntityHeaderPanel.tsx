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
import {
  Badge,
  Button,
  CloseButton,
  FeaturedIcon,
  Input,
  Tabs,
  Toggle,
  Tooltip,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  DotsGrid,
  Info,
  Lock01,
  Search,
  Sliders02,
} from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { memo, ReactNode, useCallback, useId, useMemo, useState } from 'react';
import {
  Button as AriaButton,
  DropIndicator,
  GridList,
  GridListItem,
  Heading,
  Key,
  useDragAndDrop,
} from 'react-aria-components';
import { useTranslation } from 'react-i18next';
import {
  COLLAPSED_HEADER_PROPERTY_COUNT,
  ENUM_CUSTOM_PROPERTY_TYPE,
  HeaderPropertyFilter,
  HEADER_CUSTOM_PROPERTY_TYPES,
  HEADER_PROPERTY_SEARCH_DEBOUNCE_MS,
} from '../../../constants/EntityHeaderProperties.constants';
import { EntityHeader } from '../../../generated/system/ui/page';
import { useDebouncedValue } from '../../../hooks/common/useDebouncedValue';
import {
  getDefaultEntityHeader,
  getPinnedHeaderProperties,
  isCustomHeaderProperty,
  matchesHeaderPropertyFilter,
  moveHeaderProperties,
  toggleHeaderProperty,
} from '../../../utils/EntityHeaderProperties.utils';
import { getPropertyTypeBadge } from '../../Settings/CustomProperty/CustomPropertyTable.utils';
import {
  CustomizeEntityHeaderPanelProps,
  HeaderProperty,
} from './EntityHeaderProperties.types';

const HEADER_PROPERTY_DRAG_TYPE = 'application/x-om-header-property';

const FILTER_LABEL_KEYS: Record<HeaderPropertyFilter, string> = {
  [HeaderPropertyFilter.All]: 'label.all',
  [HeaderPropertyFilter.Standard]: 'label.standard',
  [HeaderPropertyFilter.Custom]: 'label.custom',
};

const ROW_CLASS_NAME =
  'tw:flex tw:items-center tw:gap-2 tw:rounded-lg tw:border tw:border-secondary tw:py-1.5';

const OFFSCREEN_ROW_CLASS_NAME =
  'tw:[content-visibility:auto] tw:[contain-intrinsic-size:auto_22px]';

const ListHeading = ({
  title,
  caption,
}: {
  title: string;
  caption?: string;
}) => (
  <div className="tw:flex tw:items-baseline tw:justify-between tw:gap-2 tw:pt-4 tw:pb-2">
    <h3 className="tw:m-0 tw:text-sm tw:font-semibold tw:text-primary">
      {title}
    </h3>
    {caption && (
      <Typography as="span" className="tw:text-quaternary" size="text-xs">
        {caption}
      </Typography>
    )}
  </div>
);

const EmptyListNote = ({ children }: { children: ReactNode }) => (
  <Typography
    as="p"
    className="tw:px-2 tw:py-2.5 tw:text-quaternary"
    size="text-sm">
    {children}
  </Typography>
);

const PropertyLabel = ({
  property,
  isPinned,
}: {
  property: HeaderProperty;
  isPinned: boolean;
}) => {
  const { t } = useTranslation();

  return (
    <span className="tw:flex tw:min-w-0 tw:flex-1 tw:items-center tw:gap-2">
      <Typography
        as="span"
        className={isPinned ? 'tw:text-primary' : 'tw:text-secondary'}
        ellipsis={{ tooltip: true }}
        size="text-sm"
        weight="medium">
        {property.label}
      </Typography>
      {isCustomHeaderProperty(property) && (
        <Badge color="purple" size="sm" type="color">
          {property.customPropertyType}
        </Badge>
      )}
      {isPinned && property.isEmpty && (
        <Typography
          as="span"
          className="tw:shrink-0 tw:text-quaternary"
          size="text-xs">
          {t('label.empty')}
        </Typography>
      )}
    </span>
  );
};

const PropertyToggle = ({
  property,
  isPinned,
  onToggle,
}: {
  property: HeaderProperty;
  isPinned: boolean;
  onToggle: (id: string) => void;
}) => {
  const { t } = useTranslation();

  return (
    <Toggle
      aria-label={t('label.show-entity-in-header', { entity: property.label })}
      data-testid={`header-property-toggle-${property.id}`}
      isSelected={isPinned}
      size="sm"
      onChange={() => onToggle(property.id)}
    />
  );
};

const UnpinnedPropertyRow = memo(
  ({
    property,
    onToggle,
  }: {
    property: HeaderProperty;
    onToggle: (id: string) => void;
  }) => (
    <li
      className={classNames(
        ROW_CLASS_NAME,
        OFFSCREEN_ROW_CLASS_NAME,
        'tw:bg-secondary_subtle tw:pr-2 tw:pl-3'
      )}
      data-testid={`unpinned-header-property-${property.id}`}>
      <PropertyLabel isPinned={false} property={property} />
      <PropertyToggle
        isPinned={false}
        property={property}
        onToggle={onToggle}
      />
    </li>
  )
);

const UnsupportedPropertyRow = memo(
  ({
    property,
    supportedTypes,
  }: {
    property: HeaderProperty;
    supportedTypes: string;
  }) => {
    const { t } = useTranslation();

    return (
      <li
        className={classNames(
          ROW_CLASS_NAME,
          OFFSCREEN_ROW_CLASS_NAME,
          'tw:border-dashed tw:bg-disabled_subtle tw:pr-2 tw:pl-3'
        )}
        data-testid={`unsupported-header-property-${property.id}`}>
        <Lock01
          aria-hidden
          className="tw:shrink-0 tw:text-fg-disabled"
          size={16}
        />
        <span className="tw:flex tw:min-w-0 tw:flex-1 tw:items-center tw:gap-2">
          <Typography
            as="span"
            className="tw:text-disabled"
            ellipsis={{ tooltip: true }}
            size="text-sm"
            weight="medium">
            {property.label}
          </Typography>
          <Badge color="gray" size="sm" type="color">
            {property.customPropertyType}
          </Badge>
        </span>
        <Tooltip
          arrow
          description={t('message.header-supported-property-types', {
            types: supportedTypes,
          })}
          title={t('message.entity-cant-be-shown-in-header', {
            entity: property.customPropertyType,
          })}>
          <Toggle
            isDisabled
            aria-label={t('label.show-entity-in-header', {
              entity: property.label,
            })}
            data-testid={`header-property-toggle-${property.id}`}
            isSelected={false}
            size="sm"
          />
        </Tooltip>
      </li>
    );
  }
);

const UnpinnedSection = ({
  properties,
  hasPinned,
  onToggle,
}: {
  properties: HeaderProperty[];
  hasPinned: boolean;
  onToggle: (id: string) => void;
}) => {
  const { t } = useTranslation();

  if (!hasPinned && properties.length === 0) {
    return null;
  }

  return (
    <>
      <ListHeading
        caption={t('message.still-on-custom-properties-tab')}
        title={t('label.not-in-header')}
      />
      <ul
        className="tw:m-0 tw:flex tw:list-none tw:flex-col tw:gap-0.5 tw:p-0"
        data-testid="unpinned-header-properties">
        {properties.map((property) => (
          <UnpinnedPropertyRow
            key={property.id}
            property={property}
            onToggle={onToggle}
          />
        ))}
      </ul>
      {properties.length === 0 && (
        <EmptyListNote>
          {t('message.every-matching-property-in-header')}
        </EmptyListNote>
      )}
    </>
  );
};

const UnsupportedSection = ({
  properties,
  supportedTypes,
}: {
  properties: HeaderProperty[];
  supportedTypes: string;
}) => {
  const { t } = useTranslation();

  if (properties.length === 0) {
    return null;
  }

  return (
    <>
      <ListHeading title={t('label.cant-be-shown-in-header')} />
      <ul
        className="tw:m-0 tw:flex tw:list-none tw:flex-col tw:gap-0.5 tw:p-0"
        data-testid="unsupported-header-properties">
        {properties.map((property) => (
          <UnsupportedPropertyRow
            key={property.id}
            property={property}
            supportedTypes={supportedTypes}
          />
        ))}
      </ul>
    </>
  );
};

const FitMarker = () => {
  const { t } = useTranslation();

  return (
    <div
      className="tw:my-2 tw:flex tw:items-center tw:gap-2 tw:px-2"
      data-testid="header-properties-fit-marker"
      role="note">
      <span className="tw:flex-1 tw:border-t tw:border-dashed tw:border-brand" />
      <Typography
        as="span"
        className="tw:shrink-0 tw:text-brand-secondary"
        size="text-xs"
        weight="medium">
        {t('message.header-properties-fit-in-one-line')}
      </Typography>
      <span className="tw:flex-1 tw:border-t tw:border-dashed tw:border-brand" />
    </div>
  );
};

const ShowEmptyOption = ({
  isSelected,
  onChange,
}: {
  isSelected: boolean;
  onChange: (isSelected: boolean) => void;
}) => {
  const { t } = useTranslation();
  const labelId = useId();

  return (
    <div className="tw:flex tw:items-center tw:gap-3">
      <div className="tw:flex tw:min-w-0 tw:flex-1 tw:items-center tw:gap-1">
        <Typography
          as="span"
          className="tw:text-secondary"
          id={labelId}
          size="text-sm"
          weight="medium">
          {t('label.show-empty-property-plural')}
        </Typography>
        <Tooltip
          arrow
          title={t('message.show-empty-header-properties-description')}
          triggerClassName="tw:flex tw:rounded-sm tw:text-fg-quaternary">
          <Info
            aria-label={t('message.show-empty-header-properties-description')}
            size={16}
          />
        </Tooltip>
      </div>
      <Toggle
        aria-labelledby={labelId}
        data-testid="show-empty-header-properties"
        isSelected={isSelected}
        size="sm"
        onChange={onChange}
      />
    </div>
  );
};

const CustomizeEntityHeaderPanel = ({
  personaName = '',
  properties,
  entityHeader,
  onApply,
  onClose,
}: CustomizeEntityHeaderPanelProps) => {
  const { t, i18n } = useTranslation();
  const [draft, setDraft] = useState<EntityHeader>(entityHeader);
  const [query, setQuery] = useState('');
  const [filter, setFilter] = useState(HeaderPropertyFilter.All);
  const debouncedQuery = useDebouncedValue(
    query,
    HEADER_PROPERTY_SEARCH_DEBOUNCE_MS
  );

  const isFiltered =
    filter !== HeaderPropertyFilter.All || debouncedQuery.trim() !== '';

  const supportedTypes = useMemo(
    () =>
      new Intl.ListFormat(i18n.language, { type: 'conjunction' }).format(
        HEADER_CUSTOM_PROPERTY_TYPES.map((name) => {
          const { label } = getPropertyTypeBadge(
            { id: name, name, type: 'type' },
            t
          );

          return name === ENUM_CUSTOM_PROPERTY_TYPE
            ? t('label.entity-single-select', { entity: label })
            : label;
        })
      ),
    [i18n.language, t]
  );

  const { pinned, unpinned, unsupported, rankById, fittingIds, lastFittingId } =
    useMemo(() => {
      const pinnedProperties = getPinnedHeaderProperties(properties, draft);
      const pinnedIds = new Set(pinnedProperties.map(({ id }) => id));
      // The persona's header serves every entity of the type, so the fit is
      // counted on the pinned order, not on which values this preview has.
      const fitting = pinnedProperties
        .slice(0, COLLAPSED_HEADER_PROPERTY_COUNT)
        .map(({ id }) => id);
      const matches = (property: HeaderProperty) =>
        matchesHeaderPropertyFilter(property, filter, debouncedQuery);

      const others = properties.filter(
        (property) => !pinnedIds.has(property.id) && matches(property)
      );

      return {
        pinned: pinnedProperties.filter(matches),
        unpinned: others.filter(({ isUnsupported }) => !isUnsupported),
        unsupported: others.filter(({ isUnsupported }) => isUnsupported),
        rankById: new Map(pinnedProperties.map(({ id }, i) => [id, i + 1])),
        fittingIds: new Set(fitting),
        lastFittingId:
          pinnedProperties.length > fitting.length ? fitting.at(-1) : undefined,
      };
    }, [properties, draft, filter, debouncedQuery]);

  const hasMatches = pinned.length + unpinned.length + unsupported.length > 0;

  const filterCounts = useMemo(
    () =>
      Object.values(HeaderPropertyFilter).map((value) => ({
        value,
        count: properties.filter((property) =>
          matchesHeaderPropertyFilter(property, value, '')
        ).length,
      })),
    [properties]
  );

  const searchLabel = t('label.search-entity', {
    entity: t('label.property-plural'),
  });

  const handleToggle = useCallback(
    (id: string) => setDraft((current) => toggleHeaderProperty(current, id)),
    []
  );

  const { dragAndDropHooks } = useDragAndDrop({
    getItems: (keys) =>
      [...keys].map((key) => ({ [HEADER_PROPERTY_DRAG_TYPE]: String(key) })),
    onReorder: ({ keys, target }) =>
      setDraft((current) =>
        moveHeaderProperties(
          current,
          [...keys].map(String),
          String(target.key),
          target.dropPosition
        )
      ),
    renderDropIndicator: (target) => (
      <DropIndicator
        className={({ isDropTarget }) =>
          isDropTarget ? 'tw:h-0.5 tw:rounded-full tw:bg-brand-solid' : ''
        }
        target={target}
      />
    ),
  });

  return (
    <>
      <div className="tw:flex tw:h-18 tw:shrink-0 tw:items-center tw:gap-3 tw:border-b tw:border-secondary tw:pr-4 tw:pl-6">
        <FeaturedIcon color="gray" icon={Sliders02} size="md" theme="modern" />
        <div className="tw:min-w-0 tw:flex-1">
          <Heading
            className="tw:m-0 tw:text-md tw:font-semibold tw:text-primary"
            slot="title">
            {t('label.customize-entity', { entity: t('label.header') })}
          </Heading>
          <Typography
            as="p"
            className="tw:text-tertiary"
            ellipsis={{ tooltip: true }}
            size="text-sm">
            {t('message.entity-header-applies-after-save', {
              persona: personaName,
            })}
          </Typography>
        </div>
        <CloseButton onPress={onClose} />
      </div>

      <div className="tw:flex tw:shrink-0 tw:flex-col tw:gap-4 tw:border-b tw:border-secondary tw:px-6 tw:py-5">
        <div className="tw:flex tw:items-center tw:gap-3">
          <div className="tw:min-w-0 tw:flex-1">
            <Input
              aria-label={searchLabel}
              icon={Search}
              inputDataTestId="header-property-search"
              placeholder={searchLabel}
              value={query}
              onChange={setQuery}
            />
          </div>

          <Tabs
            className="tw:w-auto tw:shrink-0"
            selectedKey={filter}
            onSelectionChange={(key: Key) =>
              setFilter(key as HeaderPropertyFilter)
            }>
            <Tabs.List
              aria-label={t('label.filter-plural')}
              size="sm"
              type="button-border">
              {filterCounts.map(({ value, count }) => (
                <Tabs.Item
                  data-testid={`header-property-filter-${value}`}
                  id={value}
                  key={value}>
                  {t(FILTER_LABEL_KEYS[value])}
                  <span className="tw:text-xs tw:font-medium tw:text-quaternary tw:tabular-nums">
                    {count}
                  </span>
                </Tabs.Item>
              ))}
            </Tabs.List>
          </Tabs>
        </div>

        <ShowEmptyOption
          isSelected={draft.showEmptyProperties ?? true}
          onChange={(showEmptyProperties) =>
            setDraft((current) => ({ ...current, showEmptyProperties }))
          }
        />
      </div>

      <div className="tw:min-h-0 tw:flex-1 tw:overflow-y-auto tw:px-6 tw:pt-2 tw:pb-6">
        {hasMatches ? (
          <>
            <ListHeading
              caption={t('message.drag-to-set-priority')}
              title={t('label.in-header')}
            />
            <GridList
              aria-label={t('label.in-header')}
              className="tw:flex tw:flex-col tw:gap-0.5"
              data-testid="pinned-header-properties"
              dependencies={[rankById, fittingIds, lastFittingId, isFiltered]}
              dragAndDropHooks={dragAndDropHooks}
              items={pinned}
              renderEmptyState={() => (
                <EmptyListNote>
                  {t('message.no-matching-properties-in-header')}
                </EmptyListNote>
              )}>
              {(property) => (
                <GridListItem
                  className={({ isDragging, isFocusVisible }) =>
                    classNames('tw:rounded-lg tw:outline-none', {
                      'tw:opacity-50': isDragging,
                      'tw:outline-2 tw:outline-focus-ring': isFocusVisible,
                    })
                  }
                  data-testid={`pinned-header-property-${property.id}`}
                  id={property.id}
                  textValue={property.label}>
                  <div
                    className={classNames(
                      ROW_CLASS_NAME,
                      'tw:bg-primary_alt tw:px-2'
                    )}>
                    <AriaButton
                      aria-label={t('label.move-the-entity', {
                        entity: property.label,
                      })}
                      className="tw:flex tw:h-6 tw:w-5 tw:cursor-grab tw:items-center tw:justify-center tw:rounded tw:text-fg-quaternary"
                      slot="drag">
                      <DotsGrid size={16} />
                    </AriaButton>
                    <span
                      className={classNames(
                        'tw:flex tw:size-5.5 tw:shrink-0 tw:items-center tw:justify-center tw:rounded-md tw:text-xs tw:font-semibold tw:tabular-nums',
                        fittingIds.has(property.id)
                          ? 'tw:bg-brand-primary tw:text-brand-secondary'
                          : 'tw:bg-secondary tw:text-tertiary'
                      )}>
                      {rankById.get(property.id)}
                    </span>
                    <PropertyLabel isPinned property={property} />
                    <PropertyToggle
                      isPinned
                      property={property}
                      onToggle={handleToggle}
                    />
                  </div>
                  {!isFiltered && property.id === lastFittingId && (
                    <FitMarker />
                  )}
                </GridListItem>
              )}
            </GridList>

            <UnpinnedSection
              hasPinned={pinned.length > 0}
              properties={unpinned}
              onToggle={handleToggle}
            />
            <UnsupportedSection
              properties={unsupported}
              supportedTypes={supportedTypes}
            />
          </>
        ) : (
          <EmptyListNote>{t('message.no-match-found')}</EmptyListNote>
        )}
      </div>

      <div className="tw:flex tw:h-18 tw:shrink-0 tw:items-center tw:gap-3 tw:border-t tw:border-secondary tw:px-6">
        <Button
          className="tw:mr-auto"
          color="tertiary"
          data-testid="reset-header-properties"
          onPress={() => setDraft(getDefaultEntityHeader(properties))}>
          {t('label.reset-header-to-default')}
        </Button>
        <Button color="secondary" onPress={onClose}>
          {t('label.cancel')}
        </Button>
        <Button
          color="primary"
          data-testid="apply-header-properties"
          onPress={() => onApply(draft)}>
          {t('label.apply')}
        </Button>
      </div>
    </>
  );
};

export default CustomizeEntityHeaderPanel;
