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
  FieldProp,
  FieldTypes,
  FormFields,
  HookForm,
  Typography,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { trim } from 'lodash';
import React, { useRef, useState } from 'react';
import { useForm } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import { ERROR_MESSAGE } from '../../../../../../constants/constants';
import { CreatePolicy } from '../../../../../../generated/api/policies/createPolicy';
import { useUnsavedChangesPrompt } from '../../../../../../hooks/discovery/personal-space/useUnsavedChangesPrompt';
import { addPolicy } from '../../../../../../rest/rolesAPIV1';
import { getIsErrorMatch } from '../../../../../../utils/APIUtils';
import { getEntityName } from '../../../../../../utils/EntityNameUtils';
import {
  showErrorToast,
  showSuccessToast,
} from '../../../../../../utils/ToastUtils';
import RichTextEditor from '../../../../../common/RichTextEditor/RichTextEditor';
import { EditorContentRef } from '../../../../../common/RichTextEditor/RichTextEditor.interface';
import UnsavedChangesPrompt from '../../components/UnsavedChangesPrompt';
import { INITIAL_RULE } from './AccessControl.constants';
import type { AccessControlView } from './AccessControl.types';
import { PolicyTestCard } from './PolicyTestCard';
import { validateConditions } from './RuleCondition.utils';
import { RuleEditor } from './RuleEditor';
import { RuleSet, storeRules, validRules } from './RuleStorage.utils';

interface FormValues {
  name: string;
}

interface AccessControlAddPolicyFormProps {
  onCreated?: (policy: { id: string }) => Promise<void>;
  onNavigate: (view: AccessControlView) => void;
}

const AccessControlAddPolicyForm: React.FC<AccessControlAddPolicyFormProps> = ({
  onNavigate,
  onCreated,
}) => {
  const { t } = useTranslation();
  const descEditorRef = useRef<EditorContentRef>(null);

  const form = useForm<FormValues>({
    defaultValues: { name: '' },
  });

  const [sets, setSets] = useState<RuleSet[]>([
    { rule: { ...INITIAL_RULE, resources: ['all'] } },
  ]);
  const [edited, setEdited] = useState(false);
  const rules = storeRules([sets]);
  const name = form.watch('name').trim();

  const nameFields: FieldProp[] = [
    {
      name: 'name',
      label: t('label.name'),
      type: FieldTypes.TEXT,
      required: true,
      placeholder: t('label.policy-name'),
      props: { 'data-testid': 'policy-name-input' },
      rules: {
        required: t('label.field-required', { field: t('label.name') }),
      },
    },
  ];

  const [isSaveLoading, setIsSaveLoading] = useState(false);
  // The description editor holds its value outside the form, so it counts
  // as an edit too.
  const [hasDescription, setHasDescription] = useState(false);
  const { runGuarded, promptProps } = useUnsavedChangesPrompt(
    form.formState.isDirty || edited || hasDescription
  );

  const handleCreate = async () => {
    await form.handleSubmit(async (policyData) => {
      if (!name || !validRules(rules)) {
        showErrorToast(
          t('message.field-text-is-invalid', { fieldText: t('label.rule') })
        );

        return;
      }

      setIsSaveLoading(true);
      try {
        const description = descEditorRef.current?.getEditorContent() ?? '';
        if (!(await validateConditions(rules))) {
          showErrorToast(t('label.invalid-condition'));

          return;
        }
        const payload: CreatePolicy = {
          name: trim(policyData.name),
          description,
          rules: rules.map((rule) => ({
            ...rule,
            name: rule.name.trim(),
            condition: rule.condition || undefined,
          })),
        };
        const policy = await addPolicy(payload);
        showSuccessToast(
          t('server.create-entity-success', { entity: t('label.policy') })
        );
        if (onCreated) {
          await onCreated(policy);

          return;
        }
        onNavigate({
          type: 'policies-detail',
          fqn: policy.fullyQualifiedName ?? policy.name,
          name: getEntityName(policy),
        });
      } catch (error) {
        showErrorToast(
          getIsErrorMatch(error as AxiosError, ERROR_MESSAGE.alreadyExist)
            ? t('server.entity-already-exist', {
                entity: t('label.policy'),
                entityPlural: t('label.policy-plural'),
                name: trim(policyData.name),
              })
            : (error as AxiosError)
        );
      } finally {
        setIsSaveLoading(false);
      }
    })();
  };

  return (
    <Box className="tw:h-full tw:min-h-0" direction="col">
      {/* Scrollable form area */}
      <div className="tw:overflow-y-auto tw:flex tw:flex-wrap tw:items-start tw:px-8 tw:pb-8 tw:gap-6">
        <Box
          className="tw:min-w-0 tw:flex-1 tw:basis-96"
          data-testid="add-policy-container"
          direction="col"
          gap={5}>
          <HookForm form={form}>
            <FormFields fields={nameFields} />
          </HookForm>

          <Box direction="col" gap={1}>
            <Typography
              className="tw:text-secondary"
              size="text-sm"
              weight="medium">
              {t('label.description')}
            </Typography>
            <RichTextEditor
              className="new-form-style"
              data-testid="policy-description-input"
              placeHolder={t('message.write-your-description')}
              ref={descEditorRef}
              onTextChange={(value) => setHasDescription(Boolean(value.trim()))}
            />
          </Box>

          {/* Rule section */}
          <Box direction="col" gap={3}>
            <Box
              className="tw:border-t tw:border-secondary tw:pt-4"
              direction="col">
              <Typography
                className="tw:text-primary"
                size="text-sm"
                weight="semibold">
                {t('label.add-entity', { entity: t('label.rule') })}
              </Typography>
            </Box>
            <Card variant="muted">
              <RuleEditor
                sets={sets}
                onChange={(next) => {
                  setEdited(true);
                  setSets(next);
                }}
              />
            </Card>
          </Box>
        </Box>
        <Box className="tw:w-full tw:lg:w-80" direction="col" gap={4}>
          {' '}
          <PolicyTestCard
            disabled={!name || !validRules(rules)}
            draft={{
              policies: [{ name, rules }],
              roles: [],
              assignments: [],
            }}
          />
        </Box>
      </div>

      {/* Fixed footer */}
      <Box
        className="tw:shrink-0 tw:border-t tw:border-secondary tw:bg-surface tw:px-6 tw:py-4"
        data-testid="add-policy-footer"
        direction="row"
        gap={3}
        justify="end">
        <Button
          color="tertiary"
          data-testid="cancel-btn"
          onPress={() => runGuarded(() => onNavigate({ type: 'policies' }))}>
          {t('label.cancel')}
        </Button>
        <UnsavedChangesPrompt {...promptProps} />
        <Button
          color="primary"
          data-testid="submit-btn"
          isLoading={isSaveLoading}
          onPress={() => void handleCreate()}>
          {t('label.create')}
        </Button>
      </Box>
    </Box>
  );
};

export default AccessControlAddPolicyForm;
