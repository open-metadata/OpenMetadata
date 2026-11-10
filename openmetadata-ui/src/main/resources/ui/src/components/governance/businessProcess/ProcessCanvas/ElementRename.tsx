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

import { Card, Input } from '@openmetadata/ui-core-components';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';

interface ElementRenameProps {
  name: string;
  onCancel: () => void;
  onCommit: (name: string) => void;
}

const ElementRename = ({ name, onCancel, onCommit }: ElementRenameProps) => {
  const { t } = useTranslation();
  const [value, setValue] = useState(name);

  return (
    <Card
      className="tw:absolute tw:top-3 tw:left-1/2 tw:z-10 tw:w-72 tw:-translate-x-1/2 tw:p-2"
      data-testid="process-rename">
      <Input
        // eslint-disable-next-line jsx-a11y/no-autofocus -- the field opens on the user's double click
        autoFocus
        aria-label={t('label.rename')}
        inputDataTestId="process-rename-input"
        value={value}
        onBlur={() => onCommit(value)}
        onChange={setValue}
        onKeyDown={(e) => {
          if (e.key === 'Enter') {
            onCommit(value);
          } else if (e.key === 'Escape') {
            onCancel();
          }
        }}
      />
    </Card>
  );
};

export default ElementRename;
