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
  Box,
  Button,
  Card,
  Input,
  Select,
  SelectItemType,
  Typography,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { debounce } from 'lodash';
import { FC, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { SearchIndex } from '../../../../../../enums/search.enum';
import { Operation } from '../../../../../../generated/entity/policies/accessControl/resourcePermission';
import { useIsAiMode } from '../../../../../../hooks/useAppMode';
import {
  evaluatePermission,
  PermissionEvaluationDebugInfo,
} from '../../../../../../rest/permissionAPI';
import { searchQuery } from '../../../../../../rest/searchAPI';
import { showErrorToast } from '../../../../../../utils/ToastUtils';
import {
  DEBUG_REASON_KEYS,
  OPERATION_ITEMS,
  RESOURCE_ITEMS,
} from './AccessControl.constants';
import AccessControlUserPermissions from './AccessControlUserPermissions';
import { DebuggerProps, DebuggerQuestion } from './DebuggerQuestion';

const UserDebugger: FC = () => {
  const { t } = useTranslation();
  const [selectedUsername, setSelectedUsername] = useState('');
  const [evaluationInfo, setEvaluationInfo] =
    useState<PermissionEvaluationDebugInfo>();
  const [loadingEvaluation, setLoadingEvaluation] = useState(false);
  const [userOptions, setUserOptions] = useState<SelectItemType[]>([]);
  const [isSearchingUsers, setIsSearchingUsers] = useState(true);
  const userSearchIdRef = useRef(0);

  const evaluationRequestIdRef = useRef(0);

  // Evaluation form state
  const [formResource, setFormResource] = useState<string | null>(null);
  const [formOperation, setFormOperation] = useState<string | null>(null);
  const [formResourceId, setFormResourceId] = useState('');
  const [formErrors, setFormErrors] = useState<Record<string, string>>({});

  const searchUsers = useMemo(
    () =>
      debounce(async (searchText: string) => {
        // Each keystroke bumps the id, so a response from an older search cannot replace the list or end loading.
        const requestId = userSearchIdRef.current;
        try {
          const response = await searchQuery({
            query: searchText.trim() || '*',
            pageNumber: 1,
            pageSize: 10,
            filters: '',
            sortField: '',
            sortOrder: '',
            searchIndex: SearchIndex.USER,
            includeDeleted: false,
            trackTotalHits: false,
            fetchSource: true,
            includeFields: ['name', 'displayName'],
          });

          const options = response.hits.hits.map(
            (hit: { _source: { name: string; displayName?: string } }) => ({
              id: hit._source.name,
              label: `${hit._source.displayName || hit._source.name} (${
                hit._source.name
              })`,
            })
          );

          if (requestId === userSearchIdRef.current) {
            setUserOptions(options);
          }
        } catch {
          if (requestId === userSearchIdRef.current) {
            setUserOptions([]);
          }
        } finally {
          if (requestId === userSearchIdRef.current) {
            setIsSearchingUsers(false);
          }
        }
      }, 300),
    []
  );

  useEffect(() => {
    searchUsers('');
    searchUsers.flush();

    return () => {
      searchUsers.cancel();
      userSearchIdRef.current += 1;
      evaluationRequestIdRef.current += 1;
    };
  }, [searchUsers]);

  const handleUserSelect = (username: string) => {
    evaluationRequestIdRef.current += 1;
    setLoadingEvaluation(false);
    setSelectedUsername(username);
    setEvaluationInfo(undefined);
  };

  const validateForm = (): boolean => {
    const errors: Record<string, string> = {};

    if (!formResource) {
      errors.resource = t('label.field-required', {
        field: t('label.resource'),
      });
    }

    if (!formOperation) {
      errors.operation = t('label.field-required', {
        field: t('label.operation'),
      });
    }

    setFormErrors(errors);

    return Object.keys(errors).length === 0;
  };

  const handleEvaluate = async () => {
    if (!selectedUsername) {
      showErrorToast(t('message.select-user-first'));

      return;
    }

    if (!validateForm()) {
      return;
    }

    const requestId = ++evaluationRequestIdRef.current;
    setLoadingEvaluation(true);
    try {
      const response = await evaluatePermission(
        selectedUsername,
        formResource ?? '',
        formOperation as Operation,
        formResourceId || undefined
      );
      if (requestId === evaluationRequestIdRef.current) {
        setEvaluationInfo(response.data);
      }
    } catch (error) {
      if (requestId === evaluationRequestIdRef.current) {
        showErrorToast(error as AxiosError);
      }
    } finally {
      if (requestId === evaluationRequestIdRef.current) {
        setLoadingEvaluation(false);
      }
    }
  };

  const renderEvaluationResult = () => {
    if (!evaluationInfo) {
      return null;
    }

    const allowedColor = evaluationInfo.allowed
      ? 'tw:text-success-primary'
      : 'tw:text-error-primary';

    return (
      <Card
        className="tw:mt-4 tw:overflow-hidden"
        data-testid="evaluation-result"
        variant="muted">
        <Box
          className={`tw:px-6 tw:py-4 tw:border-b-2 ${
            evaluationInfo.allowed
              ? 'tw:bg-success-primary tw:border-success-subtle'
              : 'tw:bg-error-primary tw:border-error-subtle'
          }`}>
          <Typography
            className="tw:text-primary"
            size="text-md"
            weight="semibold">
            {t('label.permission-evaluation-result')}
          </Typography>
        </Box>
        <Box className="tw:p-6" direction="col" gap={4}>
          <Box
            className="tw:bg-tertiary tw:p-4 tw:rounded-lg"
            direction="col"
            gap={2}>
            <Typography
              className="tw:text-primary"
              size="text-lg"
              weight="semibold">
              {`${t('label.decision')}: ${evaluationInfo.finalDecision}`}
            </Typography>
            <Typography className="tw:text-tertiary" size="text-sm">
              {`${t('label.user')} `}
              <strong>{evaluationInfo.user.name}</strong>
              {` ${t('label.is')} `}
              <strong className={allowedColor}>
                {evaluationInfo.allowed
                  ? t('label.allowed')
                  : t('label.denied')}
              </strong>
              {` ${t('label.to-perform')} `}
              <strong>{evaluationInfo.operation}</strong>
              {` ${t('label.on')} `}
              <strong>{evaluationInfo.resource}</strong>
              {evaluationInfo.resourceId && ` (${evaluationInfo.resourceId})`}
            </Typography>
          </Box>

          {evaluationInfo.summary && (
            <Box
              className="tw:bg-tertiary tw:p-4 tw:rounded-lg"
              direction="row"
              gap={4}
              wrap="wrap">
              <Typography className="tw:text-secondary" size="text-sm">
                {`${t('label.policies-evaluated')}: ${
                  evaluationInfo.summary.totalPoliciesEvaluated
                }`}
              </Typography>
              <Typography className="tw:text-secondary" size="text-sm">
                {`${t('label.rules-evaluated')}: ${
                  evaluationInfo.summary.totalRulesEvaluated
                }`}
              </Typography>
              <Typography className="tw:text-secondary" size="text-sm">
                {`${t('label.matching-rule-plural')}: ${
                  evaluationInfo.summary.matchingRules
                }`}
              </Typography>
              <Typography className="tw:text-success-primary" size="text-sm">
                {`${t('label.allow-rule-plural')}: ${
                  evaluationInfo.summary.allowRules
                }`}
              </Typography>
              <Typography className="tw:text-error-primary" size="text-sm">
                {`${t('label.deny-rule-plural')}: ${
                  evaluationInfo.summary.denyRules
                }`}
              </Typography>
              <Typography className="tw:text-secondary" size="text-sm">
                {t('label.time-ms', {
                  milliseconds: evaluationInfo.summary.evaluationTimeMs,
                })}
              </Typography>
            </Box>
          )}

          <Box direction="col" gap={2}>
            {evaluationInfo.evaluationSteps?.length > 0 && (
              <Typography
                className="tw:text-primary"
                size="text-sm"
                weight="semibold">
                {`${t('label.evaluation-step-plural')}:`}
              </Typography>
            )}
            {evaluationInfo.evaluationSteps?.map((step) => {
              const stepEffectColor =
                step.effect.toUpperCase() === 'ALLOW'
                  ? 'tw:text-success-primary'
                  : 'tw:text-error-primary';

              return (
                <Card
                  className="tw:flex tw:flex-col tw:gap-2 tw:p-4 tw:bg-tertiary tw:border-l-4 tw:border-l-utility-gray-500"
                  key={step.stepNumber}>
                  <Box align="center" direction="row" gap={2} wrap="wrap">
                    <Typography className="tw:text-secondary" size="text-sm">
                      {`${t('label.step')} ${step.stepNumber}: `}
                    </Typography>
                    <Typography
                      className="tw:text-primary"
                      size="text-sm"
                      weight="semibold">
                      {step.policy.name}
                    </Typography>
                    <Typography className="tw:text-secondary" size="text-sm">
                      {`- ${t('label.rule')}: ${step.rule}`}
                    </Typography>
                  </Box>
                  <Typography className="tw:text-secondary" size="text-sm">
                    {`${t('label.source')}: ${step.source} (${
                      step.sourceEntity.name
                    })`}
                  </Typography>
                  <Typography className="tw:text-secondary" size="text-sm">
                    {`${t('label.effect')}: `}
                    <strong className={stepEffectColor}>{step.effect}</strong>
                  </Typography>
                  <Typography className="tw:text-secondary" size="text-sm">
                    {`${t('label.matched')}: `}
                    <strong>
                      {step.matched ? t('label.yes') : t('label.no')}
                    </strong>
                  </Typography>
                  <Typography className="tw:text-tertiary" size="text-xs">
                    {step.matchReason}
                  </Typography>
                  {step.conditionEvaluations.length > 0 && (
                    <Box direction="col" gap={1}>
                      <Typography className="tw:text-secondary" size="text-sm">
                        {`${t('label.condition-plural')}:`}
                      </Typography>
                      {step.conditionEvaluations.map((cond) => (
                        <Box
                          align="center"
                          direction="row"
                          gap={2}
                          key={cond.condition}>
                          <Typography className="tw:text-xs tw:font-mono tw:bg-secondary tw:px-1 tw:rounded">
                            {cond.condition}
                          </Typography>
                          <Typography
                            className="tw:text-secondary"
                            size="text-xs">
                            {` → ${
                              cond.result ? t('label.true') : t('label.false')
                            }`}
                          </Typography>
                          <Typography
                            className="tw:text-tertiary"
                            size="text-xs">
                            {`(${cond.evaluationDetails})`}
                          </Typography>
                        </Box>
                      ))}
                    </Box>
                  )}
                </Card>
              );
            })}
          </Box>

          {evaluationInfo.summary?.reasonsForDecision && (
            <Box
              className="tw:bg-tertiary tw:p-4 tw:rounded-lg"
              direction="col"
              gap={2}>
              <Typography
                className="tw:text-primary"
                size="text-sm"
                weight="semibold">
                {`${t('label.reasons-for-decision')}:`}
              </Typography>
              {evaluationInfo.summary.reasonsForDecision.map((reason) => (
                <Typography
                  className="tw:text-secondary"
                  key={reason}
                  size="text-sm">
                  {`• ${
                    DEBUG_REASON_KEYS[reason]
                      ? t(DEBUG_REASON_KEYS[reason])
                      : reason
                  }`}
                </Typography>
              ))}
            </Box>
          )}
        </Box>
      </Card>
    );
  };

  return (
    <Box
      className="tw:pt-0 tw:px-8 tw:pb-8"
      data-testid="admin-permission-debugger"
      direction="col"
      gap={4}>
      {/* Card 1: Select a user */}
      <Card variant="muted">
        <Card.Content>
          <Box direction="col" gap={4}>
            <Typography weight="semibold">
              {t('label.select-user-to-debug-permissions')}
            </Typography>

            <Box className="tw:max-w-100 tw:min-w-64 tw:mt-2">
              <Select.ComboBox
                allowsEmptyCollection
                showSearchIcon
                aria-label={t('label.select-user-to-debug-permissions')}
                className="tw:min-w-80"
                entityLabel={t('label.user-plural')}
                isLoading={isSearchingUsers}
                items={userOptions}
                placeholder={t('label.search-entity', {
                  entity: t('label.user'),
                })}
                onInputChange={(v) => {
                  // Loading from the keystroke, so a user of the previous search cannot be picked meanwhile.
                  userSearchIdRef.current += 1;
                  setIsSearchingUsers(true);
                  searchUsers(v);
                }}
                onSelectionChange={(key) =>
                  handleUserSelect(key ? String(key) : '')
                }>
                {(item) => (
                  <Select.Item id={item.id} key={item.id}>
                    {item.label}
                  </Select.Item>
                )}
              </Select.ComboBox>
            </Box>

            {selectedUsername && (
              <Typography className="tw:text-secondary" size="text-sm">
                {`${t('label.selected-entity', {
                  entity: t('label.user-lowercase'),
                })}: `}
                <strong>{selectedUsername}</strong>
              </Typography>
            )}
          </Box>
        </Card.Content>
      </Card>

      {/* Card 2: Evaluate Permission */}
      <Card className="tw:overflow-hidden" variant="muted">
        <Box className="tw:px-6 tw:py-4 tw:border-b tw:border-secondary">
          <Typography
            className="tw:text-primary"
            size="text-sm"
            weight="semibold">
            {t('label.evaluate-permission')}
          </Typography>
        </Box>
        <Box className="tw:p-6">
          {!selectedUsername ? (
            <Typography className="tw:text-tertiary" size="text-sm">
              {t('message.select-user-first')}
            </Typography>
          ) : (
            <Box direction="col" gap={4}>
              <Box align="start" direction="row" gap={4} wrap="wrap">
                <Box className="tw:min-w-48" direction="col" gap={1}>
                  <Typography
                    className="tw:text-secondary"
                    size="text-sm"
                    weight="medium">
                    {`${t('label.resource')} *`}
                  </Typography>
                  <Select
                    aria-label={t('label.resource')}
                    items={RESOURCE_ITEMS}
                    placeholder={t('label.select-entity', {
                      entity: t('label.resource'),
                    })}
                    selectedKey={formResource}
                    onSelectionChange={(key) => {
                      setFormResource(key ? String(key) : null);
                      setFormErrors((prev) => ({ ...prev, resource: '' }));
                    }}>
                    {(item) => (
                      <Select.Item id={item.id} key={item.id}>
                        {item.label}
                      </Select.Item>
                    )}
                  </Select>
                  {formErrors.resource && (
                    <Typography
                      className="tw:text-error-primary"
                      size="text-xs">
                      {formErrors.resource}
                    </Typography>
                  )}
                </Box>

                <Box className="tw:min-w-48" direction="col" gap={1}>
                  <Typography
                    className="tw:text-secondary"
                    size="text-sm"
                    weight="medium">
                    {`${t('label.operation')} *`}
                  </Typography>
                  <Select
                    aria-label={t('label.operation')}
                    items={OPERATION_ITEMS}
                    placeholder={t('label.select-entity', {
                      entity: t('label.operation'),
                    })}
                    selectedKey={formOperation}
                    onSelectionChange={(key) => {
                      setFormOperation(key ? String(key) : null);
                      setFormErrors((prev) => ({ ...prev, operation: '' }));
                    }}>
                    {(item) => (
                      <Select.Item id={item.id} key={item.id}>
                        {item.label}
                      </Select.Item>
                    )}
                  </Select>
                  {formErrors.operation && (
                    <Typography
                      className="tw:text-error-primary"
                      size="text-xs">
                      {formErrors.operation}
                    </Typography>
                  )}
                </Box>

                <Box className="tw:min-w-64" direction="col" gap={1}>
                  <Typography
                    className="tw:text-secondary"
                    size="text-sm"
                    weight="medium">
                    {`${t('label.resource-fqn-or-id')} (${t(
                      'label.optional'
                    )})`}
                  </Typography>
                  <Input
                    placeholder={t('label.enter-resource-fqn-or-id')}
                    value={formResourceId}
                    onChange={(value) => setFormResourceId(value)}
                  />
                </Box>
              </Box>

              <Box>
                <Button
                  color="primary"
                  data-testid="evaluate-permission-button"
                  isLoading={loadingEvaluation}
                  onPress={handleEvaluate}>
                  {t('label.evaluate')}
                </Button>
              </Box>
            </Box>
          )}
        </Box>
      </Card>

      {/* Card 3: Permission Evaluation Result (only after evaluating) */}
      {renderEvaluationResult()}

      {/* Card 4: Permissions for {username} (only after user is selected) */}
      {selectedUsername && (
        <Card className="tw:overflow-hidden tw:w-full" variant="muted">
          <Box className="tw:px-6 tw:py-4 tw:border-b tw:border-secondary">
            <Typography
              className="tw:text-primary"
              size="text-sm"
              weight="semibold">
              {`${t('label.permissions-for')} ${selectedUsername}`}
            </Typography>
          </Box>
          <Box className="tw:p-6">
            <AccessControlUserPermissions
              isLoggedInUser={false}
              username={selectedUsername}
            />
          </Box>
        </Card>
      )}
    </Box>
  );
};

export default function AccessControlDebuggerPanel({
  resultActions,
  onSetHeaderActions,
}: DebuggerProps) {
  return useIsAiMode() ? (
    <DebuggerQuestion
      resultActions={resultActions}
      onSetHeaderActions={onSetHeaderActions}
    />
  ) : (
    <UserDebugger />
  );
}
