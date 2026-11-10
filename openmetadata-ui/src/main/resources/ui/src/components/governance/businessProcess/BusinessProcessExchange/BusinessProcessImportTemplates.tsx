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
import { Box, Button, Typography } from '@openmetadata/ui-core-components';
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
    <Box direction="col" gap={2}>
      <Typography color="secondary" size="text-xs" weight="medium">
        {t('label.or-start-from-a-template')}
      </Typography>
      <div className="tw:grid tw:grid-cols-2 tw:gap-2">
        {BPMN_TEMPLATES.map((template, index) => (
          <Button
            className="tw:justify-start"
            color="secondary"
            data-testid={`business-process-template-${template.key}`}
            isDisabled={isDisabled || !templates[index]}
            key={template.key}
            size="sm"
            onPress={() => pick(index)}>
            <span className="tw:flex tw:flex-col tw:items-start">
              <span>{t(template.labelKey)}</span>
              <span className="tw:text-xs tw:font-normal tw:text-tertiary">
                {t(template.hintKey)}
              </span>
            </span>
          </Button>
        ))}
      </div>
    </Box>
  );
};

export default BusinessProcessImportTemplates;
