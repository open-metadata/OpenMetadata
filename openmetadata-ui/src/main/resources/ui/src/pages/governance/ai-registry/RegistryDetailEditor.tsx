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

import { HookForm, SimpleModal } from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import {
  createContext,
  ReactNode,
  useContext,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useForm } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import RegistryAssetField from '../../../components/governance/ai-registry/RegistryAssetField';
import {
  IDENTITY_FIELDS,
  REGISTRY_CONFIGURATION,
} from '../../../components/governance/ai-registry/RegistryAssetForm.constants';
import {
  RegistryField,
  RegistryValues,
} from '../../../components/governance/ai-registry/RegistryAssetForm.types';
import {
  buildRegistryPatch,
  canEditRegistryField,
  getRegistryFormDefaults,
  registryFieldName,
  selectedDomainFqns,
} from '../../../components/governance/ai-registry/RegistryAssetForm.utils';
import RegistryPackageFields from '../../../components/governance/ai-registry/RegistryPackageFields';
import { REGISTRY_RESOURCES } from '../../../constants/aiRegistryPermissions.constants';
import {
  useEntityPermissions,
  UseEntityPermissionsResult,
} from '../../../hooks/useEntityPermissions/useEntityPermissions';
import {
  patchRegistryAsset,
  RegistryAsset,
  RegistryAssetType,
} from '../../../rest/aiRegistryAPI';
import { showErrorToast } from '../../../utils/ToastUtils';

interface Editor {
  permissions: UseEntityPermissionsResult;
  editField: (path: string) => (() => void) | undefined;
  update: (next: RegistryAsset) => Promise<void>;
  historical: boolean;
}

const Context = createContext<Editor | null>(null);

export const useRegistryEditor = () => {
  const value = useContext(Context);
  if (!value) {
    throw new Error('RegistryDetailEditor is required');
  }

  return value;
};

function FieldEditor({
  asset,
  type,
  field,
  onSave,
  onClose,
}: {
  asset: RegistryAsset;
  type: RegistryAssetType;
  field: RegistryField;
  onSave: (saved: RegistryAsset) => void;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const form = useForm<RegistryValues>({
    defaultValues: getRegistryFormDefaults(type, asset),
  });
  const pending = useRef(false);
  const [busy, setBusy] = useState(false);
  const save = form.handleSubmit(async (values) => {
    if (pending.current) {
      return;
    }
    pending.current = true;
    setBusy(true);
    try {
      const key = registryFieldName(field);
      const patch = buildRegistryPatch(type, asset, { [key]: values[key] });
      if (patch.length) {
        onSave(await patchRegistryAsset(type, asset.id, patch, asset.version));
      }
      onClose();
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      pending.current = false;
      setBusy(false);
    }
  });

  return (
    <SimpleModal
      isOpen
      isDismissable={!busy}
      isOkLoading={busy}
      okText={t('label.save')}
      title={t('label.edit-entity', { entity: t(`label.${field.label}`) })}
      onCancel={() => {
        if (!pending.current) {
          onClose();
        }
      }}
      onOk={() => void save()}>
      <HookForm form={form} onSubmit={save}>
        {field.kind === 'files' || field.kind === 'tools' ? (
          <RegistryPackageFields
            control={form.control}
            disabled={busy}
            name={field.kind}
          />
        ) : (
          <RegistryAssetField
            control={form.control}
            disabled={busy}
            domainFqns={selectedDomainFqns(form.getValues())}
            field={field}
            type={type}
          />
        )}
      </HookForm>
    </SimpleModal>
  );
}

export default function RegistryDetailEditor({
  asset,
  type,
  historical,
  children,
  onSave,
}: {
  asset: RegistryAsset;
  type: RegistryAssetType;
  historical: boolean;
  children: ReactNode;
  onSave: (saved: RegistryAsset) => void;
}) {
  const permissions = useEntityPermissions(
    REGISTRY_RESOURCES[type],
    { id: asset.id },
    { deleted: asset.deleted }
  );
  const [editing, setEditing] = useState<{
    field: RegistryField;
    asset: RegistryAsset;
  }>();
  const context = useMemo(() => {
    const editField = (path: string) => {
      const field = [...IDENTITY_FIELDS, ...REGISTRY_CONFIGURATION[type]].find(
        (item) => item.path === path
      );

      return !historical && field && canEditRegistryField(field, permissions)
        ? () => setEditing({ asset, field })
        : undefined;
    };
    const update = async (next: RegistryAsset) => {
      if (historical || asset.deleted) {
        return;
      }
      const patch = compare(asset, next);
      if (!patch.length) {
        return;
      }
      try {
        onSave(await patchRegistryAsset(type, asset.id, patch, asset.version));
      } catch (error) {
        showErrorToast(error as AxiosError);

        throw error;
      }
    };

    return { historical, permissions, editField, update };
  }, [asset, historical, permissions, type, onSave]);

  return (
    <Context.Provider value={context}>
      {children}
      {editing &&
        !historical &&
        canEditRegistryField(editing.field, permissions) && (
          <FieldEditor
            asset={editing.asset}
            field={editing.field}
            type={type}
            onClose={() => setEditing(undefined)}
            onSave={onSave}
          />
        )}
    </Context.Provider>
  );
}
