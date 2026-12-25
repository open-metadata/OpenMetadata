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
  Autocomplete,
  Box,
  Button,
  ButtonUtility,
  Input,
  Select,
  SelectItemType,
  Toggle,
} from '@openmetadata/ui-core-components';
import { Trash01 } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { debounce, isEmpty, uniqBy } from 'lodash';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { Key } from 'react-aria-components';
import { useTranslation } from 'react-i18next';
import { Effect } from '../../../generated/events/eventSubscription';
import {
  ALERT_AI_FORM_CLASS_NAMES,
  SEARCHABLE_ARGUMENTS,
} from './AlertAiFormFields.constants';
import {
  AiArgumentAutocompleteProps,
  AiArgumentMultiSelectProps,
  AiArgumentTextInputProps,
  AlertAiRuleSectionProps,
  RuleArgumentFieldProps,
} from './AlertAiFormFields.interface';
import {
  getArgumentPath,
  getCommaSeparatedStringArray,
  getCommaSeparatedValues,
  getListValue,
  getRuleCopy,
  getRuleItems,
  getRuleSectionFlags,
  getRulesWithAddedRule,
  getRulesWithEffect,
  getRulesWithName,
  getRulesWithoutIndex,
  getRuntimeArguments,
  getTextArgumentCopy,
  getValidationPath,
  updateAlertAiValue,
} from './AlertAiFormFieldsPureUtils';
import {
  resolveAlertAiArgumentLabels,
  searchAlertAiArgumentOptions,
} from './AlertAiFormFieldsSearchUtils';
import {
  getSelectArgumentConfig,
  renderSelectItem,
} from './AlertAiFormFieldsSelectUtils';
import AlertAiSection from './AlertAiSection.component';

const getSelectedValueItems = (selectedValues: string[]): SelectItemType[] =>
  selectedValues.map((selectedValue) => ({
    id: selectedValue,
    label: selectedValue,
  }));

const mergeSelectItems = (items: SelectItemType[]) => uniqBy(items, 'id');

/** Search results replace the option list; selected items stay so their labels still resolve. */
const getSearchResultItems = (
  currentItems: SelectItemType[],
  selectedValues: string[],
  nextItems: SelectItemType[]
) =>
  mergeSelectItems([
    ...nextItems,
    ...currentItems.filter((item) => selectedValues.includes(String(item.id))),
    ...getSelectedValueItems(selectedValues),
  ]);

/** Persists the next selected values for a single rule argument input. */
const updateArgumentInput = (
  props: Pick<
    RuleArgumentFieldProps,
    'field' | 'index' | 'name' | 'onChange' | 'value'
  >,
  nextValues: string[]
) => {
  const { field, index, name, onChange, value } = props;
  updateAlertAiValue(
    value,
    onChange,
    getArgumentPath(field, name, index, 'input'),
    nextValues
  );
};

/** Renders a comma-separated text input for rule arguments that accept free-form values. */
const AiArgumentTextInput = ({
  argument,
  testId,
  field,
  isLabelHidden,
  isViewOnly,
  index,
  label,
  name,
  onChange,
  placeholder,
  validationErrors,
  value: formValue,
}: AiArgumentTextInputProps) => {
  const inputValue =
    formValue.input?.[field]?.[name]?.arguments?.[index]?.input;
  const error =
    validationErrors?.[
      getValidationPath('input', field, name, 'arguments', index, 'input')
    ];

  return (
    <div className={ALERT_AI_FORM_CLASS_NAMES.field}>
      <Input
        aria-label={isLabelHidden ? label : undefined}
        data-testid={testId ?? `${argument}-input`}
        hint={error}
        isDisabled={isViewOnly}
        isInvalid={Boolean(error)}
        label={isLabelHidden ? undefined : label}
        placeholder={placeholder}
        size="sm"
        value={getCommaSeparatedValues(inputValue)}
        onChange={(nextValue) =>
          updateAlertAiValue(
            formValue,
            onChange,
            getArgumentPath(field, name, index, 'input'),
            getCommaSeparatedStringArray(nextValue)
          )
        }
      />
    </div>
  );
};

/** Renders a Core UI autocomplete for rule arguments backed by a fixed option set. */
const AiArgumentMultiSelect = ({
  argument,
  testId,
  field,
  isLabelHidden,
  isViewOnly,
  index,
  items,
  label,
  name,
  onChange,
  placeholder,
  validationErrors,
  value,
}: AiArgumentMultiSelectProps) => {
  const inputValue = value.input?.[field]?.[name]?.arguments?.[index]?.input;
  const error =
    validationErrors?.[
      getValidationPath('input', field, name, 'arguments', index, 'input')
    ];
  const selectedValues = getListValue(inputValue);
  const selectedValueItems = selectedValues
    .map((selectedValue) => items.find((item) => item.id === selectedValue))
    .filter((item): item is SelectItemType => Boolean(item));

  return (
    <div
      className={classNames(
        ALERT_AI_FORM_CLASS_NAMES.field,
        ALERT_AI_FORM_CLASS_NAMES.autocompleteField
      )}>
      <Autocomplete
        aria-label={isLabelHidden ? label : undefined}
        data-testid={testId ?? `${argument}-autocomplete`}
        filterOption={(item, search) =>
          [String(item.id), item.label ?? ''].some((text) =>
            text.toLocaleLowerCase().includes(search.toLocaleLowerCase())
          )
        }
        hint={error}
        isDisabled={isViewOnly}
        isInvalid={Boolean(error)}
        items={items}
        key={selectedValues.join('|')}
        label={isLabelHidden ? undefined : label}
        placeholder={placeholder}
        selectedItems={selectedValueItems}
        onItemCleared={(key) =>
          updateArgumentInput(
            { field, index, name, onChange, value },
            selectedValues.filter(
              (selectedValue) => selectedValue !== String(key)
            )
          )
        }
        onItemInserted={(key) =>
          updateArgumentInput(
            { field, index, name, onChange, value },
            selectedValues.includes(String(key))
              ? selectedValues
              : [...selectedValues, String(key)]
          )
        }>
        {(item) => (
          <Autocomplete.Item
            id={item.id}
            key={item.id}
            textValue={item.label ?? item.id}>
            {item.label ?? item.id}
          </Autocomplete.Item>
        )}
      </Autocomplete>
    </div>
  );
};

/** Renders a searchable Core UI autocomplete for rule arguments backed by OSS search utilities. */
const AiArgumentAutocomplete = ({
  argument,
  testId,
  sourceSearch,
  field,
  isLabelHidden,
  isViewOnly,
  index,
  label,
  name,
  onChange,
  placeholder,
  validationErrors,
  value,
}: AiArgumentAutocompleteProps) => {
  const inputValue = value.input?.[field]?.[name]?.arguments?.[index]?.input;
  const error =
    validationErrors?.[
      getValidationPath('input', field, name, 'arguments', index, 'input')
    ];
  const selectedValues = useMemo(() => getListValue(inputValue), [inputValue]);
  const [items, setItems] = useState<SelectItemType[]>(() =>
    getSelectedValueItems(selectedValues)
  );
  const [hasNoResults, setHasNoResults] = useState(false);
  const [isSearching, setIsSearching] = useState(false);
  const latestSearch = useRef(0);
  const [resetKey, setResetKey] = useState(0);
  // Read through a ref so a changing selection does not recreate (and cancel) a pending search.
  const selectedValuesRef = useRef(selectedValues);

  useEffect(() => {
    selectedValuesRef.current = selectedValues;
  }, [selectedValues]);

  useEffect(() => {
    setItems((currentItems) =>
      mergeSelectItems([
        ...currentItems,
        ...getSelectedValueItems(selectedValues),
      ])
    );
  }, [selectedValues]);

  useEffect(() => {
    searchAlertAiArgumentOptions({
      argument,
      searchText: '',
      sourceSearch,
    }).then((nextItems) => {
      setItems((currentItems) =>
        mergeSelectItems([...nextItems, ...currentItems])
      );
    });
  }, [argument, sourceSearch]);

  // Saved values can arrive after mount and lie outside the first page, so resolve any selected
  // value still shown by its raw FQN. Tracking only the current selection keeps this bounded and
  // stops a value the search cannot find from being looked up again.
  const resolveAttemptsRef = useRef({ argument, values: new Set<string>() });

  useEffect(() => {
    const previous = resolveAttemptsRef.current;
    const attempted = new Set(
      previous.argument === argument
        ? selectedValues.filter((selectedValue) =>
            previous.values.has(selectedValue)
          )
        : []
    );
    const unresolved = selectedValues.filter(
      (selectedValue) =>
        !attempted.has(selectedValue) &&
        !items.some(
          (item) => item.id === selectedValue && item.label !== selectedValue
        )
    );
    unresolved.forEach((selectedValue) => attempted.add(selectedValue));
    resolveAttemptsRef.current = { argument, values: attempted };
    if (unresolved.length === 0) {
      return;
    }
    resolveAlertAiArgumentLabels(argument, unresolved).then((resolvedItems) =>
      setItems((currentItems) =>
        mergeSelectItems([...resolvedItems, ...currentItems])
      )
    );
  }, [argument, items, selectedValues]);

  const selectedItems = useMemo(
    () =>
      selectedValues.map(
        (selectedValue) =>
          items.find((item) => item.id === selectedValue) ?? {
            id: selectedValue,
            label: selectedValue,
          }
      ),
    [items, selectedValues]
  );

  // Read through a ref so a new source search (the server re-answers capabilities whenever the
  // filters change) does not recreate, and so cancel, a search the user is still typing.
  const searchParamsRef = useRef({ argument, sourceSearch });

  useEffect(() => {
    searchParamsRef.current = { argument, sourceSearch };
  }, [argument, sourceSearch]);

  const debouncedSearch = useMemo(
    () =>
      debounce(async (searchText: string, request: number) => {
        const nextItems = await searchAlertAiArgumentOptions({
          ...searchParamsRef.current,
          searchText,
        });
        if (request !== latestSearch.current) {
          return;
        }

        setIsSearching(false);
        setHasNoResults(searchText.trim() !== '' && nextItems.length === 0);
        setItems((currentItems) =>
          getSearchResultItems(
            currentItems,
            selectedValuesRef.current,
            nextItems
          )
        );
      }, 500),
    []
  );

  useEffect(
    () => () => {
      debouncedSearch.cancel();
    },
    [debouncedSearch]
  );

  const handleSearchChange = useCallback(
    (searchText: string) => {
      setIsSearching(true);
      void debouncedSearch(searchText, ++latestSearch.current);
    },
    [debouncedSearch]
  );

  const handleOpenChange = useCallback(
    (isOpen: boolean) => {
      if (!isOpen && hasNoResults && selectedValues.length === 0) {
        setHasNoResults(false);
        setResetKey((k) => k + 1);
        searchAlertAiArgumentOptions({
          argument,
          searchText: '',
          sourceSearch,
        }).then((nextItems) => {
          setItems(mergeSelectItems([...nextItems]));
        });
      }
    },
    [argument, hasNoResults, sourceSearch, selectedValues.length]
  );

  return (
    <div
      className={classNames(
        ALERT_AI_FORM_CLASS_NAMES.field,
        ALERT_AI_FORM_CLASS_NAMES.autocompleteField
      )}>
      <Autocomplete
        aria-label={isLabelHidden ? label : undefined}
        data-testid={testId ?? `${argument}-autocomplete`}
        filterOption={() => true}
        hint={error}
        isDisabled={isViewOnly}
        isInvalid={Boolean(error)}
        isLoading={isSearching}
        items={items}
        key={resetKey}
        label={isLabelHidden ? undefined : label}
        placeholder={placeholder}
        selectedItems={selectedItems}
        onItemCleared={(key) =>
          updateArgumentInput(
            { field, index, name, onChange, value },
            selectedValues.filter(
              (selectedValue) => selectedValue !== String(key)
            )
          )
        }
        onItemInserted={(key) =>
          updateArgumentInput(
            { field, index, name, onChange, value },
            selectedValues.includes(String(key))
              ? selectedValues
              : [...selectedValues, String(key)]
          )
        }
        onOpenChange={handleOpenChange}
        onSearchChange={handleSearchChange}>
        {(item) => (
          <Autocomplete.Item
            id={String(item.id)}
            key={item.id}
            textValue={item.label ?? item.id}>
            {item.label ?? item.id}
          </Autocomplete.Item>
        )}
      </Autocomplete>
    </div>
  );
};

/** Chooses the correct argument input renderer based on the OSS alert rule descriptor. */
export const RuleArgumentField = ({
  argument,
  testId,
  sourceSearch,
  field,
  isLabelHidden,
  isViewOnly,
  index,
  name,
  onChange,
  supportedEventTypes,
  validationErrors,
  value,
}: RuleArgumentFieldProps) => {
  const { t } = useTranslation();
  const selectConfig = getSelectArgumentConfig(
    argument,
    t,
    supportedEventTypes
  );
  const textArgumentCopy = getTextArgumentCopy(argument, t);

  if (selectConfig) {
    return (
      <AiArgumentMultiSelect
        argument={argument}
        field={field}
        index={index}
        isLabelHidden={isLabelHidden}
        isViewOnly={isViewOnly}
        name={name}
        testId={testId}
        validationErrors={validationErrors}
        value={value}
        onChange={onChange}
        {...selectConfig}
      />
    );
  }

  if (SEARCHABLE_ARGUMENTS.has(argument)) {
    return (
      <AiArgumentAutocomplete
        argument={argument}
        field={field}
        index={index}
        isLabelHidden={isLabelHidden}
        isViewOnly={isViewOnly}
        name={name}
        sourceSearch={sourceSearch}
        testId={testId}
        validationErrors={validationErrors}
        value={value}
        onChange={onChange}
        {...textArgumentCopy}
      />
    );
  }

  return (
    <AiArgumentTextInput
      argument={argument}
      field={field}
      index={index}
      isLabelHidden={isLabelHidden}
      isViewOnly={isViewOnly}
      name={name}
      testId={testId}
      validationErrors={validationErrors}
      value={value}
      onChange={onChange}
      {...textArgumentCopy}
    />
  );
};

const AlertAiRuleSection = ({
  field,
  isViewOnly,
  onChange,
  selectedSources,
  sourceSearch,
  supportedEventTypes,
  supportedRules,
  title,
  validationErrors,
  value,
}: AlertAiRuleSectionProps) => {
  const { t } = useTranslation();
  const selectedRules = value.input?.[field] ?? [];
  const ruleCopy = getRuleCopy(field, t);

  const ruleItems = useMemo(
    () => getRuleItems(supportedRules, selectedRules),
    [selectedRules, supportedRules]
  );

  const { canAddRule, isAddDisabled, showAddButton } = getRuleSectionFlags({
    isViewOnly,
    selectedRules,
    selectedSources,
    supportedRules,
  });

  /** Updates the selected rule and rebuilds its argument placeholders. */
  const setRuleName = (index: number, key: Key | null) => {
    const ruleName = key ? String(key) : '';
    updateAlertAiValue(
      value,
      onChange,
      ['input', field],
      getRulesWithName({
        index,
        ruleName,
        selectedRules,
        supportedRules,
      })
    );
  };

  /** Updates the include/exclude effect for an existing rule. */
  const setRuleEffect = (index: number, isIncluded: boolean) => {
    updateAlertAiValue(
      value,
      onChange,
      ['input', field],
      getRulesWithEffect(selectedRules, index, isIncluded)
    );
  };

  /** Adds a new include rule placeholder. */
  const addRule = () => {
    updateAlertAiValue(
      value,
      onChange,
      ['input', field],
      getRulesWithAddedRule(selectedRules)
    );
  };

  /** Removes the selected rule while preserving the remaining rule order. */
  const removeRule = (index: number) => {
    updateAlertAiValue(
      value,
      onChange,
      ['input', field],
      getRulesWithoutIndex(selectedRules, index)
    );
  };

  if (isViewOnly && isEmpty(selectedRules)) {
    return null;
  }

  return (
    <AlertAiSection description={ruleCopy.description} title={title}>
      <Box
        className={ALERT_AI_FORM_CLASS_NAMES.sectionCard}
        direction="col"
        gap={4}>
        {selectedRules.map((_, ruleIndex) => {
          const selectedRule = selectedRules[ruleIndex];
          const selectedRuleName = selectedRule?.name ?? '';
          const ruleNameError =
            validationErrors?.[
              getValidationPath('input', field, ruleIndex, 'name')
            ];
          const runtimeArguments = getRuntimeArguments(
            selectedRule,
            supportedRules
          );

          if (isViewOnly) {
            return (
              <Box
                className={ALERT_AI_FORM_CLASS_NAMES.card}
                data-testid={`${field}-${ruleIndex}`}
                direction="col"
                gap={4}
                // eslint-disable-next-line react/no-array-index-key -- form array row keyed by position, no stable id
                key={ruleIndex}>
                <div className={ALERT_AI_FORM_CLASS_NAMES.twoColumnGrid}>
                  <div className={ALERT_AI_FORM_CLASS_NAMES.field}>
                    <Select
                      isDisabled
                      data-testid={`${field}-select-${ruleIndex}`}
                      fontSize="sm"
                      hint={ruleNameError}
                      isInvalid={Boolean(ruleNameError)}
                      items={ruleItems}
                      label={ruleCopy.label}
                      placeholder={ruleCopy.placeholder}
                      selectedKey={selectedRuleName || null}
                      size="sm"
                      onSelectionChange={(key) => setRuleName(ruleIndex, key)}>
                      {renderSelectItem}
                    </Select>
                  </div>
                  {!isEmpty(runtimeArguments) &&
                    runtimeArguments.map((argument, index) => (
                      <div key={argument}>
                        <RuleArgumentField
                          isViewOnly
                          argument={argument}
                          field={field}
                          index={index}
                          name={ruleIndex}
                          sourceSearch={sourceSearch}
                          supportedEventTypes={supportedEventTypes}
                          validationErrors={validationErrors}
                          value={value}
                          onChange={onChange}
                        />
                      </div>
                    ))}
                </div>
                <Toggle
                  isDisabled
                  isSelected={selectedRule?.effect !== Effect.Exclude}
                  label={t('label.include')}
                  size="sm"
                  onChange={(isIncluded) =>
                    setRuleEffect(ruleIndex, isIncluded)
                  }
                />
              </Box>
            );
          }

          return (
            <Box
              className={ALERT_AI_FORM_CLASS_NAMES.card}
              data-testid={`${field}-${ruleIndex}`}
              direction="col"
              gap={4}
              // eslint-disable-next-line react/no-array-index-key -- form array row keyed by position, no stable id
              key={ruleIndex}>
              <div className={ALERT_AI_FORM_CLASS_NAMES.ruleControlGroup}>
                <Box
                  className={ALERT_AI_FORM_CLASS_NAMES.ruleControlRow}
                  direction="row"
                  gap={3}>
                  <div className={ALERT_AI_FORM_CLASS_NAMES.fieldFill}>
                    <Select
                      data-testid={`${field}-select-${ruleIndex}`}
                      fontSize="sm"
                      hint={ruleNameError}
                      isDisabled={isViewOnly}
                      isInvalid={Boolean(ruleNameError)}
                      items={ruleItems}
                      label={ruleCopy.label}
                      placeholder={ruleCopy.placeholder}
                      selectedKey={selectedRuleName || null}
                      size="sm"
                      onSelectionChange={(key) => setRuleName(ruleIndex, key)}>
                      {renderSelectItem}
                    </Select>
                  </div>
                  {!isViewOnly && (
                    <ButtonUtility
                      className="tw:shrink-0"
                      color="tertiary-destructive"
                      data-testid={`remove-${field}-${ruleIndex}`}
                      icon={Trash01}
                      size="lg"
                      tooltip={t('label.remove')}
                      onClick={() => removeRule(ruleIndex)}
                    />
                  )}
                </Box>
                {!isEmpty(runtimeArguments) && (
                  <div
                    className={classNames(
                      ALERT_AI_FORM_CLASS_NAMES.twoColumnGrid,
                      ALERT_AI_FORM_CLASS_NAMES.ruleArgumentsField,
                      'tw:mt-4'
                    )}>
                    {runtimeArguments.map((argument, index) => {
                      const isAutocomplete =
                        Boolean(getSelectArgumentConfig(argument, t)) ||
                        SEARCHABLE_ARGUMENTS.has(argument);
                      const isFullWidth =
                        isAutocomplete ||
                        (runtimeArguments.length % 2 !== 0 &&
                          index === runtimeArguments.length - 1);

                      return (
                        <div
                          className={classNames(
                            isFullWidth &&
                              ALERT_AI_FORM_CLASS_NAMES.columnSpanFull
                          )}
                          key={argument}>
                          <RuleArgumentField
                            argument={argument}
                            field={field}
                            index={index}
                            isViewOnly={isViewOnly}
                            name={ruleIndex}
                            sourceSearch={sourceSearch}
                            supportedEventTypes={supportedEventTypes}
                            validationErrors={validationErrors}
                            value={value}
                            onChange={onChange}
                          />
                        </div>
                      );
                    })}
                  </div>
                )}
                <div className="tw:mt-4">
                  <Toggle
                    isDisabled={isViewOnly}
                    isSelected={selectedRule?.effect !== Effect.Exclude}
                    label={t('label.include')}
                    size="sm"
                    onChange={(isIncluded) =>
                      setRuleEffect(ruleIndex, isIncluded)
                    }
                  />
                </div>
              </div>
            </Box>
          );
        })}
        {showAddButton && (
          <Button
            className={ALERT_AI_FORM_CLASS_NAMES.actionButton}
            color="secondary"
            data-testid={`add-${field}`}
            isDisabled={isAddDisabled || !canAddRule}
            size="sm"
            onPress={addRule}>
            {t('label.add-entity', {
              entity:
                field === 'filters' ? t('label.filter') : t('label.trigger'),
            })}
          </Button>
        )}
      </Box>
    </AlertAiSection>
  );
};

export default AlertAiRuleSection;
