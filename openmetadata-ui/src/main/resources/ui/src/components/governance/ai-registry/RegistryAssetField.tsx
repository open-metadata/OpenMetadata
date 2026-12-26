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
  ButtonGroup,
  ButtonGroupItem,
  Card,
  Dot,
  FieldProp,
  FieldTypes,
  FormField,
  FormItemLabel,
  getField,
  HintText,
  Tag,
  TagGroup,
  TagList,
  TextArea,
  Toggle,
} from '@openmetadata/ui-core-components';
import type { TFunction } from 'i18next';
import type { Control } from 'react-hook-form';
import { useTranslation } from 'react-i18next';
import type { RegistryAssetType } from '../../../rest/aiRegistryAPI';
import type {
  RegistryField,
  RegistryOption,
  RegistryValues,
} from './RegistryAssetForm.types';
import {
  fieldTypeConfig,
  registryChoiceLabel,
  registryFieldName,
  requiredRule,
  validateRegistryName,
} from './RegistryAssetForm.utils';
import { useRegistryReferences } from './useRegistryReferences';

const NO_DOMAINS: string[] = [];
const NO_OPTIONS: RegistryOption[] = [];

// Risk choices go from safe to severe, so each step keeps the same colour.
const SEVERITY_DOTS = [
  'tw:text-fg-success-secondary',
  'tw:text-utility-yellow-500',
  'tw:text-utility-orange-500',
  'tw:text-fg-error-secondary',
];

type Render = (
  value: unknown,
  onChange: (value: unknown) => void
) => JSX.Element;

interface Context {
  field: RegistryField;
  label: string;
  hint?: string;
  placeholder?: string;
  disabled: boolean;
  choices: RegistryOption[];
}

const renderSwitch = ({ label, hint, disabled }: Context): Render =>
  function RegistrySwitch(value, onChange) {
    return (
      <Card size="sm">
        <Card.Content>
          <Toggle
            hint={hint}
            isDisabled={disabled}
            isSelected={Boolean(value)}
            label={label}
            onChange={onChange}
          />
        </Card.Content>
      </Card>
    );
  };

const renderSegments = ({
  field,
  label,
  disabled,
  choices,
}: Context): Render => {
  const dotted = field.path.toLowerCase().includes('risk');

  return function RegistrySegments(value, onChange) {
    return (
      <ButtonGroup
        aria-label={label}
        className="tw:w-full"
        isDisabled={disabled}
        selectedKeys={value ? [(value as RegistryOption).id] : []}
        onSelectionChange={(keys) => {
          const [key] = [...keys];
          onChange(choices.find((item) => item.id === key) ?? null);
        }}>
        {choices.map((item, index) => (
          <ButtonGroupItem
            className="tw:flex-1 tw:justify-center"
            iconLeading={
              dotted ? (
                <Dot className={SEVERITY_DOTS[index]} size="sm" />
              ) : undefined
            }
            id={item.id}
            key={item.id}>
            {item.label}
          </ButtonGroupItem>
        ))}
      </ButtonGroup>
    );
  };
};

const renderChips = ({ label, disabled, choices }: Context): Render =>
  function RegistryChips(value, onChange) {
    const selected = (value as RegistryOption[] | undefined) ?? NO_OPTIONS;

    return (
      <TagGroup
        disabledKeys={disabled ? choices.map((item) => item.id) : undefined}
        label={label}
        selectedKeys={selected.map((item) => item.id)}
        selectionMode="multiple"
        size="md"
        onSelectionChange={(keys) =>
          onChange(choices.filter((item) => [...keys].includes(item.id)))
        }>
        <TagList className="tw:flex tw:flex-wrap tw:gap-2" items={choices}>
          {(item) => <Tag id={item.id}>{item.label}</Tag>}
        </TagList>
      </TagGroup>
    );
  };

const renderParagraph = ({
  field,
  label,
  hint,
  placeholder,
  disabled,
}: Context): Render =>
  function RegistryParagraph(value, onChange) {
    return (
      <TextArea
        aria-label={label}
        hint={hint}
        isDisabled={disabled}
        placeholder={placeholder}
        rows={field.code ? 5 : 3}
        textAreaClassName={field.code ? 'tw:font-mono' : undefined}
        value={typeof value === 'string' ? value : ''}
        onChange={onChange}
      />
    );
  };

const fieldTexts = (
  t: TFunction,
  field: RegistryField,
  isName: boolean,
  idHint?: string
) => ({
  hint: isName
    ? idHint && t('label.id-value', { id: idHint })
    : field.hint && t(field.hint),
  placeholder:
    field.placeholder && t(field.placeholder, { example: '{{customer_name}}' }),
});

// Fields drawn with their own control instead of a form-field type.
const customRender = (context: Context) => {
  const { kind, segments } = context.field;
  if (kind === 'boolean') {
    return renderSwitch(context);
  }
  if (kind === 'choice' && segments) {
    return renderSegments(context);
  }
  if (kind === 'flags' || kind === 'choices') {
    return renderChips(context);
  }

  return kind === 'paragraph' ? renderParagraph(context) : undefined;
};

export default function RegistryAssetField({
  control,
  field,
  type,
  domainFqns = NO_DOMAINS,
  disabled = false,
  idHint,
  onChoiceChange,
}: {
  /** Passed in: HookForm's provider belongs to the core package's react-hook-form copy. */
  control: Control<RegistryValues>;
  field: RegistryField;
  type: RegistryAssetType;
  /** Domains the asset is in, or will be saved with. */
  domainFqns?: string[];
  disabled?: boolean;
  /** Shown under the name: the ID it is saved under. */
  idHint?: string;
  onChoiceChange?: (key: string) => void;
}) {
  const { t } = useTranslation();
  const references = useRegistryReferences(field, type, domainFqns, disabled);
  const name = registryFieldName(field);
  const label = t(`label.${field.label}`);
  const requiredMessage = t('label.field-required', { field: label });
  const choices = (field.choices ?? []).map((id) => ({
    id,
    label: registryChoiceLabel(field, id),
  }));
  const isName = field.path === 'displayName' && idHint !== undefined;
  const { hint, placeholder } = fieldTexts(t, field, isName, idHint);
  const requiredRules = requiredRule(field, requiredMessage);
  const render = customRender({
    field,
    label,
    hint,
    placeholder,
    disabled,
    choices,
  });

  if (render) {
    return (
      <FormField control={control} name={name} rules={requiredRules}>
        {({ field: input, fieldState }) => (
          <Box className="tw:gap-1.5" direction="col">
            {field.kind !== 'boolean' && (
              <FormItemLabel label={label} required={field.required} />
            )}
            {render(input.value, input.onChange)}
            {fieldState.error && (
              <HintText isInvalid>{fieldState.error.message}</HintText>
            )}
          </Box>
        )}
      </FormField>
    );
  }

  const typed = fieldTypeConfig({
    field,
    label,
    choices,
    disabled,
    placeholder,
    references,
    onChoiceChange,
  });
  const config: FieldProp = {
    name,
    id: `registry-${name}`,
    type: FieldTypes.TEXT,
    label,
    required: field.required,
    placeholder,
    props: { isDisabled: disabled },
    ...typed,
    rules: {
      ...requiredRules,
      ...typed.rules,
      ...(isName && {
        validate: (value: unknown) => validateRegistryName(value) ?? true,
      }),
    },
  };

  return hint ? (
    <Box className="tw:gap-1.5" direction="col">
      {getField(config)}
      <HintText className={isName ? 'tw:font-mono' : undefined}>
        {hint}
      </HintText>
    </Box>
  ) : (
    getField(config)
  );
}
