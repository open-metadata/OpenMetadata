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
import {
  Box,
  Button,
  ButtonUtility,
  Dropdown,
  Input,
  SimpleModal,
  Typography,
} from '@openmetadata/ui-core-components';
import { Trash01 } from '@openmetadata/ui-core-components/icons';
import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { LineageQuery } from '../../../generated/api/lineage/lineageQuery';
import type { SavedLineageAnalysis } from '../../../generated/api/lineage/savedLineageAnalysis';
import { queryClient } from '../../../queryClient';
import {
  deleteSavedLineageAnalysis,
  saveLineageAnalysis,
} from '../../../rest/lineageAPI';
import {
  SAVED_LINEAGE_ANALYSES_QUERY_KEY,
  savedLineageAnalysesQuery,
} from '../../../rest/queries/lineageQuery';
import { formatDateTime } from '../../../utils/date-time/DateTimeUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import type { AxiosError } from 'axios';

interface SavedAnalysesProps {
  query: LineageQuery;
  onOpen: (analysis: SavedLineageAnalysis) => void;
}

const refresh = () =>
  queryClient.invalidateQueries({ queryKey: SAVED_LINEAGE_ANALYSES_QUERY_KEY });

/** The person's own analyses: save this one, or open one and see what has changed since. */
const SavedAnalyses = ({ query, onOpen }: SavedAnalysesProps) => {
  const { t } = useTranslation();
  const [isListOpen, setIsListOpen] = useState(false);
  const [name, setName] = useState<string>();
  const [isSaving, setIsSaving] = useState(false);
  const { data: analyses = [] } = useQuery({
    ...savedLineageAnalysesQuery(),
    enabled: isListOpen,
  });
  const change = async (request: Promise<unknown>) => {
    try {
      await request;
      await refresh();
    } catch (error) {
      showErrorToast(error as AxiosError);
    }
  };
  const save = async () => {
    setIsSaving(true);
    await change(saveLineageAnalysis({ name: name?.trim() ?? '', query }));
    setIsSaving(false);
    setName(undefined);
  };

  return (
    <>
      <Dropdown.Root isOpen={isListOpen} onOpenChange={setIsListOpen}>
        <Button color="secondary" data-testid="saved-analyses" size="sm">
          {t('label.saved')}
        </Button>
        <Dropdown.Popover className="tw:w-80 tw:p-3">
          <Box direction="col" gap={2}>
            <Button
              color="secondary"
              data-testid="save-analysis"
              size="sm"
              onClick={() => {
                setIsListOpen(false);
                setName('');
              }}>
              {t('label.save-entity', { entity: t('label.impact-analysis') })}
            </Button>
            {analyses.length === 0 ? (
              <Typography className="tw:text-tertiary" size="text-sm">
                {t('message.no-data-available')}
              </Typography>
            ) : null}
            {analyses.map((analysis) => (
              <Box align="center" direction="row" gap={2} key={analysis.id}>
                <Button
                  className="tw:min-w-0 tw:flex-1 tw:justify-start tw:*:data-text:min-w-0 tw:*:data-text:truncate"
                  color="tertiary"
                  data-testid={`open-analysis-${analysis.name}`}
                  size="sm"
                  title={`${analysis.name} · ${formatDateTime(
                    analysis.seenAt
                  )}`}
                  onClick={() => {
                    setIsListOpen(false);
                    onOpen(analysis);
                  }}>
                  {analysis.name}
                </Button>
                <ButtonUtility
                  color="tertiary"
                  data-testid={`delete-analysis-${analysis.name}`}
                  icon={Trash01}
                  size="sm"
                  tooltip={t('label.delete')}
                  onClick={() =>
                    void change(deleteSavedLineageAnalysis(analysis.id))
                  }
                />
              </Box>
            ))}
          </Box>
        </Dropdown.Popover>
      </Dropdown.Root>
      <SimpleModal
        data-testid="save-analysis-dialog"
        isOkDisabled={!name?.trim()}
        isOkLoading={isSaving}
        isOpen={name !== undefined}
        okText={t('label.save')}
        title={t('label.save-entity', { entity: t('label.impact-analysis') })}
        width={440}
        onCancel={() => setName(undefined)}
        onOk={() => void save()}>
        <Input
          data-testid="analysis-name"
          label={t('label.name')}
          value={name ?? ''}
          onChange={(value) => setName(value)}
        />
      </SimpleModal>
    </>
  );
};

export default SavedAnalyses;
