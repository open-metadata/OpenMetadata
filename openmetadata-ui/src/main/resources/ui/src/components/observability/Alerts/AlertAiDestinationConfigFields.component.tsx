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
  Accordion,
  AccordionHeader,
  AccordionItem,
  AccordionPanel,
  BadgeWithButton,
  Button,
  ButtonUtility,
  Checkbox,
  Input,
  Label,
  PasswordInput,
  Popover,
  RadioButton,
  RadioGroup,
  Select,
  Skeleton,
  Typography,
} from '@openmetadata/ui-core-components';
import {
  Plus,
  Settings01,
  Trash01,
} from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { debounce, isEmpty, isEqual } from 'lodash';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { Key } from 'react-aria-components';
import { useTranslation } from 'react-i18next';
import { DESTINATION_TYPE_BASED_PLACEHOLDERS } from '../../../constants/Alerts.constants';
import { EMAIL_REG_EX } from '../../../constants/regex.constants';
import {
  HTTPMethod,
  SubscriptionCategory,
  SubscriptionType,
  Type,
} from '../../../generated/events/eventSubscription';
import {
  clearMaskedSecrets,
  withAuthType,
} from '../../../utils/Alerts/AlertsUtilPure';
import {
  ALERT_AI_FORM_CLASS_NAMES,
  ALERT_AI_OAUTH_TOKEN_URL_PLACEHOLDER,
} from './AlertAiFormFields.constants';
import {
  AlertAiDestinationItemProps,
  AlertAiFormValue,
} from './AlertAiFormFields.interface';
import {
  getStringArrayValue,
  getValidationPath,
  isWebhookDestination,
  setValueAtPath,
  updateAlertAiValue,
  WebhookDestinationType,
} from './AlertAiFormFieldsPureUtils';
import {
  AlertAiSearchOption,
  getAlertAiTeamOptions,
  getAlertAiUserOptions,
} from './AlertAiFormFieldsSearchUtils';
import {
  getAuthTypeItems,
  renderSelectItem,
} from './AlertAiFormFieldsSelectUtils';

interface EmailTagInputProps {
  hint?: string;
  isDisabled?: boolean;
  isInvalid?: boolean;
  name: number;
  onChange: (receivers: string[]) => void;
  value: string[];
}

/** Controlled tag-based email input — mirrors OSS EmailTagInput without RHF. */
const EmailTagInput = ({
  hint,
  isDisabled,
  isInvalid,
  name,
  onChange,
  value: receivers,
}: EmailTagInputProps) => {
  const { t } = useTranslation();
  const [inputValue, setInputValue] = useState('');
  const [emailError, setEmailError] = useState('');

  const addEmail = useCallback(() => {
    const trimmed = inputValue.trim();
    if (!trimmed) {
      return;
    }
    if (!EMAIL_REG_EX.test(trimmed)) {
      setEmailError(
        t('message.field-text-is-invalid', { fieldText: t('label.email') })
      );

      return;
    }
    if (receivers.includes(trimmed)) {
      setInputValue('');
      setEmailError('');

      return;
    }
    onChange([...receivers, trimmed]);
    setInputValue('');
    setEmailError('');
  }, [inputValue, receivers, onChange, t]);

  const removeEmail = useCallback(
    (email: string) => onChange(receivers.filter((r) => r !== email)),
    [receivers, onChange]
  );

  return (
    <div className="tw:flex tw:w-full tw:flex-col tw:gap-2">
      <Input
        data-testid={`email-input-${name}`}
        hint={emailError || hint}
        isDisabled={isDisabled}
        isInvalid={Boolean(emailError) || isInvalid}
        placeholder={
          DESTINATION_TYPE_BASED_PLACEHOLDERS[SubscriptionType.Email] ?? ''
        }
        size="sm"
        value={inputValue}
        onBlur={addEmail}
        onChange={(val) => {
          setInputValue(val);
          if (emailError) {
            setEmailError('');
          }
        }}
        onKeyDown={(e) => {
          if (e.key === 'Enter') {
            e.preventDefault();
            addEmail();
          }
        }}
      />
      {!isEmpty(receivers) && (
        <div
          className="tw:flex tw:w-full tw:flex-wrap tw:gap-1.5"
          data-testid={`email-tags-${name}`}>
          {receivers.map((email) => (
            <BadgeWithButton
              buttonLabel={t('label.remove')}
              color="gray"
              data-testid={`email-tag-${email}`}
              key={email}
              type="pill-color"
              onButtonClick={() => removeEmail(email)}>
              {email}
            </BadgeWithButton>
          ))}
        </div>
      )}
    </div>
  );
};

interface TeamUserSelectInputProps {
  destinationNumber: number;
  entityType: string;
  hint?: string;
  isDisabled?: boolean;
  onChange: (values: string[]) => void;
  onSearch: (text: string) => Promise<AlertAiSearchOption[]>;
  value: string[];
}

/** Controlled searchable multi-select for teams/users — mirrors OSS TeamAndUserSelectItemV2 without RHF. */
const TeamUserSelectInput = ({
  destinationNumber,
  entityType,
  hint,
  isDisabled,
  onChange,
  onSearch,
  value: selectedOptions,
}: TeamUserSelectInputProps) => {
  const { t } = useTranslation();
  const dropdownRef = useRef<HTMLDivElement | null>(null);
  const triggerRef = useRef<HTMLDivElement>(null);
  const [isLoadingOptions, setIsLoadingOptions] = useState(false);
  const [isDropdownOpen, setIsDropdownOpen] = useState(false);
  const [searchText, setSearchText] = useState('');
  const [options, setOptions] = useState<AlertAiSearchOption[]>([]);

  const handleSearch = useCallback(
    async (value: string) => {
      try {
        setIsLoadingOptions(true);
        const results = await onSearch(value);
        setOptions(results);
      } catch {
        setOptions([]);
      } finally {
        setIsLoadingOptions(false);
      }
    },
    [onSearch]
  );

  const debouncedSearch = useMemo(
    () => debounce(handleSearch, 500),
    [handleSearch]
  );

  const handleOptionClick = useCallback(
    (val: string) => {
      const updated = selectedOptions.includes(val)
        ? selectedOptions.filter((o) => o !== val)
        : [...selectedOptions, val];
      onChange(updated);
    },
    [selectedOptions, onChange]
  );

  const handleTagClose = useCallback(
    (val: string) => onChange(selectedOptions.filter((o) => o !== val)),
    [selectedOptions, onChange]
  );

  useEffect(() => {
    debouncedSearch(searchText);
  }, [searchText, debouncedSearch]);

  const focusDropdown = useCallback((element: HTMLDivElement | null) => {
    dropdownRef.current = element;
    // The portal can mount after the open-state change; focusing without scrolling keeps
    // the drawer from jumping when the picker opens.
    element?.querySelector('input')?.focus({ preventScroll: true });
  }, []);

  useEffect(() => {
    if (!isDropdownOpen) {
      return undefined;
    }
    const closeDropdown = () => {
      setIsDropdownOpen(false);
      setSearchText('');
    };
    // Capture phase: a parent stopping propagation must not keep the picker open.
    // Also used for focus moving elsewhere, which react-aria's blur close handled.
    const handleOutsideInteraction = (e: Event) => {
      const target = e.target as Node;
      if (
        !dropdownRef.current?.contains(target) &&
        !triggerRef.current?.contains(target)
      ) {
        closeDropdown();
      }
    };
    // react-aria's close-on-scroll is ignored below, so close on a scroll the user
    // starts outside the picker; otherwise the portalled popover would stay put
    // while the form moves under it. Programmatic settling scrolls fire neither event.
    const handleOutsideUserScroll = (e: Event) => {
      if (!dropdownRef.current?.contains(e.target as Node)) {
        closeDropdown();
      }
    };
    // On the document so Escape works from the search box, options or trigger.
    const handleEscape = (e: KeyboardEvent) => {
      if (e.key === 'Escape' && !e.isComposing) {
        closeDropdown();
      }
    };
    const listeners: [string, EventListener][] = [
      ['pointerdown', handleOutsideInteraction],
      ['focusin', handleOutsideInteraction],
      ['wheel', handleOutsideUserScroll],
      ['touchmove', handleOutsideUserScroll],
      ['keydown', handleEscape as EventListener],
    ];
    listeners.forEach(([type, listener]) =>
      document.addEventListener(type, listener, true)
    );

    return () =>
      listeners.forEach(([type, listener]) =>
        document.removeEventListener(type, listener, true)
      );
  }, [isDropdownOpen]);

  const optionsContent = isEmpty(options) ? (
    <Typography
      as="p"
      className={ALERT_AI_FORM_CLASS_NAMES.teamUserSelectEmptyText}
      size="text-sm">
      {t('label.no-teams-or-users')}
    </Typography>
  ) : (
    options.map(({ label, value }) => (
      <Button
        noTextPadding
        className={ALERT_AI_FORM_CLASS_NAMES.teamUserSelectOptionButton}
        color="tertiary"
        data-testid={`team-user-option-${value}`}
        key={value}
        onPress={() => handleOptionClick(value)}>
        {/* Button wraps children in an inline span; the flex Checkbox would otherwise stack above the label. */}
        <span className={ALERT_AI_FORM_CLASS_NAMES.teamUserSelectOptionRow}>
          <Checkbox
            data-testid={`${label}-option-checkbox`}
            isSelected={selectedOptions.includes(value)}
          />
          <Typography
            as="span"
            className={ALERT_AI_FORM_CLASS_NAMES.teamUserSelectOptionLabel}
            data-testid={`${label}-option-label`}>
            {label}
          </Typography>
        </span>
      </Button>
    ))
  );

  return (
    <div className={ALERT_AI_FORM_CLASS_NAMES.teamUserSelectRoot}>
      <div
        className={classNames(
          ALERT_AI_FORM_CLASS_NAMES.teamUserSelectTrigger,
          isDisabled && ALERT_AI_FORM_CLASS_NAMES.teamUserSelectTriggerDisabled
        )}
        data-testid={`team-user-select-trigger-${destinationNumber}`}
        ref={triggerRef}
        onClick={isDisabled ? undefined : () => setIsDropdownOpen((p) => !p)}
        onKeyDown={
          isDisabled
            ? undefined
            : (e) => {
                if (e.key === 'Enter' || e.key === ' ') {
                  e.preventDefault();
                  setIsDropdownOpen((p) => !p);
                }
              }
        }>
        {isEmpty(selectedOptions) ? (
          <Typography
            as="span"
            className="tw:text-placeholder"
            data-testid="placeholder-text">
            {t('label.please-select-entity', { entity: entityType })}
          </Typography>
        ) : (
          selectedOptions.map((option) => (
            <BadgeWithButton
              buttonLabel={t('label.remove')}
              color="gray"
              data-testid={`selected-tag-${option}`}
              key={option}
              type="pill-color"
              onButtonClick={(e) => {
                e.stopPropagation();
                handleTagClose(option);
              }}>
              {option}
            </BadgeWithButton>
          ))
        )}
      </div>

      {/* Portalled so the modal's scroll area cannot clip the options. */}
      <Popover
        isNonModal
        aria-label={t('label.select-entity', { entity: entityType })}
        className="tw:w-(--trigger-width)"
        containerClassName="tw:p-2"
        data-react-aria-top-layer="true"
        isOpen={isDropdownOpen}
        placement="bottom left"
        triggerRef={triggerRef}
        // `isNonModal` makes react-aria close the popover on any ancestor scroll,
        // so a drawer still settling after a destination is added closed the
        // picker right after it opened. The listeners above own dismissal, so
        // like core TreeSelect only react-aria's open request is honoured.
        onOpenChange={(isOpen) => isOpen && setIsDropdownOpen(true)}>
        <div
          data-testid={`team-user-select-dropdown-${destinationNumber}`}
          ref={focusDropdown}>
          <Input
            autoComplete="off"
            data-testid={`team-user-search-input-${destinationNumber}`}
            placeholder={t('label.search-by-type', { type: entityType })}
            size="sm"
            value={searchText}
            onChange={(val) => setSearchText(val)}
          />
          <div className={ALERT_AI_FORM_CLASS_NAMES.teamUserSelectOptions}>
            {isLoadingOptions ? (
              <div
                className={
                  ALERT_AI_FORM_CLASS_NAMES.teamUserSelectSkeletonWrapper
                }>
                <Skeleton height={24} variant="rounded" />
                <Skeleton height={24} variant="rounded" />
                <Skeleton height={24} variant="rounded" />
              </div>
            ) : (
              optionsContent
            )}
          </div>
        </div>
      </Popover>
      {hint && (
        <Typography
          as="p"
          className={ALERT_AI_FORM_CLASS_NAMES.teamUserHint}
          size="text-sm">
          {hint}
        </Typography>
      )}
    </div>
  );
};

interface DestinationFieldsCommonProps {
  destination: AlertAiDestinationItemProps['destination'];
  isViewOnly?: boolean;
  name: number;
  getConfigError: (...path: (string | number)[]) => string | undefined;
  updateDestinationConfig: (
    path: (string | number)[],
    nextValue: unknown
  ) => void;
}

const EmailDestinationFields = ({
  destination,
  isViewOnly,
  name,
  getConfigError,
  updateDestinationConfig,
}: DestinationFieldsCommonProps) => {
  const receivers = getStringArrayValue(destination?.config?.receivers);
  const receiversError = getConfigError('receivers');

  return (
    <div
      className={classNames(
        ALERT_AI_FORM_CLASS_NAMES.field,
        ALERT_AI_FORM_CLASS_NAMES.columnSpanFull
      )}>
      <EmailTagInput
        hint={receiversError}
        isDisabled={isViewOnly}
        isInvalid={Boolean(receiversError)}
        name={name}
        value={receivers}
        onChange={(nextReceivers) =>
          updateDestinationConfig(['receivers'], nextReceivers)
        }
      />
    </div>
  );
};

const TeamOrUserDestinationFields = ({
  destination,
  destinationType,
  isViewOnly,
  name,
  getConfigError,
  updateDestinationConfig,
}: DestinationFieldsCommonProps & {
  destinationType: SubscriptionCategory | SubscriptionType | undefined;
}) => {
  const { t } = useTranslation();
  const receivers = getStringArrayValue(destination?.config?.receivers);
  const receiversError = getConfigError('receivers');
  const isTeams = destinationType === SubscriptionCategory.Teams;

  return (
    <div
      className={classNames(
        ALERT_AI_FORM_CLASS_NAMES.field,
        ALERT_AI_FORM_CLASS_NAMES.columnSpanFull
      )}>
      <TeamUserSelectInput
        destinationNumber={name}
        entityType={
          isTeams ? t('label.team-lowercase') : t('label.user-lowercase')
        }
        hint={receiversError}
        isDisabled={isViewOnly}
        value={receivers}
        onChange={(nextReceivers) =>
          updateDestinationConfig(['receivers'], nextReceivers)
        }
        onSearch={isTeams ? getAlertAiTeamOptions : getAlertAiUserOptions}
      />
    </div>
  );
};

interface KeyValueListProps {
  getConfigError: DestinationFieldsCommonProps['getConfigError'];
  isViewOnly?: boolean;
  name: number;
  onChange: (entries: { key: string; value: string }[]) => void;
  type: 'headers' | 'queryParams';
  value: { key: string; value: string }[];
}

/** Controlled key/value list for webhook headers and query params — mirrors the classic KeyValueList without RHF. */
const KeyValueList = ({
  getConfigError,
  isViewOnly,
  name,
  onChange,
  type,
  value: entries,
}: KeyValueListProps) => {
  const { t } = useTranslation();
  const isHeaders = type === 'headers';
  const testIdPrefix = isHeaders ? 'header' : 'query-param';
  const updateEntry = (index: number, field: 'key' | 'value', next: string) =>
    onChange(
      entries.map((entry, i) =>
        i === index ? { ...entry, [field]: next } : entry
      )
    );

  return (
    <div className="tw:flex tw:flex-col tw:gap-2">
      <div className="tw:flex tw:items-center tw:justify-between">
        <Typography as="span" size="text-sm" weight="medium">
          {isHeaders
            ? t('label.header-plural')
            : t('label.query-parameter-plural')}
        </Typography>
        {!isViewOnly && (
          <ButtonUtility
            data-testid={`add-${testIdPrefix}-button-${name}`}
            icon={Plus}
            tooltip={t('label.add')}
            onClick={() => onChange([...entries, { key: '', value: '' }])}
          />
        )}
      </div>
      {entries.map((entry, index) => (
        // Entries have no stable id; index keys match the classic useFieldArray order.
        // eslint-disable-next-line react/no-array-index-key
        <div className="tw:flex tw:items-start tw:gap-2" key={index}>
          <div className="tw:grid tw:flex-1 tw:grid-cols-2 tw:gap-2">
            {(['key', 'value'] as const).map((field) => (
              <Input
                aria-label={t(`label.${field}`)}
                data-testid={`${testIdPrefix}-${field}-input-${name}-${index}`}
                hint={getConfigError(type, index, field)}
                isDisabled={isViewOnly}
                isInvalid={Boolean(getConfigError(type, index, field))}
                key={field}
                placeholder={t(`label.${field}`)}
                size="sm"
                value={entry[field] ?? ''}
                onChange={(next) => updateEntry(index, field, next)}
              />
            ))}
          </div>
          {!isViewOnly && (
            <ButtonUtility
              data-testid={`remove-${testIdPrefix}-button-${name}-${index}`}
              icon={Trash01}
              size="lg"
              tooltip={t('label.remove')}
              onClick={() => onChange(entries.filter((_, i) => i !== index))}
            />
          )}
        </div>
      ))}
    </div>
  );
};

/** Webhook request headers, query params, and HTTP method — the rest of the classic advanced config. */
const WebhookRequestFields = ({
  destination,
  getConfigError,
  isViewOnly,
  name,
  updateDestinationConfig,
}: DestinationFieldsCommonProps) => {
  const { t } = useTranslation();

  return (
    <>
      {(['headers', 'queryParams'] as const).map((type) => (
        <KeyValueList
          getConfigError={getConfigError}
          isViewOnly={isViewOnly}
          key={type}
          name={name}
          type={type}
          value={destination?.config?.[type] ?? []}
          onChange={(entries) => updateDestinationConfig([type], entries)}
        />
      ))}
      <RadioGroup
        className="tw:flex tw:flex-col tw:gap-1.5"
        data-testid={`http-method-${name}`}
        isDisabled={isViewOnly}
        value={destination?.config?.httpMethod ?? HTTPMethod.Post}
        onChange={(next) => updateDestinationConfig(['httpMethod'], next)}>
        <Label>{t('label.http-method')}</Label>
        <div className="tw:flex tw:gap-4">
          {[HTTPMethod.Post, HTTPMethod.Put].map((method) => (
            <RadioButton key={method} label={method} value={method} />
          ))}
        </div>
      </RadioGroup>
    </>
  );
};

const WebhookDestinationFields = ({
  authType,
  destination,
  destinationType,
  isViewOnly,
  name,
  getConfigError,
  updateDestinationConfig,
}: DestinationFieldsCommonProps & {
  authType: Type | undefined;
  destinationType: WebhookDestinationType;
}) => {
  const { t } = useTranslation();

  const advancedConfigId = `advanced-config-${name}`;
  const [advancedConfigKeys, setAdvancedConfigKeys] = useState<Set<Key>>(
    () => new Set()
  );

  // A new URL or token URL sends the secrets somewhere else, so the hidden ones are emptied
  // and the advanced configuration opens on them, where the form asks for each one again.
  const changeWhereItSends = (path: string[], nextValue: string) => {
    const config = destination?.config ?? {};
    const cleared = clearMaskedSecrets(config) ?? {};
    updateDestinationConfig(
      [],
      setValueAtPath(cleared as AlertAiFormValue, path, nextValue)
    );
    if (!isEqual(cleared, config)) {
      setAdvancedConfigKeys(new Set([advancedConfigId]));
    }
  };

  return (
    <>
      <div className={ALERT_AI_FORM_CLASS_NAMES.field}>
        <Input
          data-testid={`endpoint-input-${name}`}
          hint={getConfigError('endpoint')}
          isDisabled={isViewOnly}
          isInvalid={Boolean(getConfigError('endpoint'))}
          label={t('label.endpoint-url')}
          placeholder={DESTINATION_TYPE_BASED_PLACEHOLDERS[destinationType]}
          size="sm"
          value={destination?.config?.endpoint ?? ''}
          onChange={(nextValue) => changeWhereItSends(['endpoint'], nextValue)}
        />
      </div>
      <div
        className={classNames(
          ALERT_AI_FORM_CLASS_NAMES.field,
          ALERT_AI_FORM_CLASS_NAMES.columnSpanFull
        )}>
        <Accordion
          expandedKeys={advancedConfigKeys}
          onExpandedChange={setAdvancedConfigKeys}>
          <AccordionItem id={advancedConfigId}>
            <AccordionHeader>
              <Typography
                as="span"
                className={ALERT_AI_FORM_CLASS_NAMES.advancedConfigHeader}>
                <Settings01 className="tw:size-4" />
                {t('label.advanced-configuration')}
              </Typography>
            </AccordionHeader>
            <AccordionPanel>
              <div className="tw:flex tw:flex-col tw:gap-3 tw:pt-3">
                <Select
                  data-testid={`auth-type-select-${name}`}
                  fontSize="sm"
                  isDisabled={isViewOnly}
                  items={getAuthTypeItems(t)}
                  label={t('label.authentication-type')}
                  placeholder={t('label.authentication-type')}
                  selectedKey={authType ?? Type.None}
                  size="sm"
                  onSelectionChange={(key) =>
                    updateDestinationConfig(
                      [],
                      withAuthType(
                        destination?.config,
                        (key ? String(key) : Type.None) as Type
                      ) as AlertAiFormValue
                    )
                  }>
                  {renderSelectItem}
                </Select>
                {authType === Type.Bearer && (
                  <PasswordInput
                    data-testid={`secret-key-input-${name}`}
                    hint={getConfigError('authType', 'secretKey')}
                    isDisabled={isViewOnly}
                    isInvalid={Boolean(getConfigError('authType', 'secretKey'))}
                    label={t('label.secret-key')}
                    placeholder={t('label.secret-key')}
                    size="sm"
                    value={destination?.config?.authType?.secretKey ?? ''}
                    onChange={(nextValue) =>
                      updateDestinationConfig(
                        ['authType', 'secretKey'],
                        nextValue
                      )
                    }
                  />
                )}
                {authType === Type.Oauth2 && (
                  <>
                    <Input
                      data-testid={`token-url-input-${name}`}
                      hint={getConfigError('authType', 'tokenUrl')}
                      isDisabled={isViewOnly}
                      isInvalid={Boolean(
                        getConfigError('authType', 'tokenUrl')
                      )}
                      label={t('label.token-url')}
                      placeholder={ALERT_AI_OAUTH_TOKEN_URL_PLACEHOLDER}
                      size="sm"
                      value={destination?.config?.authType?.tokenUrl ?? ''}
                      onChange={(nextValue) =>
                        changeWhereItSends(['authType', 'tokenUrl'], nextValue)
                      }
                    />
                    <PasswordInput
                      data-testid={`client-id-input-${name}`}
                      hint={getConfigError('authType', 'clientId')}
                      isDisabled={isViewOnly}
                      isInvalid={Boolean(
                        getConfigError('authType', 'clientId')
                      )}
                      label={t('label.client-id')}
                      placeholder={t('label.client-id')}
                      size="sm"
                      value={destination?.config?.authType?.clientId ?? ''}
                      onChange={(nextValue) =>
                        updateDestinationConfig(
                          ['authType', 'clientId'],
                          nextValue
                        )
                      }
                    />
                    <PasswordInput
                      data-testid={`client-secret-input-${name}`}
                      hint={getConfigError('authType', 'clientSecret')}
                      isDisabled={isViewOnly}
                      isInvalid={Boolean(
                        getConfigError('authType', 'clientSecret')
                      )}
                      label={t('label.client-secret')}
                      placeholder={t('label.client-secret')}
                      size="sm"
                      value={destination?.config?.authType?.clientSecret ?? ''}
                      onChange={(nextValue) =>
                        updateDestinationConfig(
                          ['authType', 'clientSecret'],
                          nextValue
                        )
                      }
                    />
                    <Input
                      data-testid={`scope-input-${name}`}
                      isDisabled={isViewOnly}
                      label={t('label.scope')}
                      placeholder={`${t('label.scope')} (${t(
                        'label.optional'
                      )})`}
                      size="sm"
                      value={destination?.config?.authType?.scope ?? ''}
                      onChange={(nextValue) =>
                        updateDestinationConfig(
                          ['authType', 'scope'],
                          nextValue
                        )
                      }
                    />
                  </>
                )}
                <WebhookRequestFields
                  destination={destination}
                  getConfigError={getConfigError}
                  isViewOnly={isViewOnly}
                  name={name}
                  updateDestinationConfig={updateDestinationConfig}
                />
              </div>
            </AccordionPanel>
          </AccordionItem>
        </Accordion>
      </div>
    </>
  );
};

/** Renders destination-specific configuration fields based on the selected destination type. */
const AlertAiDestinationConfigFields = ({
  destination,
  isViewOnly,
  name,
  onChange,
  validationErrors,
  value,
}: Pick<
  AlertAiDestinationItemProps,
  | 'destination'
  | 'isViewOnly'
  | 'name'
  | 'onChange'
  | 'validationErrors'
  | 'value'
>) => {
  const destinationType = destination?.destinationType;
  const authType = destination?.config?.authType?.type;
  const getConfigError = (...path: (string | number)[]) =>
    validationErrors?.[
      getValidationPath('destinations', name, 'config', ...path)
    ];

  /** Applies nested config updates under the current destination item. */
  const updateDestinationConfig = (
    path: (string | number)[],
    nextValue: unknown
  ) => {
    updateAlertAiValue(
      value,
      onChange,
      ['destinations', name, 'config', ...path],
      nextValue
    );
  };

  if (destinationType === SubscriptionType.Email) {
    return (
      <EmailDestinationFields
        destination={destination}
        getConfigError={getConfigError}
        isViewOnly={isViewOnly}
        name={name}
        updateDestinationConfig={updateDestinationConfig}
      />
    );
  }

  if (
    destinationType === SubscriptionCategory.Teams ||
    destinationType === SubscriptionCategory.Users
  ) {
    return (
      <TeamOrUserDestinationFields
        destination={destination}
        destinationType={destinationType}
        getConfigError={getConfigError}
        isViewOnly={isViewOnly}
        name={name}
        updateDestinationConfig={updateDestinationConfig}
      />
    );
  }

  if (!isWebhookDestination(destinationType)) {
    return null;
  }

  return (
    <WebhookDestinationFields
      authType={authType}
      destination={destination}
      destinationType={destinationType}
      getConfigError={getConfigError}
      isViewOnly={isViewOnly}
      name={name}
      updateDestinationConfig={updateDestinationConfig}
    />
  );
};

export default AlertAiDestinationConfigFields;
