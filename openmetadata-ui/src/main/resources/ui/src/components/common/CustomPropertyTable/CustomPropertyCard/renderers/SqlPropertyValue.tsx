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
import { lazy } from 'react';
import { CSMode } from '../../../../../enums/codemirror.enum';
import withSuspenseFallback from '../../../../AppRouter/withSuspenseFallback';
import {
  CustomPropertyRenderer,
  PropertyViewProps,
} from '../CustomPropertyCard.interface';

const SchemaEditor = withSuspenseFallback(
  lazy(() => import('../../../../Database/SchemaEditor/SchemaEditor'))
);

// The editor's keymaps import @codemirror/* directly; loading it lazily keeps CodeMirror out of
// every entity page header, which renders these renderers.
const SqlPropertyEdit = withSuspenseFallback(
  lazy(() => import('./SqlPropertyEdit'))
);

const SQL_MODE = { name: CSMode.SQL };
const READ_ONLY_OPTIONS = { readOnly: true };

const SqlPropertyView = ({ value }: PropertyViewProps) => (
  <div
    className="tw:max-h-60 tw:overflow-auto tw:rounded-lg tw:border tw:border-secondary tw:bg-secondary"
    data-testid="sql-query-value">
    <SchemaEditor
      className="custom-query-editor custom-code-mirror-theme"
      mode={SQL_MODE}
      options={READ_ONLY_OPTIONS}
      showCopyButton={false}
      value={String(value)}
    />
  </div>
);

export const sqlPropertyRenderer: CustomPropertyRenderer = {
  View: SqlPropertyView,
  Edit: SqlPropertyEdit,
  getEmptyHint: (_property, t) =>
    t('message.example-value', {
      value: 'SELECT * FROM orders WHERE order_date >= CURRENT_DATE - 7',
    }),
};
