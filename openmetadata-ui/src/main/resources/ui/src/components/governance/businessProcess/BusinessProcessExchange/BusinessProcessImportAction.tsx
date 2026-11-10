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
import { BusinessProcessLinks } from '../../../../generated/api/data/businessProcessLinks';
import { ImportedProcess } from './bpmnImport.utils';
import {
  linkImportedAssets,
  withProcessIdentity,
} from './businessProcessCreate.utils';
import BusinessProcessImportDialog from './BusinessProcessImportDialog';

interface BusinessProcessImportActionProps {
  isOpen: boolean;
  /** a file dropped on the canvas or picked on the empty state, read when the dialog opens */
  droppedFile?: File;
  businessProcessId: string;
  /** the entity name, which stays the process id so the imported diagram keeps this identity */
  processId: string;
  displayName: string;
  /** puts the imported document on the canvas as one undoable step; resolves true once the draft holds it */
  replaceXml: (xml: string) => Promise<boolean>;
  /** called with the draft's links after each request that added imported links */
  onLinked: (links: BusinessProcessLinks) => void;
  onOpenChange: (isOpen: boolean) => void;
}

const BusinessProcessImportAction = ({
  isOpen,
  droppedFile,
  businessProcessId,
  processId,
  displayName,
  replaceXml,
  onLinked,
  onOpenChange,
}: BusinessProcessImportActionProps) => {
  const { t } = useTranslation();

  const handleImport = async (imported: ImportedProcess) => {
    const isSaved = await replaceXml(
      withProcessIdentity(imported.xml, { id: processId, name: displayName })
    );
    if (!isSaved || imported.assets.length === 0) {
      return undefined;
    }
    const outcome = await linkImportedAssets(
      businessProcessId,
      imported.assets,
      onLinked
    );

    return outcome.unresolved.length + outcome.refused.length > 0
      ? outcome
      : undefined;
  };

  return (
    <>
      <Button
        color="secondary"
        data-testid="business-process-import"
        iconLeading={Upload01}
        size="sm"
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
