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

import { Box, Button } from '@openmetadata/ui-core-components';
import Form, { getDefaultRegistry, IChangeEvent } from '@rjsf/core';
import { FieldProps } from '@rjsf/utils';
import validator from '@rjsf/validator-ajv8';
import { noop } from 'lodash';
import { FormEvent, forwardRef, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { transformErrors } from '../../../utils/formPureUtils';
import {
  formatFormDataForRender,
  restoreClearedFields,
} from '../../../utils/JSONSchemaFormUtils';
import CoreArrayField from './fields/CoreArrayField';
import CoreBooleanField from './fields/CoreBooleanField';
import CoreEnumMultiSelectField from './fields/CoreEnumMultiSelectField';
import CoreOneOfField from './fields/CoreOneOfField';
import LayoutGridField from './fields/LayoutGridField';
import { FormBuilderV1Props } from './FormBuilderV1.interface';
import {
  CoreArrayFieldItemTemplate,
  CoreArrayFieldTemplate,
} from './templates/CoreArrayFieldTemplate';
import { hasObjectItems } from './templates/CoreArrayFieldTemplate.utils';
import { CoreFieldErrorTemplate } from './templates/CoreFieldErrorTemplate';
import {
  CoreFieldTemplate,
  FieldDocsContext,
} from './templates/CoreFieldTemplate';
import { CoreObjectFieldTemplate } from './templates/CoreObjectFieldTemplate';
import { CoreWrapIfAdditionalTemplate } from './templates/CoreWrapIfAdditionalTemplate';
import CoreCheckboxWidget from './widgets/CoreCheckboxWidget';
import CoreDateWidget from './widgets/CoreDateWidget';
import CoreInputWidget from './widgets/CoreInputWidget';
import CorePasswordWidget from './widgets/CorePasswordWidget';
import CoreRadioWidget from './widgets/CoreRadioWidget';
import CoreSelectWidget from './widgets/CoreSelectWidget';
import CoreTextAreaWidget from './widgets/CoreTextAreaWidget';
const RjsfArrayField = getDefaultRegistry().fields.ArrayField;

// CoreArrayField edits a list of strings as chips. A list of objects (such as
// a connection's mapping rules) needs RJSF's own field, which renders a form
// per item; as chips, each object would be rendered as a React child and crash.
// CoreArrayFieldTemplate titles each item itself, so the item's own object
// title and description are blanked rather than repeated on every item.
const withUntitledItems = (uiSchema: FieldProps['uiSchema']) => ({
  ...uiSchema,
  items: { 'ui:title': '', 'ui:description': '', ...uiSchema?.items },
});

const ArrayField = (props: FieldProps) => {
  if (props.schema.uiFieldType === 'treeSelect') {
    return <CoreEnumMultiSelectField {...props} />;
  }

  if (!hasObjectItems(props.schema, props.registry)) {
    return <CoreArrayField {...props} />;
  }
  // Only CoreArrayFieldTemplate draws the numbered item headings; a form that
  // brings its own array template keeps each item's own title.
  const ownsItemTitles =
    props.registry.templates.ArrayFieldTemplate === CoreArrayFieldTemplate;

  return (
    <RjsfArrayField
      {...props}
      uiSchema={
        ownsItemTitles ? withUntitledItems(props.uiSchema) : props.uiSchema
      }
    />
  );
};

const defaultFields = {
  AnyOfField: CoreOneOfField,
  ArrayField,
  BooleanField: CoreBooleanField,
  OneOfField: CoreOneOfField,
  LayoutGridField,
};

const defaultWidgets = {
  CheckboxWidget: CoreCheckboxWidget,
  DateWidget: CoreDateWidget,
  EmailWidget: CoreInputWidget,
  PasswordWidget: CorePasswordWidget,
  RadioWidget: CoreRadioWidget,
  SelectWidget: CoreSelectWidget,
  TextWidget: CoreInputWidget,
  TextareaWidget: CoreTextAreaWidget,
  URLWidget: CoreInputWidget,
  UpDownWidget: CoreInputWidget,
};

const FormBuilderV1 = forwardRef<Form, FormBuilderV1Props>(
  (
    {
      formData,
      schema,
      okText,
      cancelText,
      isLoading,
      isSubmitDisabled = false,
      hideCancelButton = false,
      hideFooter = false,
      status = 'initial',
      onCancel,
      onSubmit,
      uiSchema,
      fieldDocs,
      children,
      ...props
    },
    ref
  ) => {
    const { t } = useTranslation();

    const [localFormData, setLocalFormData] = useState(
      formatFormDataForRender((formData ?? {}) as Record<string, unknown>)
    );

    useEffect(() => {
      setLocalFormData(
        formatFormDataForRender((formData ?? {}) as Record<string, unknown>)
      );
    }, [formData]);

    const handleCancel = () => {
      setLocalFormData(
        formatFormDataForRender((formData ?? {}) as Record<string, unknown>)
      );
      onCancel?.();
    };

    const handleFormChange = (e: IChangeEvent) => {
      setLocalFormData(e.formData ?? {});
      props.onChange?.(e);
    };

    // RJSF 6 leaves a cleared field out of the submitted data; keep it, as RJSF 5
    // did, so callers can tell a cleared field from one the form never had.
    const handleSubmit = (e: IChangeEvent, event: FormEvent<HTMLFormElement>) =>
      onSubmit?.(
        { ...e, formData: restoreClearedFields(e.formData, localFormData) },
        event
      );

    const isSubmitting = status === 'waiting';

    const mergedFields = useMemo(
      () => ({
        ...defaultFields,
        ...(props.fields ?? {}),
      }),
      [props.fields]
    );

    const mergedWidgets = useMemo(
      () => ({
        ...defaultWidgets,
        ...(props.widgets ?? {}),
      }),
      [props.widgets]
    );

    const mergedTemplates = useMemo(
      () => ({
        ArrayFieldTemplate: CoreArrayFieldTemplate,
        ArrayFieldItemTemplate: CoreArrayFieldItemTemplate,
        FieldTemplate: CoreFieldTemplate,
        ObjectFieldTemplate: CoreObjectFieldTemplate,
        FieldErrorTemplate: CoreFieldErrorTemplate,
        WrapIfAdditionalTemplate: CoreWrapIfAdditionalTemplate,
        ...(props.templates ?? {}),
      }),
      [props.templates]
    );

    // Custom fields (toggles, tag arrays) report focus through
    // formContext.handleFocus, so a form-level onFocus has to reach them too.
    const { onFocus, formContext: consumerFormContext } = props;
    const formContext = useMemo(
      () => ({
        handleFocus: onFocus
          ? (id: string) => onFocus(id, undefined)
          : undefined,
        ...consumerFormContext,
      }),
      [consumerFormContext, onFocus]
    );

    return (
      <FieldDocsContext.Provider value={fieldDocs}>
        <Form
          // Without onError rjsf console.errors every failed validation; the
          // errors already render inline under each field. A caller's own
          // onError, spread below, replaces it.
          onError={noop}
          {...props}
          focusOnFirstError
          noHtml5Validate
          omitExtraData
          className="rjsf no-header"
          fields={mergedFields}
          formContext={formContext}
          formData={localFormData}
          idSeparator="/"
          ref={ref}
          schema={schema}
          showErrorList={false}
          templates={mergedTemplates}
          transformErrors={transformErrors}
          uiSchema={uiSchema}
          validator={props.validator ?? validator}
          widgets={mergedWidgets}
          onChange={handleFormChange}
          onSubmit={handleSubmit}>
          {children}
          {/* When hideFooter is true, the parent card renders the footer to span full width
           * and keep the card's bottom border-radius visible during scroll. */}
          {!hideFooter && (
            <Box
              className="tw:sticky tw:bottom-0 tw:z-10 tw:mt-4 tw:border-t tw:border-secondary tw:bg-surface tw:pt-4 tw:pb-1"
              direction="row"
              gap={2}
              justify="end">
              {!hideCancelButton && (
                <Button
                  color="secondary"
                  size="sm"
                  type="button"
                  onClick={handleCancel}>
                  {cancelText ?? t('label.cancel')}
                </Button>
              )}
              <Button
                color="primary"
                data-testid="submit-btn"
                isDisabled={isSubmitting || isLoading || isSubmitDisabled}
                size="sm"
                type="submit">
                {isSubmitting
                  ? t('label.submitting')
                  : okText ?? t('label.submit')}
              </Button>
            </Box>
          )}
        </Form>
      </FieldDocsContext.Provider>
    );
  }
);

FormBuilderV1.displayName = 'FormBuilderV1';

export default FormBuilderV1;
