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

import { Input, Select, TextArea } from '@openmetadata/ui-core-components';
import { ComponentProps, ReactNode } from 'react';
import { NO_DATA_PLACEHOLDER } from '../../../../constants/constants';

interface ReadOnlyValueProps {
  label?: string;
  value?: string;
  hint?: ReactNode;
  isMono?: boolean;
  testId?: string;
}

/**
 * A viewer's field: plain text in the core label and hint styles, so it can be
 * selected and copied, which a disabled input cannot.
 */
export const ReadOnlyValue = ({
  label,
  value,
  hint,
  isMono,
  testId,
}: ReadOnlyValueProps) => (
  <dl className="tw:m-0 tw:flex tw:min-w-0 tw:flex-col tw:gap-1.5">
    <dt className="tw:text-sm tw:font-medium tw:text-secondary">{label}</dt>
    <dd
      className={`tw:m-0 tw:text-sm tw:break-words tw:whitespace-pre-wrap tw:text-primary ${
        isMono ? 'tw:font-mono' : ''
      }`}
      data-testid={testId}>
      {value || NO_DATA_PLACEHOLDER}
    </dd>
    {hint && <dd className="tw:m-0 tw:text-sm tw:text-tertiary">{hint}</dd>}
  </dl>
);

const isMonoClass = (className?: unknown) =>
  typeof className === 'string' && className.includes('font-mono');

type InputFieldProps = ComponentProps<typeof Input> & { canEdit: boolean };

export const InputField = ({ canEdit, ...props }: InputFieldProps) =>
  canEdit ? (
    <Input autoComplete="off" {...props} />
  ) : (
    <ReadOnlyValue
      hint={props.hint}
      isMono={isMonoClass(props.inputClassName)}
      label={props.label}
      testId={props.inputDataTestId}
      value={props.value}
    />
  );

type TextAreaFieldProps = ComponentProps<typeof TextArea> & {
  canEdit: boolean;
};

export const TextAreaField = ({ canEdit, ...props }: TextAreaFieldProps) =>
  canEdit ? (
    <TextArea {...props} />
  ) : (
    <ReadOnlyValue
      isMono={isMonoClass(props.textAreaClassName)}
      label={props.label}
      testId={(props as { 'data-testid'?: string })['data-testid']}
      value={props.value}
    />
  );

type SelectFieldProps = ComponentProps<typeof Select> & { canEdit: boolean };

export const SelectField = ({ canEdit, ...props }: SelectFieldProps) =>
  canEdit ? (
    <Select {...props} />
  ) : (
    <ReadOnlyValue
      hint={props.hint}
      label={props.label}
      testId={(props as { 'data-testid'?: string })['data-testid']}
      value={props.items?.find(({ id }) => id === props.selectedKey)?.label}
    />
  );
