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

import type { TFunction } from 'i18next';
import { ALERT_AI_DEFAULT_DOWNSTREAM_DEPTH } from '../../../constants/Alerts.constants';
import {
  ArgumentsInput,
  Effect,
  EventFilterRule,
  InputType,
  SubscriptionCategory,
  SubscriptionType,
  Type,
} from '../../../generated/events/eventSubscription';
import {
  ModifiedDestination,
  ModifiedEventSubscription,
} from '../../../utils/AlertsClassBase.interface';
import { AlertAiFormValue } from './AlertAiFormFields.interface';
import {
  getAlertAiSectionInputs,
  getAlertAiSectionVisibility,
  getAlertFieldAccess,
  getDestinationTypeUpdate,
  getDestinationWithNotifyDownstream,
  getRuleItems,
  getRuleSectionFlags,
  getRulesWithAddedRule,
  getRulesWithEffect,
  getRulesWithName,
  getRulesWithoutIndex,
  getRuntimeArguments,
  getTextArgumentCopy,
  hasExternalDestinationConfig,
  setValueAtPath,
  updateAlertAiValue,
} from './AlertAiFormFieldsPureUtils';

describe('AlertAiFormFieldsPureUtils', () => {
  it('hides empty configurable sections in read-only mode', () => {
    const visibility = getAlertAiSectionVisibility({
      isViewOnly: true,
      selectedFilters: [],
      selectedSources: [],
      selectedTriggers: [],
      shouldShowActionsSection: true,
      shouldShowFiltersSection: true,
    });

    expect(visibility).toEqual({
      shouldRenderActionsSection: false,
      shouldRenderFiltersSection: false,
      shouldRenderSourceSection: false,
    });
  });

  it('keeps empty configurable sections visible in edit mode', () => {
    const visibility = getAlertAiSectionVisibility({
      isViewOnly: false,
      selectedFilters: [],
      selectedSources: [],
      selectedTriggers: [],
      shouldShowActionsSection: true,
      shouldShowFiltersSection: true,
    });

    expect(visibility).toEqual({
      shouldRenderActionsSection: true,
      shouldRenderFiltersSection: true,
      shouldRenderSourceSection: true,
    });
  });

  describe('getAlertFieldAccess', () => {
    const value = (enabled?: boolean) => ({ enabled } as AlertAiFormValue);

    it('leaves an enabled alert editable', () => {
      expect(
        getAlertFieldAccess({ isEditMode: true, value: value(true) })
      ).toEqual({
        isAlertEnabled: true,
        isFieldDisabled: false,
        areRulesReadOnly: undefined,
      });
    });

    it('treats an alert with no enabled flag as enabled', () => {
      expect(
        getAlertFieldAccess({ isEditMode: true, value: value() })
          .isFieldDisabled
      ).toBe(false);
    });

    it('makes a saved alert read-only while it is switched off', () => {
      expect(
        getAlertFieldAccess({ isEditMode: true, value: value(false) })
      ).toEqual({
        isAlertEnabled: false,
        isFieldDisabled: true,
        areRulesReadOnly: true,
      });
    });

    it('keeps a new alert editable when it is switched off', () => {
      expect(getAlertFieldAccess({ value: value(false) })).toEqual({
        isAlertEnabled: false,
        isFieldDisabled: false,
        areRulesReadOnly: undefined,
      });
    });

    it('makes a view-only form read-only whatever the alert state', () => {
      expect(
        getAlertFieldAccess({ isViewOnly: true, value: value(true) })
      ).toEqual({
        isAlertEnabled: true,
        isFieldDisabled: true,
        areRulesReadOnly: true,
      });
    });

    it('keeps rules read-only when the alert has rules without selections', () => {
      const access = getAlertFieldAccess({
        alert: { hasRulesWithoutSelections: true } as ModifiedEventSubscription,
        isEditMode: true,
        value: value(true),
      });

      expect(access.isFieldDisabled).toBe(false);
      expect(access.areRulesReadOnly).toBe(true);
    });
  });

  describe('getAlertAiSectionInputs view-mode descriptor availability', () => {
    const viewValueWithRules = {
      input: {
        actions: [{ effect: Effect.Include, name: 'testResultTrigger' }],
        filters: [{ effect: Effect.Include, name: 'domainList' }],
      },
    } as unknown as AlertAiFormValue;

    it('preserves parent flags in view mode when supported lists are unavailable (regression)', () => {
      const inputs = getAlertAiSectionInputs({
        shouldShowActionsSection: true,
        shouldShowFiltersSection: true,
        value: viewValueWithRules,
        isViewOnly: true,
        selectedSources: ['table'],
        hasFilters: undefined,
        hasTriggers: undefined,
      });
      const visibility = getAlertAiSectionVisibility({
        isViewOnly: true,
        selectedFilters: inputs.selectedFilters,
        selectedSources: ['table'],
        selectedTriggers: inputs.selectedTriggers,
        shouldShowActionsSection: inputs.shouldDisplayActionsSection,
        shouldShowFiltersSection: inputs.shouldDisplayFiltersSection,
      });

      expect(inputs.selectedFilters).toHaveLength(1);
      expect(inputs.shouldDisplayFiltersSection).toBe(true);
      expect(inputs.shouldDisplayActionsSection).toBe(true);
      expect(visibility.shouldRenderFiltersSection).toBe(true);
      expect(visibility.shouldRenderActionsSection).toBe(true);
    });

    it('renders configured rules in view mode once supported lists are populated (contrast)', () => {
      const inputs = getAlertAiSectionInputs({
        shouldShowActionsSection: true,
        shouldShowFiltersSection: true,
        value: viewValueWithRules,
        isViewOnly: true,
        selectedSources: ['table'],
        hasFilters: true,
        hasTriggers: true,
      });
      const visibility = getAlertAiSectionVisibility({
        isViewOnly: true,
        selectedFilters: inputs.selectedFilters,
        selectedSources: ['table'],
        selectedTriggers: inputs.selectedTriggers,
        shouldShowActionsSection: inputs.shouldDisplayActionsSection,
        shouldShowFiltersSection: inputs.shouldDisplayFiltersSection,
      });

      expect(visibility.shouldRenderFiltersSection).toBe(true);
      expect(visibility.shouldRenderActionsSection).toBe(true);
    });

    it('hides sections in view mode when the server explicitly returns an empty list', () => {
      const inputs = getAlertAiSectionInputs({
        shouldShowActionsSection: true,
        shouldShowFiltersSection: true,
        value: viewValueWithRules,
        isViewOnly: true,
        selectedSources: ['table'],
        hasFilters: false,
        hasTriggers: false,
      });

      expect(inputs.shouldDisplayFiltersSection).toBe(false);
      expect(inputs.shouldDisplayActionsSection).toBe(false);
    });

    // The server has not answered yet for the saved sources, or its answer failed.
    it('keeps the saved rules in edit mode while what the sources support is unknown', () => {
      const inputs = getAlertAiSectionInputs({
        shouldShowActionsSection: true,
        shouldShowFiltersSection: true,
        value: viewValueWithRules,
        isViewOnly: false,
        selectedSources: ['table'],
        hasFilters: undefined,
        hasTriggers: undefined,
      });

      expect(inputs.shouldDisplayFiltersSection).toBe(true);
      expect(inputs.shouldDisplayActionsSection).toBe(true);
    });

    it('shows no empty section in edit mode while what the sources support is unknown', () => {
      const inputs = getAlertAiSectionInputs({
        shouldShowActionsSection: true,
        shouldShowFiltersSection: true,
        value: { input: {} } as unknown as AlertAiFormValue,
        isViewOnly: false,
        selectedSources: ['table'],
        hasFilters: undefined,
        hasTriggers: undefined,
      });

      expect(inputs.shouldDisplayFiltersSection).toBe(false);
      expect(inputs.shouldDisplayActionsSection).toBe(false);
    });

    it('hides sections with no configured rules in view mode even when lists are unavailable', () => {
      const emptyValue = {
        input: { actions: [], filters: [] },
      } as unknown as AlertAiFormValue;
      const inputs = getAlertAiSectionInputs({
        shouldShowActionsSection: true,
        shouldShowFiltersSection: true,
        value: emptyValue,
        isViewOnly: true,
        selectedSources: ['table'],
        hasFilters: undefined,
        hasTriggers: undefined,
      });
      const visibility = getAlertAiSectionVisibility({
        isViewOnly: true,
        selectedFilters: inputs.selectedFilters,
        selectedSources: ['table'],
        selectedTriggers: inputs.selectedTriggers,
        shouldShowActionsSection: inputs.shouldDisplayActionsSection,
        shouldShowFiltersSection: inputs.shouldDisplayFiltersSection,
      });

      expect(visibility.shouldRenderFiltersSection).toBe(false);
      expect(visibility.shouldRenderActionsSection).toBe(false);
    });
  });

  describe('getRuleSectionFlags', () => {
    const trigger = (name: string): EventFilterRule => ({
      condition: '',
      effect: Effect.Include,
      name,
    });
    const supportedRules = [
      trigger('GetPipelineStatusUpdates'),
      trigger('GetIngestionPipelineStatusUpdates'),
    ];

    it('lets an alert on several sources take a trigger for each of them', () => {
      expect(
        getRuleSectionFlags({
          selectedRules: [{ name: 'GetPipelineStatusUpdates' }],
          selectedSources: ['pipeline', 'ingestionPipeline'],
          supportedRules,
        })
      ).toEqual({
        canAddRule: true,
        isAddDisabled: false,
        showAddButton: true,
      });
    });

    it('offers no more rules once every rule on offer is chosen', () => {
      expect(
        getRuleSectionFlags({
          selectedRules: [
            { name: 'GetPipelineStatusUpdates' },
            { name: 'GetIngestionPipelineStatusUpdates' },
          ],
          selectedSources: ['pipeline', 'ingestionPipeline'],
          supportedRules,
        }).canAddRule
      ).toBe(false);
    });

    it('waits for a source, and adds nothing in the view of a saved alert', () => {
      expect(
        getRuleSectionFlags({
          selectedRules: [],
          selectedSources: [],
          supportedRules,
        }).isAddDisabled
      ).toBe(true);
      expect(
        getRuleSectionFlags({
          isViewOnly: true,
          selectedRules: [],
          selectedSources: ['pipeline'],
          supportedRules,
        }).showAddButton
      ).toBe(false);
    });
  });

  it('creates rule items and disables already selected rules', () => {
    const supportedRules: EventFilterRule[] = [
      {
        condition: '',
        displayName: 'Domain',
        effect: Effect.Include,
        name: 'domainList',
      },
      {
        condition: '',
        displayName: 'Pipeline State',
        effect: Effect.Include,
        name: 'pipelineStateList',
      },
    ];
    const selectedRules: ArgumentsInput[] = [{ name: 'domainList' }];

    expect(getRuleItems(supportedRules, selectedRules)).toEqual([
      { id: 'domainList', isDisabled: true, label: 'Domain' },
      {
        id: 'pipelineStateList',
        isDisabled: false,
        label: 'Pipeline State',
      },
    ]);
  });

  it('lists a saved rule nobody offers by its name, disabled, so it never shows blank', () => {
    expect(
      getRuleItems(undefined, [
        { name: 'filterByOwner' },
        { name: 'filterByOwner' },
      ])
    ).toEqual([
      { id: 'filterByOwner', isDisabled: true, label: 'filterByOwner' },
    ]);
  });

  it('prompts for a data product when configuring a selected-product filter', () => {
    const translate = ((key: string, options?: { type: string }) =>
      options?.type ? `${key}: ${options.type}` : key) as TFunction;

    expect(getTextArgumentCopy('dataProductIdList', translate)).toEqual({
      label: 'label.data-product',
      placeholder: 'label.search-by-type: label.data-product-lowercase',
    });
  });

  it('uses descriptor arguments for runtime rules', () => {
    const selectedRule: ArgumentsInput = { name: 'domainList' };
    const supportedRules: EventFilterRule[] = [
      {
        arguments: ['domainList', 'fqnList'],
        condition: '',
        effect: Effect.Include,
        inputType: InputType.Runtime,
        name: 'domainList',
      },
    ];

    expect(getRuntimeArguments(selectedRule, supportedRules)).toEqual([
      'domainList',
      'fqnList',
    ]);
  });

  it('falls back to selected rule argument names when rule is not runtime', () => {
    const selectedRule: ArgumentsInput = {
      arguments: [
        { input: ['Created'], name: 'eventTypeList' },
        { input: ['Updated'], name: 'updateTypeList' },
      ],
      name: 'eventTypeList',
    };

    expect(getRuntimeArguments(selectedRule, [])).toEqual([
      'eventTypeList',
      'updateTypeList',
    ]);
  });

  it('updates rule name, effect, add, and remove payloads immutably', () => {
    const selectedRules: ArgumentsInput[] = [
      { effect: Effect.Include, name: 'domainList' },
      { effect: Effect.Exclude, name: 'ownerNameList' },
    ];
    const supportedRules: EventFilterRule[] = [
      {
        arguments: ['pipelineStateList'],
        condition: '',
        effect: Effect.Include,
        name: 'pipelineStateList',
      },
    ];

    expect(
      getRulesWithName({
        index: 0,
        ruleName: 'pipelineStateList',
        selectedRules,
        supportedRules,
      })
    ).toEqual([
      {
        arguments: [{ input: [], name: 'pipelineStateList' }],
        effect: Effect.Include,
        name: 'pipelineStateList',
      },
      { effect: Effect.Exclude, name: 'ownerNameList' },
    ]);
    expect(getRulesWithEffect(selectedRules, 1, true)[1]).toEqual({
      effect: Effect.Include,
      name: 'ownerNameList',
    });
    expect(getRulesWithAddedRule(selectedRules)).toEqual([
      ...selectedRules,
      { effect: Effect.Include },
    ]);
    expect(getRulesWithoutIndex(selectedRules, 0)).toEqual([
      { effect: Effect.Exclude, name: 'ownerNameList' },
    ]);
    expect(selectedRules[0]).toEqual({
      effect: Effect.Include,
      name: 'domainList',
    });
  });

  it('maps internal and external destination type updates from a blank row', () => {
    expect(
      getDestinationTypeUpdate(
        {} as ModifiedDestination,
        SubscriptionCategory.Owners
      )
    ).toEqual({
      category: SubscriptionCategory.Owners,
      destinationType: SubscriptionCategory.Owners,
      config: { sendToOwners: true },
    });

    expect(
      getDestinationTypeUpdate(
        {} as ModifiedDestination,
        SubscriptionType.Slack
      )
    ).toEqual({
      category: SubscriptionCategory.External,
      destinationType: SubscriptionType.Slack,
      type: SubscriptionType.Slack,
    });
  });

  it('passes the header category separators through unchanged', () => {
    const headerDestination = {
      destinationType: SubscriptionType.Slack,
    } as ModifiedDestination;

    expect(getDestinationTypeUpdate(headerDestination, 'header-internal')).toBe(
      headerDestination
    );
  });

  describe('getDestinationTypeUpdate resets stale fields on category change', () => {
    const populatedSlackDestination: ModifiedDestination = {
      category: SubscriptionCategory.External,
      destinationType: SubscriptionType.Slack,
      type: SubscriptionType.Slack,
      config: {
        endpoint: 'https://hooks.slack.com/services/T00/B00/XXX',
        authType: { type: Type.Bearer, secretKey: 'secret' },
        headers: [{ key: 'X-Key', value: 'v' }],
        queryParams: [{ key: 'q', value: '1' }],
      },
      notifyDownstream: true,
      downstreamDepth: 3,
    } as ModifiedDestination;

    it('clears stale type/config/downstream settings when switching to an internal category (Slack -> Owners)', () => {
      const result = getDestinationTypeUpdate(
        populatedSlackDestination,
        SubscriptionCategory.Owners
      );

      expect(result).toEqual({
        category: SubscriptionCategory.Owners,
        destinationType: SubscriptionCategory.Owners,
        config: { sendToOwners: true },
      });
      expect(result.type).toBeUndefined();
      expect(result.config?.endpoint).toBeUndefined();
      expect(result.config?.authType).toBeUndefined();
      expect(result.config?.headers).toBeUndefined();
      expect(result.config?.queryParams).toBeUndefined();
      expect(result.notifyDownstream).toBeUndefined();
      expect(result.downstreamDepth).toBeUndefined();
    });

    it('seeds the sendTo flag for Admins and Followers without carrying prior config', () => {
      expect(
        getDestinationTypeUpdate(
          populatedSlackDestination,
          SubscriptionCategory.Admins
        )
      ).toEqual({
        category: SubscriptionCategory.Admins,
        destinationType: SubscriptionCategory.Admins,
        config: { sendToAdmins: true },
      });
      expect(
        getDestinationTypeUpdate(
          populatedSlackDestination,
          SubscriptionCategory.Followers
        )
      ).toEqual({
        category: SubscriptionCategory.Followers,
        destinationType: SubscriptionCategory.Followers,
        config: { sendToFollowers: true },
      });
    });

    it('clears stale config when switching to receiver-based internal categories (Slack -> Teams/Users)', () => {
      const toTeams = getDestinationTypeUpdate(
        populatedSlackDestination,
        SubscriptionCategory.Teams
      );

      expect(toTeams).toEqual({
        category: SubscriptionCategory.Teams,
        destinationType: SubscriptionCategory.Teams,
      });
      expect(toTeams.type).toBeUndefined();
      expect(toTeams.config).toBeUndefined();
      expect(toTeams.notifyDownstream).toBeUndefined();
      expect(toTeams.downstreamDepth).toBeUndefined();
    });

    it('does not carry the stale Slack endpoint when switching external -> external (Slack -> MSTeams/GChat/Webhook/Email)', () => {
      [
        SubscriptionType.MSTeams,
        SubscriptionType.GChat,
        SubscriptionType.Webhook,
      ].forEach((externalType) => {
        const result = getDestinationTypeUpdate(
          populatedSlackDestination,
          externalType
        );

        expect(result).toEqual({
          category: SubscriptionCategory.External,
          destinationType: externalType,
          type: externalType,
        });
        expect(result.config).toBeUndefined();
        expect(result.notifyDownstream).toBeUndefined();
        expect(result.downstreamDepth).toBeUndefined();
      });

      const toEmail = getDestinationTypeUpdate(
        populatedSlackDestination,
        SubscriptionType.Email
      );

      expect(toEmail).toEqual({
        category: SubscriptionCategory.External,
        destinationType: SubscriptionType.Email,
        type: SubscriptionType.Email,
      });
      expect(toEmail.config).toBeUndefined();
    });

    it('does not carry the internal sendTo flag when switching internal -> external (Owners -> Slack)', () => {
      const ownersDestination: ModifiedDestination = {
        category: SubscriptionCategory.Owners,
        destinationType: SubscriptionCategory.Owners,
        type: SubscriptionType.Email,
        config: { sendToOwners: true },
        notifyDownstream: true,
        downstreamDepth: 2,
      } as ModifiedDestination;

      const result = getDestinationTypeUpdate(
        ownersDestination,
        SubscriptionType.Slack
      );

      expect(result).toEqual({
        category: SubscriptionCategory.External,
        destinationType: SubscriptionType.Slack,
        type: SubscriptionType.Slack,
      });
      expect(result.config).toBeUndefined();
      expect(result.config?.sendToOwners).toBeUndefined();
      expect(result.notifyDownstream).toBeUndefined();
      expect(result.downstreamDepth).toBeUndefined();
    });
  });

  it('defaults and clears downstream depth when notify downstream changes', () => {
    expect(
      getDestinationWithNotifyDownstream({} as ModifiedDestination, true)
    ).toEqual({
      downstreamDepth: ALERT_AI_DEFAULT_DOWNSTREAM_DEPTH,
      notifyDownstream: true,
    });

    expect(
      getDestinationWithNotifyDownstream(
        {
          downstreamDepth: 4,
          notifyDownstream: true,
        } as ModifiedDestination,
        false
      )
    ).toEqual({
      downstreamDepth: undefined,
      notifyDownstream: false,
    });
  });

  it('detects selected external destinations for test action enablement', () => {
    expect(
      hasExternalDestinationConfig([
        {
          category: SubscriptionCategory.External,
          config: {},
          type: SubscriptionType.Slack,
        } as ModifiedDestination,
      ])
    ).toBe(true);

    expect(
      hasExternalDestinationConfig([
        {
          category: SubscriptionCategory.External,
          config: { endpoint: 'https://example.com' },
        } as ModifiedDestination,
        {
          category: SubscriptionCategory.Owners,
          config: { endpoint: 'https://example.com' },
        } as ModifiedDestination,
      ])
    ).toBe(false);
  });
});

describe('setValueAtPath', () => {
  const asValue = (obj: unknown) => obj as AlertAiFormValue;
  const asRecord = (value: AlertAiFormValue) =>
    value as unknown as Record<string, unknown>;

  it('sets a nested path and returns a new root', () => {
    const source = asValue({ input: {}, destinations: [] });
    const result = setValueAtPath(source, ['input', 'foo'], 'bar');

    expect(result).not.toBe(source);
    expect(asRecord(result).input).toEqual({ foo: 'bar' });
  });

  it('preserves off-path sibling references (structural sharing)', () => {
    const source = asValue({
      input: { a: 1 },
      destinations: [{ id: 'a' }, { id: 'b' }],
    });
    const result = setValueAtPath(source, ['destinations', 0, 'id'], 'z');
    const record = asRecord(result);
    const destinations = record.destinations as Array<{ id: string }>;
    const sourceDestinations = asRecord(source).destinations as Array<{
      id: string;
    }>;

    // Changed node is a fresh copy...
    expect(destinations[0]).not.toBe(sourceDestinations[0]);
    expect(destinations[0].id).toBe('z');
    // ...but the untouched sibling and off-path branch keep their reference, so React skips them.
    expect(destinations[1]).toBe(sourceDestinations[1]);
    expect(record.input).toBe(asRecord(source).input);
  });

  it('creates a missing container as array or object based on the next segment', () => {
    expect(asRecord(setValueAtPath(asValue({}), ['a', 0], 'x')).a).toEqual([
      'x',
    ]);
    expect(asRecord(setValueAtPath(asValue({}), ['a', 'b'], 'x')).a).toEqual({
      b: 'x',
    });
  });

  it('returns nextValue for an empty path', () => {
    expect(setValueAtPath(asValue({ a: 1 }), [], 'replaced')).toBe('replaced');
  });
});

describe('updateAlertAiValue', () => {
  it('dispatches a functional updater, not a value', () => {
    const onChange = jest.fn();

    updateAlertAiValue({} as AlertAiFormValue, onChange, ['input', 'x'], 1);

    expect(onChange).toHaveBeenCalledTimes(1);
    expect(typeof onChange.mock.calls[0][0]).toBe('function');
  });

  it('composes rapid successive writes so neither clobbers the other', () => {
    const onChange = jest.fn();
    const prev = { input: {}, destinations: [{ config: { headers: [{}] } }] };

    // Two quick writes both captured before any re-render — the empty-header-key 400 scenario.
    updateAlertAiValue(
      prev as unknown as AlertAiFormValue,
      onChange,
      ['destinations', 0, 'config', 'headers', 0, 'key'],
      'k'
    );
    updateAlertAiValue(
      prev as unknown as AlertAiFormValue,
      onChange,
      ['destinations', 0, 'config', 'headers', 0, 'value'],
      'v'
    );

    const applied = onChange.mock.calls.reduce(
      (state, [updater]) => updater(state),
      prev as unknown
    );

    expect(applied).toEqual({
      input: {},
      destinations: [{ config: { headers: [{ key: 'k', value: 'v' }] } }],
    });
  });
});
