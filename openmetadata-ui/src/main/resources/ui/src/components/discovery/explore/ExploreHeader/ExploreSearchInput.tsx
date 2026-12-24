/*
 *  Copyright 2025 Collate.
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
  Box,
  ButtonUtility,
  Divider,
  Input,
  SelectPopover,
} from '@openmetadata/ui-core-components';
import {
  KeyboardSlash,
  Search,
  XCircle,
} from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import type { FormEvent, ReactNode, RefObject } from 'react';
import { lazy, Suspense, useEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { ReactComponent as IconSuggestionsActive } from '../../../../assets/svg/ic-suggestions-active.svg';
import { ReactComponent as IconSuggestionsBlue } from '../../../../assets/svg/ic-suggestions-blue.svg';
import type { SearchIndex } from '../../../../enums/search.enum';
import {
  isFocusWithinSearchControl,
  isSearchFocusShortcut,
} from './ExploreSearchInput.utils';

const Suggestions = lazy(
  () => import('../../../../components/AppBar/Suggestions')
);

export interface ExploreSearchInputProps {
  searchValue: string;
  suggestionSearch: string;
  isSearchBoxOpen: boolean;
  isNLPActive: boolean;
  isNLPEnabled: boolean;
  searchCriteria?: SearchIndex;
  /** Placeholder text. Defaults to Explore's own. */
  placeholder?: string;
  /** Popover body. Defaults to Explore's entity suggestions. */
  suggestions?: ReactNode;
  /** Render a read-only preview (e.g. the persona customize view). */
  isDisabled?: boolean;
  searchContainerRef: RefObject<HTMLFormElement>;
  onSearchChange: (value: string) => void;
  onSubmit: (event: FormEvent<HTMLFormElement>) => void;
  onSearchBoxOpenChange: (open: boolean) => void;
  onNLPToggle: () => void;
  onClearSearch: () => void;
  onSuggestionSelect: (value: string) => void;
}

const INPUT_WRAPPER_CLASS = classNames(
  'tw:relative tw:flex tw:w-full tw:flex-row tw:place-content-center',
  'tw:place-items-center tw:flex-1 tw:h-full tw:rounded-none tw:border-0',
  'tw:bg-transparent tw:pl-0 tw:[box-shadow:none]! tw:outline-0!',
  'tw:focus-within:outline-0!'
);

const INPUT_FIELD_CONTAINER_CLASS =
  'tw:group tw:flex tw:h-max tw:w-full tw:flex-col tw:items-start tw:justify-start tw:gap-1.5';

const INPUT_CLASS = classNames(
  'tw:m-0 tw:w-full tw:bg-transparent tw:outline-hidden',
  'tw:placeholder:text-sm tw:placeholder:text-placeholder',
  'tw:autofill:rounded-lg tw:autofill:text-primary',
  'tw:px-3 tw:py-2 tw:pl-10 tw:text-xs tw:font-normal tw:text-primary'
);

const INPUT_CONTAINER_CLASS = classNames(
  'tw:flex tw:h-10 tw:w-full tw:items-center tw:gap-2',
  'tw:rounded-lg tw:border tw:border-utility-gray-200 tw:bg-primary',
  'tw:py-[3px] tw:pr-1 tw:pl-2 tw:shadow-xs'
);

const SUGGESTIONS_CONTAINER_CLASS =
  'tw:max-h-[calc(24rem-2rem)] tw:w-full tw:overflow-y-auto';

// Surface, edge and shadow come from the core SelectPopover; only size and padding differ.
const SEARCH_POPOVER_CLASS = 'tw:max-h-96! tw:px-0! tw:py-4!';

const NLP_SUGGESTION_ITEM_CLASS = classNames(
  "tw:[&_[data-testid='ai-query-suggestions']]:w-full!",
  "tw:[&_[data-testid='ai-query-suggestions']>span]:px-6!",
  "tw:[&_[data-testid='nlp-suggestions-button']]:w-full!",
  "tw:[&_[data-testid='nlp-suggestions-button']]:px-6!"
);

const SEARCH_PLACEHOLDER_KEY = 'message.explore-search-placeholder';

/** Explore's own suggestions, unless the caller supplies its own results. */
const PopoverBody = ({
  suggestions,
  isNLPActive,
  isSearchBoxOpen,
  searchCriteria,
  suggestionSearch,
  onSearchBoxOpenChange,
  onSuggestionSelect,
}: Pick<
  ExploreSearchInputProps,
  | 'suggestions'
  | 'isNLPActive'
  | 'isSearchBoxOpen'
  | 'searchCriteria'
  | 'suggestionSearch'
  | 'onSearchBoxOpenChange'
  | 'onSuggestionSelect'
>) => {
  if (suggestions) {
    return <>{suggestions}</>;
  }

  return (
    <Suspense fallback={null}>
      <Suggestions
        isNLPActive={isNLPActive}
        isOpen={isSearchBoxOpen}
        searchCriteria={searchCriteria}
        searchText={suggestionSearch}
        setIsOpen={onSearchBoxOpenChange}
        onSearchTextUpdate={onSuggestionSelect}
      />
    </Suspense>
  );
};

export const ExploreSearchInput = ({
  searchValue,
  suggestionSearch,
  isSearchBoxOpen,
  isNLPActive,
  isNLPEnabled,
  searchCriteria,
  placeholder,
  suggestions,
  isDisabled = false,
  searchContainerRef,
  onSearchChange,
  onSubmit,
  onSearchBoxOpenChange,
  onNLPToggle,
  onClearSearch,
  onSuggestionSelect,
}: ExploreSearchInputProps) => {
  const { t } = useTranslation();
  const isSearchPopoverOpen =
    isSearchBoxOpen && (Boolean(searchValue) || isNLPActive);
  const placeholderText = placeholder ?? t(SEARCH_PLACEHOLDER_KEY);
  const inputRef = useRef<HTMLInputElement>(null);

  useEffect(() => {
    if (isDisabled) {
      return;
    }
    const handleShortcut = (event: KeyboardEvent) => {
      if (!isSearchFocusShortcut(event)) {
        return;
      }
      event.preventDefault();
      inputRef.current?.focus();
    };
    window.addEventListener('keydown', handleShortcut);

    return () => window.removeEventListener('keydown', handleShortcut);
  }, [isDisabled]);

  return (
    <Box className="tw:flex tw:w-full tw:min-w-0 tw:flex-col tw:gap-3">
      {/*
        eslint-disable-next-line jsx-a11y/no-noninteractive-element-interactions --
        onBlur closes the suggestion popover when focus leaves the search
        landmark (relatedTarget check). It is focus management on the form
        itself, not synthetic interactivity added to a non-interactive element.
      */}
      <form
        aria-label={placeholderText}
        className="tw:relative tw:w-full tw:min-w-0"
        data-testid="explore-search-form"
        ref={searchContainerRef}
        role="search"
        onBlur={(event) => {
          if (
            !isFocusWithinSearchControl(
              event.relatedTarget,
              searchContainerRef.current
            )
          ) {
            onSearchBoxOpenChange(false);
          }
        }}
        onSubmit={onSubmit}>
        <div className={INPUT_CONTAINER_CLASS}>
          {isNLPEnabled && (
            <>
              <ButtonUtility
                data-testid="explore-nlp-toggle"
                icon={isNLPActive ? IconSuggestionsActive : IconSuggestionsBlue}
                isDisabled={isDisabled}
                size="lg"
                tooltip={
                  isNLPActive
                    ? t('message.natural-language-search-active')
                    : t('label.use-natural-language-search')
                }
                onClick={onNLPToggle}
              />
              <Divider
                className="tw:h-5 tw:self-center"
                orientation="vertical"
              />
            </>
          )}
          <Input
            data-input-wrapper
            autoComplete="off"
            className={INPUT_FIELD_CONTAINER_CLASS}
            data-testid="explore-search-input"
            fontSize="xs"
            icon={Search}
            iconClassName="tw:text-utility-brand-600"
            inputClassName={INPUT_CLASS}
            isDisabled={isDisabled}
            placeholder={placeholderText}
            ref={inputRef}
            value={searchValue}
            wrapperClassName={INPUT_WRAPPER_CLASS}
            onChange={onSearchChange}
            onFocus={() => onSearchBoxOpenChange(true)}
            onKeyDown={(event) => {
              // Enter submits the query instead of being consumed by popup keyboard handling.
              if (event.key === 'Enter' && !event.nativeEvent.isComposing) {
                event.preventDefault();
                searchContainerRef.current?.requestSubmit();
              }
            }}
          />
          {searchValue && (
            <ButtonUtility
              data-testid="explore-clear-search-button"
              icon={XCircle}
              size="xs"
              tooltip={t('label.clear')}
              onClick={onClearSearch}
            />
          )}
          {!isDisabled && (
            <kbd
              aria-hidden
              className="tw:mr-1 tw:flex tw:items-center"
              data-testid="explore-search-shortcut">
              <Badge
                bordered={false}
                className="tw:bg-tertiary"
                color="gray"
                size="xs"
                type="color">
                <KeyboardSlash className="tw:text-fg-quaternary" size={16} />
              </Badge>
            </kbd>
          )}
        </div>
        {/* Non-modal suggestions keep the search input focused and editable. */}
        <SelectPopover
          isNonModal
          className={SEARCH_POPOVER_CLASS}
          containerPadding={0}
          data-testid="explore-search-popover"
          isOpen={isSearchPopoverOpen}
          placement="bottom"
          size="sm"
          style={{
            overflow: 'hidden',
            width: searchContainerRef.current?.offsetWidth,
          }}
          triggerRef={searchContainerRef}
          onOpenChange={onSearchBoxOpenChange}>
          <div
            className={`${SUGGESTIONS_CONTAINER_CLASS} ${
              isNLPActive ? NLP_SUGGESTION_ITEM_CLASS : ''
            }`}
            data-testid="explore-search-results">
            <PopoverBody
              isNLPActive={isNLPActive}
              isSearchBoxOpen={isSearchBoxOpen}
              searchCriteria={searchCriteria}
              suggestionSearch={suggestionSearch}
              suggestions={suggestions}
              onSearchBoxOpenChange={onSearchBoxOpenChange}
              onSuggestionSelect={onSuggestionSelect}
            />
          </div>
        </SelectPopover>
      </form>
    </Box>
  );
};
