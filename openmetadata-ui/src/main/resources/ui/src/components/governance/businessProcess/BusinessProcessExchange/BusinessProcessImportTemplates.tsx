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
import classNames from 'classnames';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { ImportedProcess, resultOf } from './bpmnImport.utils';
import { BPMN_TEMPLATES } from './bpmnTemplates.constants';

interface BusinessProcessImportTemplatesProps {
  isDisabled: boolean;
  onPick: (imported: ImportedProcess) => void;
}

const BusinessProcessImportTemplates = ({
  isDisabled,
  onPick,
}: BusinessProcessImportTemplatesProps) => {
  const { t } = useTranslation();
  const { data: templates = [] } = useQuery({
    queryKey: ['businessProcessTemplates'],
    queryFn: () =>
      Promise.all(BPMN_TEMPLATES.map((template) => template.load())),
    staleTime: Infinity,
  });

  const pick = (index: number) => {
    const result = resultOf({ text: templates[index] });
    if (result.ok) {
      onPick(result.process);
    }
  };

  return (
    <div className="tw:flex tw:flex-col tw:gap-2">
      <span className="tw:text-sm tw:font-medium tw:text-secondary">
        {t('label.or-start-from-a-template')}
      </span>
      <div className="tw:grid tw:grid-cols-2 tw:gap-2">
        {BPMN_TEMPLATES.map((template, index) => (
          <button
            className={classNames(
              'tw:flex tw:cursor-pointer tw:flex-col tw:items-start tw:gap-0.5 tw:rounded-lg tw:border tw:border-secondary tw:bg-primary',
              'tw:px-3 tw:py-2.5 tw:text-left tw:outline-focus-ring tw:focus-visible:outline-2 tw:focus-visible:outline-offset-2',
              'tw:hover:border-utility-brand-300 tw:hover:bg-utility-brand-50',
              'tw:disabled:cursor-not-allowed tw:disabled:opacity-50'
            )}
            data-testid={`business-process-template-${template.key}`}
            disabled={isDisabled || !templates[index]}
            key={template.key}
            type="button"
            onClick={() => pick(index)}>
            <span className="tw:text-[13px] tw:font-semibold tw:text-primary">
              {t(template.labelKey)}
            </span>
            <span className="tw:text-xs tw:text-tertiary">
              {t(template.hintKey)}
            </span>
          </button>
        ))}
      </div>
    </div>
  );
};

export default BusinessProcessImportTemplates;
