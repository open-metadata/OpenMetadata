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
import { Button } from '@openmetadata/ui-core-components';
import { Upload01 } from '@openmetadata/ui-core-components/icons';
import { useTranslation } from 'react-i18next';
import { ElementLink } from '../../../../generated/api/data/businessProcessLinks';
import type { ReplaceOutcome } from '../ProcessDesigner/ProcessDesigner';
import { ImportedProcess } from './bpmnImport.utils';
import {
  hasImportIssues,
  refusedAssets,
  resolveImportedAssets,
  withProcessIdentity,
} from './businessProcessCreate.utils';
import BusinessProcessImportDialog, {
  NOT_IMPORTED,
} from './BusinessProcessImportDialog';

interface BusinessProcessImportActionProps {
  isOpen: boolean;
  /** a file dropped on the canvas or picked on the empty state, read when the dialog opens */
  droppedFile?: File;
  /** the entity name, which stays the process id so the imported diagram keeps this identity */
  processId: string;
  displayName: string;
  /** puts the imported document and its links in place of the diagram's as one undoable step */
  replaceXml: (xml: string, links: ElementLink[]) => Promise<ReplaceOutcome>;
  onOpenChange: (isOpen: boolean) => void;
}

const BusinessProcessImportAction = ({
  isOpen,
  droppedFile,
  processId,
  displayName,
  replaceXml,
  onOpenChange,
}: BusinessProcessImportActionProps) => {
  const { t } = useTranslation();

  const handleImport = async (imported: ImportedProcess) => {
    const { found, unresolved } = await resolveImportedAssets(imported.assets);
    const { isSaved, refused } = await replaceXml(
      withProcessIdentity(imported.xml, { id: processId, name: displayName }),
      found.map(({ link }) => link)
    );
    const report = { unresolved, refused: refusedAssets(found, refused) };
    if (!isSaved) {
      return NOT_IMPORTED;
    }

    return hasImportIssues(report) ? report : undefined;
  };

  return (
    <>
      <Button
        color="secondary"
        data-testid="business-process-import"
        iconLeading={Upload01}
        size="md"
        onPress={() => onOpenChange(true)}>
        {t('label.import')}
      </Button>
      {isOpen && (
        <BusinessProcessImportDialog
          initialFile={droppedFile}
          mode="replace"
          onClose={() => onOpenChange(false)}
          onDone={() => onOpenChange(false)}
          onImport={handleImport}
        />
      )}
    </>
  );
};

export default BusinessProcessImportAction;
