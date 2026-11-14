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
import { File02 } from '@openmetadata/ui-core-components/icons';
import classNames from 'classnames';
import { ChangeEvent, KeyboardEvent, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';

interface BusinessProcessImportDropZoneProps {
  accept: string;
  hint: string;
  onFile: (file: File) => void;
}

/** A drop onto the zone reaches the dialog's own drop handler, which reads the file. */
const BusinessProcessImportDropZone = ({
  accept,
  hint,
  onFile,
}: BusinessProcessImportDropZoneProps) => {
  const { t } = useTranslation();
  const inputRef = useRef<HTMLInputElement>(null);
  const [isDragging, setIsDragging] = useState(false);

  const openPicker = () => inputRef.current?.click();

  const onKeyDown = (event: KeyboardEvent<HTMLDivElement>) => {
    if (event.key === 'Enter' || event.key === ' ') {
      event.preventDefault();
      openPicker();
    }
  };

  const onChange = (event: ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.item(0);
    if (file) {
      onFile(file);
    }
    event.target.value = '';
  };

  return (
    <>
      <div
        className={classNames(
          'tw:flex tw:cursor-pointer tw:flex-col tw:items-center tw:gap-2 tw:rounded-xl tw:border tw:border-dashed tw:p-5 tw:text-center',
          'tw:outline-focus-ring tw:focus-visible:outline-2 tw:focus-visible:outline-offset-2',
          'tw:hover:border-utility-brand-400 tw:hover:bg-utility-brand-50',
          isDragging
            ? 'tw:border-utility-brand-400 tw:bg-utility-brand-50'
            : 'tw:border-primary'
        )}
        data-testid="business-process-import-dropzone"
        role="button"
        tabIndex={0}
        onClick={openPicker}
        onDragLeave={(event) => {
          if (!event.currentTarget.contains(event.relatedTarget as Node)) {
            setIsDragging(false);
          }
        }}
        onDragOver={(event) => {
          event.preventDefault();
          setIsDragging(true);
        }}
        onDrop={() => setIsDragging(false)}
        onKeyDown={onKeyDown}>
        <div className="tw:flex tw:size-10 tw:items-center tw:justify-center tw:rounded-lg tw:border tw:border-secondary tw:bg-primary tw:text-secondary">
          <File02 aria-hidden="true" className="tw:size-5" />
        </div>
        <div className="tw:text-sm tw:text-tertiary">
          <span className="tw:font-semibold tw:text-brand-secondary">
            {t('label.click-to-upload')}
          </span>{' '}
          {t('label.or-drag-and-drop')}
        </div>
        <div className="tw:text-xs tw:text-quaternary">{hint}</div>
      </div>
      <input
        aria-hidden
        accept={accept}
        className="tw:sr-only"
        data-testid="business-process-import-input"
        ref={inputRef}
        tabIndex={-1}
        type="file"
        onChange={onChange}
      />
    </>
  );
};

export default BusinessProcessImportDropZone;
