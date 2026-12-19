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
import type { BasicConfig } from '@react-awesome-query-builder/ui';
import { BasicConfig as QbBasicConfig } from '@react-awesome-query-builder/ui';
import { t } from './i18next/LocalUtil';
import { isGlossaryTermQueryField } from './queryBuilderWidgets/glossaryTermQueryField';
import GlossaryTermQueryWidget from './queryBuilderWidgets/GlossaryTermQueryWidget';
import OMBooleanWidget from './queryBuilderWidgets/OMBooleanWidget';
import OMConjs from './queryBuilderWidgets/OMConjs';
import OMDateWidget from './queryBuilderWidgets/OMDateWidget';
import OMFieldSelect from './queryBuilderWidgets/OMFieldSelect';
import OMMultiSelectWidget from './queryBuilderWidgets/OMMultiSelectWidget';
import OMNumberWidget from './queryBuilderWidgets/OMNumberWidget';
import OMSelectWidget from './queryBuilderWidgets/OMSelectWidget';
import OMTextWidget from './queryBuilderWidgets/OMTextWidget';

export const OMConfig: BasicConfig = {
  ...QbBasicConfig,
  settings: {
    ...QbBasicConfig.settings,
    // `dataTestId` precedes the spread so a caller that renders this control somewhere other than a rule row — the
    // canvas does, for a rule_group's own field — can give it a testid of its own.
    renderField: (props) => (
      <OMFieldSelect dataTestId="advanced-search-field-select" {...props} />
    ),
    // RAQB passes the same FieldProps shape (including setField) to both field and operator renderers, so the same
    // select component works for both.
    renderOperator: (props) => (
      <OMFieldSelect
        ariaLabel={t('label.operator')}
        dataTestId="advanced-search-operator-select"
        {...props}
      />
    ),
    renderConjs: (props) => <OMConjs {...props} />,
  },
  widgets: {
    ...QbBasicConfig.widgets,
    text: {
      ...QbBasicConfig.widgets.text,
      factory: (props) => <OMTextWidget {...props} />,
    },
    textarea: {
      ...QbBasicConfig.widgets.textarea,
      factory: (props) => <OMTextWidget {...props} />,
    },
    number: {
      ...QbBasicConfig.widgets.number,
      factory: (props) => <OMNumberWidget {...props} />,
    },
    select: {
      ...QbBasicConfig.widgets.select,
      // A glossary field also sets asyncFetch, so decide here, not in the widget.
      factory: (props) =>
        isGlossaryTermQueryField(props.fieldDefinition) ? (
          <GlossaryTermQueryWidget
            multiple={false}
            placeholder={props.placeholder}
            readonly={props.readonly}
            value={props.value as string | null | undefined}
            onChange={(next) => props.setValue(next as string)}
          />
        ) : (
          <OMSelectWidget {...props} />
        ),
    },
    multiselect: {
      ...QbBasicConfig.widgets.multiselect,
      factory: (props) =>
        isGlossaryTermQueryField(props.fieldDefinition) ? (
          <GlossaryTermQueryWidget
            multiple
            placeholder={props.placeholder}
            readonly={props.readonly}
            value={props.value as string[] | null | undefined}
            onChange={(next) =>
              props.setValue(
                Array.isArray(next) && next.length > 0 ? next : null
              )
            }
          />
        ) : (
          <OMMultiSelectWidget {...props} />
        ),
    },
    boolean: {
      ...QbBasicConfig.widgets.boolean,
      factory: (props) => <OMBooleanWidget {...props} />,
    },
    date: {
      ...QbBasicConfig.widgets.date,
      factory: (props) => <OMDateWidget {...props} />,
    },
    time: {
      ...QbBasicConfig.widgets.time,
      factory: (props) => <OMDateWidget {...props} />,
    },
    datetime: {
      ...QbBasicConfig.widgets.datetime,
      factory: (props) => <OMDateWidget {...props} />,
    },
  },
};
