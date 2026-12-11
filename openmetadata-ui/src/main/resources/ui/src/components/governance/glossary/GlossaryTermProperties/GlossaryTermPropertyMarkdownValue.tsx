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
import { Box, FormItemLabel, HintText } from '@openmetadata/ui-core-components';
import { lazy } from 'react';
import { GlossaryTermPropertyValueFieldProps } from '../../../../utils/governance/glossary/GlossaryTermProperties.types';
import withSuspenseFallback from '../../../AppRouter/withSuspenseFallback';

const RichTextEditor = withSuspenseFallback(
  lazy(() => import('../../../common/RichTextEditor/RichTextEditor'))
);

const GlossaryTermPropertyMarkdownValue = ({
  value,
  label,
  isRequired,
  error,
  errorMessage,
  testId,
  onChange,
}: GlossaryTermPropertyValueFieldProps) => (
  <Box
    aria-invalid={error ? true : undefined}
    className="tw:gap-1.5"
    data-testid={testId}
    direction="col">
    <FormItemLabel label={label} required={isRequired} />
    <RichTextEditor
      className="new-form-style"
      initialValue={value}
      onTextChange={onChange}
    />
    {errorMessage && <HintText isInvalid>{errorMessage}</HintText>}
  </Box>
);

export default GlossaryTermPropertyMarkdownValue;
