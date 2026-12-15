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
import { Badge, ButtonUtility, Input } from '@openmetadata/ui-core-components';
import {
  ArrowUpRight,
  Search,
  XClose,
} from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import NoSearchResultsPlaceholder from '../../EmptyPlaceholder/NoSearchResultsPlaceholder';
import WidgetCard from '../../WidgetCard/WidgetCard';
import { CustomPropertyCard } from '../CustomPropertyCard/CustomPropertyCard';
import {
  hasVersionValue,
  matchesPropertySearch,
} from '../CustomPropertyCard/CustomPropertyCard.utils';
import { CustomPropertyVersionValue } from '../CustomPropertyCard/CustomPropertyVersionValue';
import { CustomPropertiesRightPanelProps } from './CustomPropertiesRightPanel.interface';
import {
  CUSTOM_PROPERTIES_WIDGET_DEFAULT_SIZE,
  CUSTOM_PROPERTIES_WIDGET_MAX_HEIGHT,
} from './CustomPropertiesWidget.constants';
import { LaidOutCustomProperty } from './CustomPropertiesWidget.interface';
import {
  applyPropertyLayout,
  getWidgetDefaultWidth,
} from './CustomPropertiesWidget.utils';
import { CustomPropertyListItem } from './CustomPropertyListItem';

/** Custom properties rendered as a side widget (right panel or persona tab). */
export const CustomPropertiesRightPanel = ({
  properties,
  extension,
  widgetSettings,
  viewAllPath,
  hasEditPermissions,
  isVersionView = false,
  addedKeys = [],
  onValueSave,
}: CustomPropertiesRightPanelProps) => {
  const { t } = useTranslation();
  const [searchText, setSearchText] = useState('');
  const [isSearchOpen, setIsSearchOpen] = useState(false);
  const searchWrapperRef = useRef<HTMLDivElement>(null);
  const searchButtonWrapperRef = useRef<HTMLSpanElement>(null);
  const restoreSearchFocusRef = useRef(false);
  // Persona widgets scroll instead of linking out to the full tab.
  const scrollStyle = widgetSettings
    ? { maxHeight: CUSTOM_PROPERTIES_WIDGET_MAX_HEIGHT }
    : undefined;
  const laidOut = useMemo(
    () =>
      applyPropertyLayout(
        properties,
        widgetSettings?.propertyLayout ?? [],
        getWidgetDefaultWidth
      ),
    [properties, widgetSettings?.propertyLayout]
  );
  const visibleItems = useMemo(
    () =>
      laidOut.filter(({ property }) =>
        matchesPropertySearch(property, searchText)
      ),
    [laidOut, searchText]
  );
  const canEdit = hasEditPermissions && !isVersionView;
  const searchLabel = t('label.search-entity', {
    entity: t('label.property-plural'),
  });

  // Core Input and ButtonUtility drop `ref` under React 18, so focus goes
  // through wrappers. Focus returns to the trigger only on an explicit close.
  useEffect(() => {
    if (isSearchOpen) {
      searchWrapperRef.current?.querySelector('input')?.focus();
    } else if (restoreSearchFocusRef.current) {
      restoreSearchFocusRef.current = false;
      searchButtonWrapperRef.current?.querySelector('button')?.focus();
    }
  }, [isSearchOpen]);

  const closeSearch = () => {
    restoreSearchFocusRef.current = true;
    setSearchText('');
    setIsSearchOpen(false);
  };

  // Small rows sit flush inside the widget card; without the header they need
  // their own border. Large items are full cards in both cases.
  const defaultSize =
    widgetSettings?.size ?? CUSTOM_PROPERTIES_WIDGET_DEFAULT_SIZE;

  const renderItem = (
    { property, width, size = defaultSize }: LaidOutCustomProperty,
    isBordered: boolean
  ) => {
    // A preview row always spans the whole widget so the list stays one
    // column; a full-width card honours the half/full width set on it.
    const isRow = size === 'small' || isVersionView;
    const spanClass = { 'tw:col-span-2': isRow || width === 'full' };

    if (isRow) {
      const value = extension?.[property.name];

      return (
        <CustomPropertyListItem
          className={classNames(spanClass, {
            'tw:rounded-xl tw:border tw:border-secondary tw:bg-primary':
              isBordered,
          })}
          hasEditPermissions={canEdit}
          key={property.name}
          property={property}
          value={value}
          valueContent={
            isVersionView &&
            hasVersionValue(property.propertyType.name, value) ? (
              <CustomPropertyVersionValue
                isAdded={addedKeys.includes(property.name)}
                property={property}
                value={value}
              />
            ) : undefined
          }
          onValueSave={onValueSave}
        />
      );
    }

    return (
      <li
        className={classNames('tw:min-w-0', spanClass, {
          'tw:px-4 tw:py-2': !isBordered,
        })}
        key={property.name}>
        <CustomPropertyCard
          hasEditPermissions={canEdit}
          isCompact={width === 'half'}
          property={property}
          value={extension?.[property.name]}
          onValueSave={onValueSave}
        />
      </li>
    );
  };

  const customTitle = widgetSettings?.title;
  const renamedBadge = useMemo(
    () =>
      customTitle ? (
        <Badge
          color="brand"
          data-testid="custom-properties-widget-renamed"
          size="sm"
          type="pill-color">
          {t('label.renamed')}
        </Badge>
      ) : undefined,
    [customTitle, t]
  );

  if (widgetSettings && !widgetSettings.showHeader) {
    return (
      <ul
        className="tw:m-0 tw:grid tw:list-none tw:grid-cols-2 tw:items-start tw:gap-4 tw:overflow-y-auto tw:p-0"
        data-testid="custom-properties-widget-cards"
        style={scrollStyle}>
        {laidOut.map((item) => renderItem(item, true))}
      </ul>
    );
  }

  const searchField = isSearchOpen ? (
    <div className="tw:w-full" ref={searchWrapperRef}>
      <Input
        aria-label={searchLabel}
        autoComplete="off"
        className="tw:w-full"
        icon={Search}
        inputDataTestId="custom-properties-widget-search"
        placeholder={searchLabel}
        size="sm"
        trailingSlot={
          <ButtonUtility
            className="tw:mr-2"
            data-testid="custom-properties-widget-search-close"
            icon={XClose}
            size="xs"
            tooltip={t('label.close')}
            onClick={closeSearch}
          />
        }
        value={searchText}
        onBlur={() => !searchText && setIsSearchOpen(false)}
        onChange={setSearchText}
        onKeyDown={(event) => event.key === 'Escape' && closeSearch()}
      />
    </div>
  ) : undefined;

  return (
    <WidgetCard
      contentClassName="tw:p-0"
      dataTestId="custom-properties-widget"
      forceExpand={isSearchOpen}
      headerActions={
        <>
          {viewAllPath && (
            <ButtonUtility
              data-testid="custom-properties-widget-view-all"
              href={viewAllPath}
              icon={ArrowUpRight}
              size="sm"
              tooltip={t('label.view-all')}
            />
          )}
          <span className="tw:flex" ref={searchButtonWrapperRef}>
            <ButtonUtility
              data-testid="custom-properties-widget-search-button"
              icon={Search}
              size="sm"
              tooltip={searchLabel}
              onClick={() => setIsSearchOpen(true)}
            />
          </span>
        </>
      }
      headerContent={searchField}
      headerExtra={renamedBadge}
      title={customTitle || t('label.custom-property-plural')}>
      {visibleItems.length ? (
        <ul
          className="tw:m-0 tw:grid tw:list-none tw:grid-cols-2 tw:overflow-y-auto tw:p-0"
          data-testid="custom-properties-widget-list"
          style={scrollStyle}>
          {visibleItems.map((item) => renderItem(item, false))}
        </ul>
      ) : (
        <div className="tw:relative tw:mx-4 tw:min-h-60">
          <NoSearchResultsPlaceholder
            data-testid="no-matching-custom-properties"
            description={t('message.check-spelling-or-try-shorter-term')}
            title={t('message.no-entity-found-for-name', {
              entity: t('label.property-plural'),
              name: searchText,
            })}
          />
        </div>
      )}
    </WidgetCard>
  );
};
