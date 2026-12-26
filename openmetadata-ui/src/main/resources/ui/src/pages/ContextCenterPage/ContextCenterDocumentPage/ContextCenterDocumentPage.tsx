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
  Alert,
  Box,
  Card,
  PageLayout,
  Tabs,
} from '@openmetadata/ui-core-components';
import { FC, useCallback, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useParams } from 'react-router-dom';
import PermissionPlaceholder from '../../../components/common/EmptyPlaceholder/PermissionPlaceholder';
import SomethingWentWrongPlaceholder from '../../../components/common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import DocumentTitle from '../../../components/common/DocumentTitle/DocumentTitle';
import Loader from '../../../components/common/Loader/Loader';
import { useContextCenterPageLayout } from '../../../components/ContextCenter/ContextCenterLayout/useContextCenterPageLayout';
import DocumentGovernanceCard from '../../../components/ContextCenter/DocumentsView/DocumentGovernanceCard';
import ExtractedMemoriesCard from '../../../components/ContextCenter/ExtractedMemoriesCard/ExtractedMemoriesCard.component';
import DocumentAgentText from '../../../components/discovery/context-center/DocumentPage/DocumentAgentText';
import DocumentPageHeader from '../../../components/discovery/context-center/DocumentPage/DocumentPageHeader';
import DocumentPreview from '../../../components/discovery/context-center/DocumentPage/DocumentPreview';
import {
  DocumentPageState,
  getDocumentPageState,
} from '../../../components/discovery/context-center/DocumentPage/documentPage.utils';
import { useDocument } from '../../../components/discovery/context-center/DocumentPage/useDocumentPage';
import { CONTEXT_FILE_ENTITY_TYPE } from '../../../constants/ContextCenter.constants';
import { ContextMemory } from '../../../generated/entity/context/contextMemory';
import { ContextFile } from '../../../generated/entity/data/contextFile';
import { getEntityName } from '../../../utils/EntityNameUtils';

enum DocumentTab {
  Preview = 'preview',
  AgentText = 'agent-text',
}

const NO_MEMORIES_MESSAGE_KEYS: Partial<Record<DocumentPageState, string>> = {
  [DocumentPageState.Processed]: 'message.document-has-no-memories',
  [DocumentPageState.NotProcessed]: 'message.document-memories-not-processed',
};

const DocumentStateNote: FC<{ file: ContextFile }> = ({ file }) => {
  const { t } = useTranslation();
  const state = getDocumentPageState(file);

  return (
    <>
      {state === DocumentPageState.Processing ? (
        <Alert data-testid="document-processing-note" variant="gray">
          {t('message.document-text-processing')}
        </Alert>
      ) : null}
      {state === DocumentPageState.Failed ? (
        <Alert
          data-testid="document-failed-note"
          title={t('message.document-processing-failed')}
          variant="error">
          {file.processingError ?? t('message.document-text-failed')}
        </Alert>
      ) : null}
    </>
  );
};

const DocumentContent: FC<{
  file: ContextFile;
  onFileRefreshed: (file: ContextFile) => void;
  onFileUpdated: (file: ContextFile) => void;
}> = ({ file, onFileRefreshed, onFileUpdated }) => {
  const { t } = useTranslation();
  const pageLayoutClassNames = useContextCenterPageLayout();
  const contentRef = useRef<HTMLDivElement>(null);
  const [activeTab, setActiveTab] = useState(DocumentTab.Preview);
  const [selectedMemory, setSelectedMemory] = useState<ContextMemory>();
  const state = getDocumentPageState(file);
  const emptyMessageKey = NO_MEMORIES_MESSAGE_KEYS[state];

  const handleSelectMemory = useCallback((memory: ContextMemory) => {
    setSelectedMemory(memory);
    setActiveTab(DocumentTab.AgentText);
  }, []);

  return (
    <PageLayout className={pageLayoutClassNames.root}>
      <PageLayout.Header className={pageLayoutClassNames.header}>
        <DocumentPageHeader
          file={file}
          onFileRefreshed={onFileRefreshed}
          onFullScreen={() => void contentRef.current?.requestFullscreen()}
        />
      </PageLayout.Header>
      <PageLayout.Content
        className={`tw:flex tw:min-h-0 tw:flex-col tw:gap-4 ${pageLayoutClassNames.content}`}>
        <DocumentStateNote file={file} />
        <Box
          className="tw:min-h-0 tw:flex-1 tw:max-lg:flex-col"
          data-testid="document-page-body"
          gap={4}>
          <Card
            className="tw:flex tw:min-h-0 tw:min-w-0 tw:flex-1 tw:flex-col"
            ref={contentRef}>
            <Tabs
              className="tw:min-h-0 tw:flex-1"
              selectedKey={activeTab}
              onSelectionChange={(key) => setActiveTab(key as DocumentTab)}>
              <Tabs.List size="sm" type="underline" variant="card">
                <Tabs.Item id={DocumentTab.Preview}>
                  {t('label.preview')}
                </Tabs.Item>
                <Tabs.Item id={DocumentTab.AgentText}>
                  {t('label.text-agents-read')}
                </Tabs.Item>
              </Tabs.List>
              <Tabs.Panel
                className="tw:min-h-0 tw:flex-1 tw:overflow-hidden"
                id={DocumentTab.Preview}>
                <DocumentPreview file={file} />
              </Tabs.Panel>
              <Tabs.Panel
                className="tw:min-h-0 tw:flex-1 tw:overflow-hidden"
                id={DocumentTab.AgentText}>
                <DocumentAgentText
                  file={file}
                  selectedMemory={selectedMemory}
                />
              </Tabs.Panel>
            </Tabs>
          </Card>
          <Box
            className="tw:w-full tw:shrink-0 tw:overflow-y-auto tw:lg:w-90"
            direction="col"
            gap={4}>
            <ExtractedMemoriesCard
              canForget
              // A finished run brings new memories, so the list is read again with it.
              emptyMessage={emptyMessageKey && t(emptyMessageKey)}
              key={state}
              selectedMemoryId={selectedMemory?.id}
              sourceId={file.id}
              sourceOwners={file.owners}
              sourceType={CONTEXT_FILE_ENTITY_TYPE}
              onSelectMemory={handleSelectMemory}
            />
            <DocumentGovernanceCard
              file={file}
              onFileRefreshed={onFileRefreshed}
              onFileUpdated={onFileUpdated}
            />
          </Box>
        </Box>
      </PageLayout.Content>
    </PageLayout>
  );
};

/** A document's own page: its preview, the text agents read from it, and its memories. */
const ContextCenterDocumentPage: FC = () => {
  const { t } = useTranslation();
  const { id = '' } = useParams<{ id: string }>();
  const { file, isLoading, retry, setFile, setStoredFile } = useDocument(id);

  if (isLoading) {
    return <Loader />;
  }

  if (retry) {
    return (
      <div className="tw:relative tw:h-full">
        <SomethingWentWrongPlaceholder onReload={retry} />
      </div>
    );
  }

  // The same words for a missing and a refused file, so a link never tells which it is.
  if (!file) {
    return (
      <div className="tw:relative tw:h-full" data-testid="document-unavailable">
        <PermissionPlaceholder title={t('message.document-unavailable')} />
      </div>
    );
  }

  return (
    <Box
      className="tw:h-full tw:w-full"
      data-testid="context-center-document-page"
      direction="col">
      <DocumentTitle title={getEntityName(file)} />
      <DocumentContent
        file={file}
        key={file.id}
        onFileRefreshed={setFile}
        onFileUpdated={setStoredFile}
      />
    </Box>
  );
};

export default ContextCenterDocumentPage;
