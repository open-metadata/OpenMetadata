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
  Checkbox,
  Input,
  PasswordInput,
  Select,
} from '@openmetadata/ui-core-components';
import { omit } from 'lodash';
import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Node } from 'reactflow';
import { MASKED_PASSWORD_VALUE } from '../../../../constants/Secrets.constants';
import { useWorkflowModeContext } from '../../../../contexts/WorkflowModeContext';
import { CommitSigningKey } from '../../../../generated/governance/workflows/elements/nodes/automatedTask/sinkConfig/gitSinkConfig';
import { SinkType } from '../../../../generated/governance/workflows/elements/nodes/automatedTask/sinkTask';
import {
  createNodeConfig,
  isValidString,
} from '../../../../utils/WorkflowBuilderUtils';

import { FormActionButtons } from './FormActionButtons';
import { MetadataFormSection } from './MetadataFormSection';

interface SinkTaskFormProps {
  node: Node;
  onSave: (nodeId: string, config: Record<string, unknown>) => void;
  onClose: () => void;
  onDelete?: (nodeId: string) => void;
}

interface SinkNodeConfig {
  repositoryUrl?: string;
  branch?: string;
  basePath?: string;
  credentials?: { type?: string; token?: string };
  conflictResolution?: string;
  commitConfig?: {
    messageTemplate?: string;
    authorName?: string;
    authorEmail?: string;
  };
  signingKey?: CommitSigningKey;
  allowUnsignedFastPush?: boolean;
}

interface SinkTaskConfig {
  sinkType?: SinkType;
  outputFormat?: string;
  sinkConfig?: SinkNodeConfig;
}

interface SinkNodeData {
  displayName?: string;
  label?: string;
  description?: string;
  config?: SinkTaskConfig;
}

interface SinkFormData {
  displayName: string;
  description: string;
  repositoryUrl: string;
  branch: string;
  basePath: string;
  token: string;
  conflictResolution: string;
  commitMessageTemplate: string;
  authorName: string;
  authorEmail: string;
  signingPrivateKey: string;
  signingPassphrase: string;
  allowUnsignedFastPush: boolean;
}

type SinkFormTextField = {
  [K in keyof SinkFormData]: SinkFormData[K] extends string ? K : never;
}[keyof SinkFormData];

const buildSinkConnectionValues = (sinkConfig: SinkNodeConfig) => ({
  repositoryUrl: sinkConfig.repositoryUrl || '',
  branch: sinkConfig.branch || 'main',
  basePath: sinkConfig.basePath || 'metadata',
  token: sinkConfig.credentials?.token || '',
  conflictResolution: sinkConfig.conflictResolution || 'overwriteExternal',
  signingPrivateKey: sinkConfig.signingKey?.privateKey || '',
  signingPassphrase: sinkConfig.signingKey?.passphrase || '',
  allowUnsignedFastPush: sinkConfig.allowUnsignedFastPush ?? false,
});

const buildSinkMetaValues = (
  data: SinkNodeData,
  sinkConfig: SinkNodeConfig,
  t: ReturnType<typeof useTranslation>['t']
) => ({
  displayName: data.displayName || data.label || '',
  description: data.description || '',
  commitMessageTemplate:
    sinkConfig.commitConfig?.messageTemplate ||
    'Sync {entityType}: {entityName}',
  authorName: sinkConfig.commitConfig?.authorName || t('label.brand-name-bot'),
  authorEmail: sinkConfig.commitConfig?.authorEmail || 'bot@openmetadata.org',
});

const buildSigningKey = (
  formData: SinkFormData
): CommitSigningKey | undefined => {
  let signingKey: CommitSigningKey | undefined;
  if (formData.signingPrivateKey) {
    signingKey = { privateKey: formData.signingPrivateKey };
    if (formData.signingPassphrase) {
      signingKey.passphrase = formData.signingPassphrase;
    }
  }

  return signingKey;
};

// Fields the form does not render (apiBaseUrl, retryConfig, timeout, ...) come
// from the stored config, so saving the node does not drop them. signingKey and
// allowUnsignedFastPush are rebuilt from the form: an empty key or an unchecked
// box leaves the field out rather than sending an empty or default value.
const buildSinkConfig = (
  storedSinkConfig: SinkNodeConfig,
  formData: SinkFormData
): SinkNodeConfig => {
  const signingKey = buildSigningKey(formData);

  return {
    ...omit(storedSinkConfig, ['signingKey', 'allowUnsignedFastPush']),
    repositoryUrl: formData.repositoryUrl,
    branch: formData.branch,
    basePath: formData.basePath,
    credentials: {
      ...storedSinkConfig.credentials,
      type: 'token',
      token: formData.token,
    },
    conflictResolution: formData.conflictResolution,
    commitConfig: {
      ...storedSinkConfig.commitConfig,
      messageTemplate: formData.commitMessageTemplate,
      authorName: formData.authorName,
      authorEmail: formData.authorEmail,
    },
    ...(signingKey && { signingKey }),
    ...(formData.allowUnsignedFastPush && { allowUnsignedFastPush: true }),
  };
};

type SinkSecretField = 'token' | 'signingPrivateKey' | 'signingPassphrase';

const CLEARING_KEYS = new Set(['Backspace', 'Delete']);

// A masked secret stands for the stored value. Focusing it empties the field, so
// what the user types or pastes is taken as is; until the field changes, it
// still stands for the stored value and is sent back as the mask.
const withPendingMasks = (
  formData: SinkFormData,
  pendingMasks: SinkSecretField[]
): SinkFormData =>
  pendingMasks.reduce<SinkFormData>(
    (data, field) => ({ ...data, [field]: MASKED_PASSWORD_VALUE }),
    formData
  );

// A masked passphrase belongs to the stored key, so replacing that key resets it.
const applySecretChange = (
  prev: SinkFormData,
  field: SinkSecretField,
  value: string,
  replacesStoredSecret: boolean
): SinkFormData => {
  const resetsPassphrase =
    replacesStoredSecret &&
    field === 'signingPrivateKey' &&
    prev.signingPassphrase === MASKED_PASSWORD_VALUE;

  return {
    ...prev,
    [field]: value,
    ...(resetsPassphrase && { signingPassphrase: '' }),
  };
};

export const SinkTaskForm: React.FC<SinkTaskFormProps> = ({
  node,
  onSave,
  onClose,
  onDelete,
}) => {
  const { t } = useTranslation();
  const { isFormDisabled } = useWorkflowModeContext();

  const conflictResolutionOptions = useMemo(
    () => [
      { label: t('message.select-conflict-resolution'), value: '' },
      {
        label: t('label.overwrite-external-changes'),
        value: 'overwriteExternal',
      },
      {
        label: t('label.preserve-external-changes'),
        value: 'preserveExternal',
      },
      { label: t('label.fail-on-conflict'), value: 'fail' },
    ],
    [t]
  );

  const [formData, setFormData] = useState<SinkFormData>({
    displayName: '',
    description: '',
    repositoryUrl: '',
    branch: 'main',
    basePath: 'metadata',
    token: '',
    conflictResolution: 'overwriteExternal',
    commitMessageTemplate: 'Sync {entityType}: {entityName}',
    authorName: t('label.brand-name-bot'),
    authorEmail: 'bot@openmetadata.org',
    signingPrivateKey: '',
    signingPassphrase: '',
    allowUnsignedFastPush: false,
  });

  const updateFormData = useCallback(
    (field: SinkFormTextField, value: string) => {
      setFormData((prev) => ({ ...prev, [field]: value }));
    },
    []
  );

  const [pendingMasks, setPendingMasks] = useState<SinkSecretField[]>([]);

  const handleSecretFocus = useCallback(
    (field: SinkSecretField) => {
      if (formData[field] === MASKED_PASSWORD_VALUE) {
        setPendingMasks((prev) => [...prev, field]);
        setFormData((prev) => ({ ...prev, [field]: '' }));
      }
    },
    [formData]
  );

  const handleSecretBlur = useCallback(
    (field: SinkSecretField) => {
      if (pendingMasks.includes(field)) {
        setPendingMasks((prev) => prev.filter((item) => item !== field));
        setFormData((prev) => ({ ...prev, [field]: MASKED_PASSWORD_VALUE }));
      }
    },
    [pendingMasks]
  );

  const handleSecretChange = useCallback(
    (field: SinkSecretField, value: string) => {
      const replacesStoredSecret = pendingMasks.includes(field);
      setPendingMasks((prev) => prev.filter((item) => item !== field));
      setFormData((prev) =>
        applySecretChange(prev, field, value, replacesStoredSecret)
      );
    },
    [pendingMasks]
  );

  // Deleting in a field that still stands for the stored secret clears that
  // secret: the field is already empty, so no change event would report it.
  const handleSecretKeyDown = useCallback(
    (field: SinkSecretField, key: string) => {
      if (CLEARING_KEYS.has(key) && pendingMasks.includes(field)) {
        handleSecretChange(field, '');
      }
    },
    [pendingMasks, handleSecretChange]
  );

  const handleAllowUnsignedFastPushChange = useCallback((value: boolean) => {
    setFormData((prev) => ({ ...prev, allowUnsignedFastPush: value }));
  }, []);

  const submittedData = withPendingMasks(formData, pendingMasks);

  const isSigningKeyConfigured =
    submittedData.signingPrivateKey === MASKED_PASSWORD_VALUE;

  useEffect(() => {
    if (node?.data) {
      const data = node.data as SinkNodeData;
      const sinkConfig = data.config?.sinkConfig ?? {};

      setFormData({
        ...buildSinkMetaValues(data, sinkConfig, t),
        ...buildSinkConnectionValues(sinkConfig),
      });
      setPendingMasks([]);
    }
  }, [node]);

  const handleSave = () => {
    const storedConfig = (node.data as SinkNodeData)?.config ?? {};
    // Saving writes a git sink, so only a stored git sinkConfig is carried over;
    // another sink type's fields and masked secrets are not valid git config.
    const storedGitSinkConfig =
      storedConfig.sinkType === SinkType.Git
        ? storedConfig.sinkConfig ?? {}
        : {};

    // The node's config is replaced as a whole on save, so the task-level
    // fields this form does not render (batchMode, syncMode, entityFilter, ...)
    // are carried over from the stored config.
    const config = createNodeConfig({
      displayName: formData.displayName,
      description: formData.description,
      type: 'automatedTask',
      subType: 'sinkTask',
      config: {
        ...storedConfig,
        sinkType: SinkType.Git,
        outputFormat: storedConfig.outputFormat ?? 'yaml',
        sinkConfig: buildSinkConfig(storedGitSinkConfig, submittedData),
      },
    });

    onSave(node.id, config);
    onClose();
  };

  const handleDeleteNode = () => {
    if (onDelete) {
      onDelete(node.id);
    }
    onClose();
  };

  const isFormValid = () => {
    if (!isValidString(formData.displayName)) {
      return false;
    }

    if (!isValidString(formData.repositoryUrl)) {
      return false;
    }

    return isValidString(submittedData.token);
  };

  return (
    <>
      <div className="tw:flex-1 tw:flex tw:flex-col">
        <MetadataFormSection
          description={formData.description}
          isStartNode={false}
          name={formData.displayName}
          onDescriptionChange={(value) => updateFormData('description', value)}
          onNameChange={(value) => updateFormData('displayName', value)}
        />

        <div className="tw:mt-5">
          <Input
            isRequired
            data-testid="repository-url-input"
            isDisabled={isFormDisabled}
            label={t('label.repository-url')}
            placeholder="https://github.com/org/repo.git"
            value={formData.repositoryUrl}
            onChange={(value) => updateFormData('repositoryUrl', value)}
          />
        </div>

        <div className="tw:mt-5">
          <Input
            data-testid="branch-input"
            isDisabled={isFormDisabled}
            label={t('label.branch')}
            placeholder="main"
            value={formData.branch}
            onChange={(value) => updateFormData('branch', value)}
          />
        </div>

        <div className="tw:mt-5">
          <Input
            data-testid="base-path-input"
            isDisabled={isFormDisabled}
            label={t('label.base-path')}
            placeholder="metadata"
            value={formData.basePath}
            onChange={(value) => updateFormData('basePath', value)}
          />
        </div>

        <div className="tw:mt-5">
          <Input
            isRequired
            data-testid="token-input"
            isDisabled={isFormDisabled}
            label={t('label.access-token')}
            placeholder="ghp_xxxxxxxxxxxx"
            type="password"
            value={formData.token}
            onBlur={() => handleSecretBlur('token')}
            onChange={(value) => handleSecretChange('token', value)}
            onFocus={() => handleSecretFocus('token')}
            onKeyDown={(event) => handleSecretKeyDown('token', event.key)}
          />
        </div>

        <div className="tw:mt-5">
          <Select
            data-testid="conflict-resolution-select"
            isDisabled={isFormDisabled}
            label={t('label.conflict-resolution')}
            value={formData.conflictResolution}
            onChange={(key) =>
              updateFormData('conflictResolution', String(key ?? ''))
            }>
            {conflictResolutionOptions.map((opt) => (
              <Select.Item id={opt.value} key={opt.value} label={opt.label} />
            ))}
          </Select>
        </div>

        <div className="tw:mt-5">
          <Input
            data-testid="commit-message-input"
            isDisabled={isFormDisabled}
            label={t('label.commit-message-template')}
            placeholder="Sync {entityType}: {entityName}"
            value={formData.commitMessageTemplate}
            onChange={(value) => updateFormData('commitMessageTemplate', value)}
          />
        </div>

        <div className="tw:mt-5">
          <PasswordInput
            multiline
            data-testid="signing-private-key-input"
            hint={
              <>
                <span className="tw:block">
                  {t('message.git-sink-signing-key-hint')}
                </span>
                {isSigningKeyConfigured && (
                  <span className="tw:block">
                    {t('message.git-sink-signing-key-configured')}
                  </span>
                )}
              </>
            }
            isDisabled={isFormDisabled}
            label={t('label.signing-private-key')}
            rows={4}
            value={formData.signingPrivateKey}
            onBlur={() => handleSecretBlur('signingPrivateKey')}
            onChange={(value) => handleSecretChange('signingPrivateKey', value)}
            onFocus={() => handleSecretFocus('signingPrivateKey')}
            onKeyDown={(event) =>
              handleSecretKeyDown('signingPrivateKey', event.key)
            }
          />
        </div>

        <div className="tw:mt-5">
          <Input
            data-testid="signing-passphrase-input"
            isDisabled={isFormDisabled || !submittedData.signingPrivateKey}
            label={t('label.passphrase')}
            type="password"
            value={formData.signingPassphrase}
            onBlur={() => handleSecretBlur('signingPassphrase')}
            onChange={(value) => handleSecretChange('signingPassphrase', value)}
            onFocus={() => handleSecretFocus('signingPassphrase')}
            onKeyDown={(event) =>
              handleSecretKeyDown('signingPassphrase', event.key)
            }
          />
        </div>

        <div className="tw:mt-5">
          <Checkbox
            data-testid="allow-unsigned-fast-push-checkbox"
            hint={t('message.git-sink-unsigned-fast-push-hint')}
            isDisabled={isFormDisabled}
            isSelected={formData.allowUnsignedFastPush}
            label={t('label.allow-unsigned-fast-push')}
            onChange={handleAllowUnsignedFastPushChange}
          />
        </div>
      </div>

      <FormActionButtons
        showDelete
        isDisabled={!isFormValid()}
        onCancel={onClose}
        onDelete={handleDeleteNode}
        onSave={handleSave}
      />
    </>
  );
};
