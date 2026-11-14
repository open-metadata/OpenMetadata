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

import { CSSProperties, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';

const FIELD = [
  'tw:box-border tw:w-full tw:rounded-lg tw:border tw:border-solid tw:border-utility-brand-300 tw:bg-primary',
  'tw:px-2.5 tw:py-1.5 tw:text-center tw:text-[13px]/5 tw:font-medium tw:text-primary',
  'tw:outline-4 tw:outline-utility-brand-100',
].join(' ');

interface ElementRenameProps {
  name: string;
  /** where the field sits, as pixels from the top left of the canvas */
  style: CSSProperties;
  /** classes that shift the field around the point given by `style` */
  className?: string;
  onCancel: () => void;
  onCommit: (name: string) => void;
  /** the field closed and focus went nowhere else, so it goes back to the renamed element */
  onFocusReturn: () => void;
}

/** The field opened by a double click or Enter; it ends once, by Enter or blur committing, or Escape cancelling. */
const ElementRename = ({
  name,
  style,
  className = '',
  onCancel,
  onCommit,
  onFocusReturn,
}: ElementRenameProps) => {
  const { t } = useTranslation();
  const [value, setValue] = useState(name);
  const isDone = useRef(false);

  const finish = (end: () => void, isFocusLeft: boolean) => {
    if (!isDone.current) {
      isDone.current = true;
      end();
      if (isFocusLeft) {
        onFocusReturn();
      }
    }
  };

  return (
    <div
      className={`tw:absolute tw:z-20 ${className}`}
      data-testid="process-rename"
      style={style}>
      <input
        // eslint-disable-next-line jsx-a11y/no-autofocus -- the field opens on the user's double click or Enter
        autoFocus
        aria-label={t('label.rename')}
        autoComplete="off"
        className={FIELD}
        data-testid="process-rename-input"
        value={value}
        onBlur={(e) => finish(() => onCommit(value), !e.relatedTarget)}
        onChange={(e) => setValue(e.target.value)}
        onFocus={(e) => e.target.select()}
        onKeyDown={(e) => {
          if (e.key === 'Enter') {
            finish(() => onCommit(value), true);
          } else if (e.key === 'Escape') {
            finish(onCancel, true);
          }
        }}
      />
    </div>
  );
};

export default ElementRename;
