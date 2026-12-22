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

import { Tooltip } from '@openmetadata/ui-core-components';
import { act, fireEvent, screen, waitFor } from '@testing-library/react';
import { AxiosError, AxiosResponse } from 'axios';
import { Reason } from '../../../generated/api/context/extractionAvailability';
import {
  ContextFile,
  ProcessingStatus,
} from '../../../generated/entity/data/contextFile';
import { User } from '../../../generated/entity/teams/user';
import { TagLabel, TagSource } from '../../../generated/type/tagLabel';
import { useApplicationStore } from '../../../hooks/useApplicationStore';
import { useEntityPermissions } from '../../../hooks/useEntityPermissions/useEntityPermissions';
import {
  addContextFileRelatedEntities,
  extractFileMemories,
  getContextFileById,
  removeContextFileRelatedEntities,
  updateContextFile,
} from '../../../rest/assetAPI';
import { getExtractionAvailability } from '../../../rest/contextMemoryAPI';
import {
  renderWithQueryClient,
  runQueryNotificationsSynchronously,
} from '../../../test/unit/test-utils';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { DEFAULT_ENTITY_PERMISSION } from '../../../utils/PermissionsUtils';
import { showErrorToast, showSuccessToast } from '../../../utils/ToastUtils';
import DocumentPreviewPanel from './DocumentPreviewPanel.component';

jest.mock('../../../rest/assetAPI', () => ({
  ...jest.requireActual('../../../rest/assetAPI'),
  addContextFileRelatedEntities: jest.fn(),
  extractFileMemories: jest.fn(),
  getContextFileById: jest.fn(),
  removeContextFileRelatedEntities: jest.fn(),
  updateContextFile: jest.fn(),
}));

let mockOwnerUpdateResult: Promise<unknown> | undefined;
let mockRelatedAssetsResult: Promise<unknown> | undefined;
let mockNextRelatedAssets = [{ id: 'table-1', type: 'table' }];

jest.mock('../../../utils/ToastUtils', () => ({
  showErrorToast: jest.fn(),
  showSuccessToast: jest.fn(),
}));

jest.mock('../../../hooks/useEntityPermissions/useEntityPermissions', () => ({
  useEntityPermissions: jest.fn(),
}));

jest.mock('../../../hooks/useEntityRules', () => ({
  useEntityRules: jest.fn(() => ({
    entityRules: {
      canAddMultipleUserOwners: true,
      canAddMultipleTeamOwner: true,
    },
  })),
}));

jest.mock('../../common/TierSection/TierSection', () =>
  jest.fn(
    ({
      hasPermission,
      tier,
      onTierUpdate,
    }: {
      hasPermission: boolean;
      tier?: TagLabel;
      onTierUpdate: (tier?: TagLabel) => void;
    }) => (
      <button
        data-can-edit={String(hasPermission)}
        data-testid="tier-section"
        data-tier={tier?.tagFQN}
        onClick={() =>
          onTierUpdate({
            tagFQN: 'Tier.Tier2',
            source: TagSource.Classification,
          } as TagLabel)
        }>
        tier
      </button>
    )
  )
);

jest.mock('../../common/TagsSection/TagsSection', () =>
  jest.fn(
    ({
      hasPermission,
      tags,
      onTagsUpdate,
    }: {
      hasPermission: boolean;
      tags?: TagLabel[];
      onTagsUpdate: (tags: TagLabel[]) => Promise<TagLabel[] | undefined>;
    }) => (
      <button
        data-can-edit={String(hasPermission)}
        data-testid="tags-section"
        onClick={() =>
          onTagsUpdate([
            ...(tags ?? []),
            {
              tagFQN: 'PII.Sensitive',
              source: TagSource.Classification,
            } as TagLabel,
          ]).catch(() => undefined)
        }>
        tags
      </button>
    )
  )
);

jest.mock('../../common/GlossaryTermsSection/GlossaryTermsSection', () =>
  jest.fn(({ hasPermission }: { hasPermission: boolean }) => (
    <span
      data-can-edit={String(hasPermission)}
      data-testid="glossary-terms-section"
    />
  ))
);

jest.mock('../../common/DataProductsSection/DataProductsSection', () =>
  jest.fn(
    ({
      hasPermission,
      dataProducts,
      activeDomains,
      onDataProductsUpdate,
    }: {
      hasPermission: boolean;
      dataProducts?: { id: string }[];
      activeDomains?: { id: string }[];
      onDataProductsUpdate: (dataProducts: { id: string }[]) => void;
    }) => (
      <button
        data-active-domains={activeDomains?.map((d) => d.id).join(',')}
        data-can-edit={String(hasPermission)}
        data-ids={dataProducts?.map((dp) => dp.id).join(',')}
        data-testid="data-products-section"
        onClick={() => onDataProductsUpdate([{ id: 'dp-1' }])}>
        data products
      </button>
    )
  )
);

jest.mock('../../KnowledgeCenter/RelatedDataAssets/RelatedDataAssets', () => {
  const { useState } = jest.requireActual('react');

  return jest.fn(
    ({
      hasPermission,
      queryFilter,
      relatedDataAssets,
      onRelatedDataAssetsUpdate,
    }: {
      hasPermission: boolean;
      queryFilter?: object;
      relatedDataAssets?: { id: string }[];
      onRelatedDataAssetsUpdate: (
        assets: { id: string; type: string }[]
      ) => Promise<void>;
    }) => {
      // Like the real form, it reads its selection once, when it is created.
      const [formIds] = useState(
        relatedDataAssets?.map((asset) => asset.id).join(',')
      );

      return (
        <button
          data-can-edit={String(hasPermission)}
          data-form-ids={formIds}
          data-ids={relatedDataAssets?.map((asset) => asset.id).join(',')}
          data-query-filter={JSON.stringify(queryFilter)}
          data-testid="related-data-assets"
          onClick={() => {
            mockRelatedAssetsResult = onRelatedDataAssetsUpdate(
              mockNextRelatedAssets
            );
          }}>
          data assets
        </button>
      );
    }
  );
});

jest.mock('../../common/DomainsSection/DomainsSection', () =>
  jest.fn(
    ({
      hasPermission,
      entityType,
      onDomainUpdate,
    }: {
      hasPermission: boolean;
      entityType: string;
      onDomainUpdate: (domains: { id: string; type: string }[]) => void;
    }) => (
      <button
        data-can-edit={String(hasPermission)}
        data-entity-type={entityType}
        data-testid="domains-section"
        onClick={() => onDomainUpdate([{ id: 'domain-1', type: 'domain' }])}>
        domains
      </button>
    )
  )
);

jest.mock(
  '../../common/UserTeamSelectableList/UserTeamSelectableList.component',
  () => ({
    UserTeamSelectableList: jest.fn(
      ({
        onUpdate,
      }: {
        onUpdate: (owners: { id: string; type: string }[]) => unknown;
      }) => (
        <button
          data-testid="edit-owners"
          onClick={() => {
            mockOwnerUpdateResult = Promise.resolve(
              onUpdate([{ id: 'user-2', type: 'user' }])
            );
          }}>
          owners
        </button>
      )
    ),
  })
);

jest.mock('../../../rest/contextMemoryAPI', () => ({
  getExtractionAvailability: jest.fn(),
}));

jest.mock('@openmetadata/ui-core-components', () => ({
  Button: jest.fn(
    ({
      children,
      isDisabled,
      isLoading,
      onClick,
      'data-testid': testId,
    }: {
      children: React.ReactNode;
      isDisabled?: boolean;
      isLoading?: boolean;
      onClick?: () => void;
      'data-testid'?: string;
    }) => (
      <button
        data-loading={isLoading ? 'true' : undefined}
        data-testid={testId}
        disabled={isDisabled || isLoading}
        onClick={onClick}>
        {children}
      </button>
    )
  ),
  Tooltip: jest.fn(({ children }: { children: React.ReactNode }) => (
    <>{children}</>
  )),
  Box: jest.fn(
    ({
      children,
      className,
      'data-testid': testId,
    }: {
      children: React.ReactNode;
      className?: string;
      'data-testid'?: string;
    }) => (
      <div className={className} data-testid={testId}>
        {children}
      </div>
    )
  ),
  ButtonUtility: jest.fn(
    ({
      onClick,
      'data-testid': testId,
    }: {
      onClick?: () => void;
      'data-testid'?: string;
    }) => (
      <button data-testid={testId} onClick={onClick}>
        btn
      </button>
    )
  ),
  Card: jest.fn(
    ({
      children,
      'data-testid': testId,
    }: {
      children: React.ReactNode;
      'data-testid'?: string;
    }) => <div data-testid={testId}>{children}</div>
  ),
  Owner: jest.fn(({ owners }: { owners?: { id: string }[] }) => (
    <span
      data-owner-ids={owners?.map((owner) => owner.id).join(',')}
      data-testid="owners"
    />
  )),
  FileIcon: jest.fn(({ type }: { type: string }) => (
    <span data-testid={`file-icon-${type}`} />
  )),
  Typography: jest.fn(
    ({
      children,
      'data-testid': testId,
    }: {
      children: React.ReactNode;
      'data-testid'?: string;
    }) => <span data-testid={testId}>{children}</span>
  ),
}));

jest.mock('../../common/CopyButton/CopyButton', () =>
  jest.fn(({ value }: { value: string }) => (
    <button data-testid="copy-link-btn" data-url={value}>
      copy
    </button>
  ))
);

jest.mock('../DocumentStatusBadge/DocumentStatusBadge.component', () =>
  jest.fn(
    ({
      file,
    }: {
      file: { processingError?: string; processingStatus?: string };
    }) => (
      <span
        data-error={file.processingError}
        data-status={file.processingStatus}
        data-testid="status-badge"
      />
    )
  )
);

jest.mock('../ExtractedMemoriesCard/ExtractedMemoriesCard.component', () =>
  jest.fn(
    ({
      sourceId,
      sourceOwners,
      sourceType,
    }: {
      sourceId: string;
      sourceOwners?: { id: string }[];
      sourceType: string;
    }) => (
      <div
        data-owner-ids={sourceOwners?.map((owner) => owner.id).join(',')}
        data-source-id={sourceId}
        data-source-type={sourceType}
        data-testid="extracted-memories-card"
      />
    )
  )
);

runQueryNotificationsSynchronously();

const mockPermissions = (
  granted: boolean,
  overrides: Partial<typeof DEFAULT_ENTITY_PERMISSION> = {}
) => {
  const permissions = {
    ...DEFAULT_ENTITY_PERMISSION,
    EditAll: granted,
    EditOwners: granted,
    EditDomains: granted,
    EditTier: granted,
    EditTags: granted,
    EditGlossaryTerms: granted,
    ...overrides,
  };
  (useEntityPermissions as jest.Mock).mockReturnValue({
    permissions,
    isLoading: false,
    error: null,
    refresh: jest.fn(),
    ...getDerivedPermissionFlags(permissions, false),
  });
};

beforeEach(() => mockPermissions(false));

const baseFile: ContextFile = {
  id: 'file-1',
  name: 'report.pdf',
  fileExtension: 'pdf',
  fileSize: 2097152,
};

const fullFile: ContextFile = {
  ...baseFile,
  folder: { id: 'folder-1', type: 'folder', name: 'Reports' },
  updatedBy: 'alice',
  updatedAt: Date.now() - 60000,
};

describe('DocumentPreviewPanel', () => {
  it('renders the preview panel container', () => {
    renderWithQueryClient(
      <DocumentPreviewPanel
        file={baseFile}
        url="http://x"
        onClose={jest.fn()}
      />
    );

    expect(screen.getByTestId('document-preview-panel')).toBeInTheDocument();
  });

  it('renders the file name', () => {
    renderWithQueryClient(
      <DocumentPreviewPanel
        file={baseFile}
        url="http://x"
        onClose={jest.fn()}
      />
    );

    expect(screen.getByTestId('preview-file-name')).toHaveTextContent(
      'report.pdf'
    );
  });

  it('prefers displayName over name when rendering the file name', () => {
    renderWithQueryClient(
      <DocumentPreviewPanel
        file={{ ...baseFile, displayName: 'Report Display Name' }}
        url="http://x"
        onClose={jest.fn()}
      />
    );

    expect(screen.getByTestId('preview-file-name')).toHaveTextContent(
      'Report Display Name'
    );
  });

  it('renders the file icon based on file extension', () => {
    renderWithQueryClient(
      <DocumentPreviewPanel
        file={baseFile}
        url="http://x"
        onClose={jest.fn()}
      />
    );

    expect(screen.getByTestId('file-icon-pdf')).toBeInTheDocument();
  });

  it('renders the formatted file size', () => {
    renderWithQueryClient(
      <DocumentPreviewPanel
        file={baseFile}
        url="http://x"
        onClose={jest.fn()}
      />
    );

    expect(screen.getByText('2.0 MB')).toBeInTheDocument();
  });

  it('renders folder, updated-by and updated-at rows when present', () => {
    renderWithQueryClient(
      <DocumentPreviewPanel
        file={fullFile}
        url="http://x"
        onClose={jest.fn()}
      />
    );

    expect(screen.getByText('Reports')).toBeInTheDocument();
    expect(screen.getByText('alice')).toBeInTheDocument();
  });

  it('does not render folder, updated-by or updated-at rows when absent', () => {
    renderWithQueryClient(
      <DocumentPreviewPanel
        file={baseFile}
        url="http://x"
        onClose={jest.fn()}
      />
    );

    expect(screen.queryByText('Reports')).not.toBeInTheDocument();
    expect(screen.queryByText('alice')).not.toBeInTheDocument();
  });

  it('calls onClose when the close button is clicked', () => {
    const onClose = jest.fn();
    renderWithQueryClient(
      <DocumentPreviewPanel file={baseFile} url="http://x" onClose={onClose} />
    );

    fireEvent.click(screen.getByTestId('close-preview-btn'));

    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('renders the processing status badge for the file', () => {
    renderWithQueryClient(
      <DocumentPreviewPanel
        file={{ ...baseFile, processingStatus: ProcessingStatus.Analyzing }}
        url="http://x"
        onClose={jest.fn()}
      />
    );

    expect(screen.getByTestId('status-badge')).toHaveAttribute(
      'data-status',
      'Analyzing'
    );
  });

  it('lists the memories extracted from the file', () => {
    renderWithQueryClient(
      <DocumentPreviewPanel
        file={baseFile}
        url="http://x"
        onClose={jest.fn()}
      />
    );

    expect(screen.getByTestId('extracted-memories-card')).toHaveAttribute(
      'data-source-id',
      'file-1'
    );
  });

  // The card offers the file's owners the approval of its extracted memories.
  it('names the file and its owners to the memories card', () => {
    renderWithQueryClient(
      <DocumentPreviewPanel
        file={{
          ...baseFile,
          owners: [{ id: 'user-alice', type: 'user', name: 'alice' }],
        }}
        url="http://x"
        onClose={jest.fn()}
      />
    );

    const card = screen.getByTestId('extracted-memories-card');

    expect(card).toHaveAttribute('data-source-type', 'contextFile');
    expect(card).toHaveAttribute('data-owner-ids', 'user-alice');
  });

  it('shows the processing error for a failed file', () => {
    renderWithQueryClient(
      <DocumentPreviewPanel
        file={{
          ...baseFile,
          processingStatus: ProcessingStatus.Failed,
          processingError: 'Object storage is not configured',
        }}
        url="http://x"
        onClose={jest.fn()}
      />
    );

    expect(screen.getByTestId('processing-error')).toHaveTextContent(
      'Object storage is not configured'
    );
  });

  it('does not render an error row when the file processed cleanly', () => {
    renderWithQueryClient(
      <DocumentPreviewPanel
        file={{ ...baseFile, processingStatus: ProcessingStatus.Processed }}
        url="http://x"
        onClose={jest.fn()}
      />
    );

    expect(screen.queryByTestId('processing-error')).not.toBeInTheDocument();
  });

  it('renders the copy link button with the given url', () => {
    renderWithQueryClient(
      <DocumentPreviewPanel
        file={baseFile}
        url="http://example.com/file"
        onClose={jest.fn()}
      />
    );

    expect(screen.getByTestId('copy-link-btn')).toHaveAttribute(
      'data-url',
      'http://example.com/file'
    );
  });
});

const OWNER: User = {
  id: 'user-alice',
  name: 'alice',
  email: 'alice@example.com',
};

const notExtractedFile: ContextFile = {
  ...baseFile,
  headContentId: 'content-1',
  neverExtracted: true,
  owners: [{ id: OWNER.id, type: 'user', name: OWNER.name }],
  processingStatus: ProcessingStatus.Processed,
};

const failedFile: ContextFile = {
  ...notExtractedFile,
  neverExtracted: false,
  processingError: 'Header doesn’t contain versioninfo',
  processingStatus: ProcessingStatus.Failed,
};

const httpError = (status: number, message: string) =>
  new AxiosError(message, undefined, undefined, undefined, {
    status,
    data: { code: status, message },
  } as AxiosResponse);

// The availability read settles inside the act, so no assertion runs on a half-rendered panel.
const renderPreview = async (
  file: ContextFile,
  onFileRefreshed = jest.fn()
) => {
  await act(async () => {
    renderWithQueryClient(
      <DocumentPreviewPanel
        file={file}
        url="http://x"
        onClose={jest.fn()}
        onFileRefreshed={onFileRefreshed}
      />
    );
  });
};

const extractionButton = () => screen.getByTestId('memory-extraction-btn');

describe('DocumentPreviewPanel — Extract and Retry', () => {
  beforeEach(() => {
    useApplicationStore.setState({ currentUser: OWNER });
    (getExtractionAvailability as jest.Mock).mockResolvedValue({
      available: true,
    });
  });

  // RTL unmounts after this hook, so the sign-out still re-renders the tree.
  afterEach(() => {
    act(() => {
      useApplicationStore.setState({ currentUser: undefined });
    });
  });

  it('offers Extract beside the status of a file never extracted, to its owner', async () => {
    await renderPreview(notExtractedFile);

    expect(extractionButton()).toHaveTextContent('label.extract');
  });

  it('offers Retry on a failed file to an admin who does not own it', async () => {
    useApplicationStore.setState({
      currentUser: { ...OWNER, id: 'user-root', name: 'root', isAdmin: true },
    });
    await renderPreview(failedFile);

    expect(extractionButton()).toHaveTextContent('label.retry');
  });

  it('offers nothing to a user who neither owns the file nor is an admin', async () => {
    useApplicationStore.setState({
      currentUser: { ...OWNER, id: 'user-bob', name: 'bob' },
    });
    await renderPreview(notExtractedFile);

    expect(screen.getByTestId('status-badge')).toBeInTheDocument();
    expect(
      screen.queryByTestId('memory-extraction-btn')
    ).not.toBeInTheDocument();
  });

  it('offers nothing on a file that was extracted', async () => {
    await renderPreview({ ...notExtractedFile, neverExtracted: false });

    expect(
      screen.queryByTestId('memory-extraction-btn')
    ).not.toBeInTheDocument();
  });

  it('disables it with the reason while the AI service is unavailable', async () => {
    (getExtractionAvailability as jest.Mock).mockResolvedValue({
      available: false,
      reason: Reason.ProviderUnavailable,
    });
    await renderPreview(notExtractedFile);

    await waitFor(() =>
      expect(Tooltip).toHaveBeenCalledWith(
        expect.objectContaining({
          title: 'message.memory-extraction-service-unavailable',
        }),
        expect.anything()
      )
    );

    expect(extractionButton()).toBeDisabled();
  });

  it('requests the extraction and refreshes the preview with the file the server returns', async () => {
    const queued: ContextFile = {
      ...notExtractedFile,
      neverExtracted: false,
      processingStatus: ProcessingStatus.ExtractingContext,
    };
    (extractFileMemories as jest.Mock).mockResolvedValue(queued);
    const onFileRefreshed = jest.fn();
    await renderPreview(notExtractedFile, onFileRefreshed);

    fireEvent.click(extractionButton());

    await waitFor(() => expect(onFileRefreshed).toHaveBeenCalledWith(queued));

    expect(extractFileMemories).toHaveBeenCalledWith('file-1');
  });

  // The page read extraction as available before it was switched off.
  it('says extraction is off after a 409 that the availability now explains, and refreshes the preview', async () => {
    (getExtractionAvailability as jest.Mock)
      .mockResolvedValueOnce({ available: true })
      .mockResolvedValue({
        available: false,
        reason: Reason.ExtractionDisabled,
      });
    (extractFileMemories as jest.Mock).mockRejectedValue(
      httpError(409, 'Memory extraction is unavailable: ExtractionDisabled')
    );
    (getContextFileById as jest.Mock).mockResolvedValue(notExtractedFile);
    const onFileRefreshed = jest.fn();
    await renderPreview(notExtractedFile, onFileRefreshed);

    fireEvent.click(extractionButton());

    await waitFor(() =>
      expect(showErrorToast).toHaveBeenCalledWith(
        'message.memory-extraction-off'
      )
    );

    expect(onFileRefreshed).toHaveBeenCalledWith(notExtractedFile);
    expect(extractionButton()).toBeDisabled();
  });

  it('says the run could not be queued after a 503 and refreshes the preview from a fresh read', async () => {
    (extractFileMemories as jest.Mock).mockRejectedValue(
      httpError(503, 'Text extraction queue is full.')
    );
    (getContextFileById as jest.Mock).mockResolvedValue(failedFile);
    const onFileRefreshed = jest.fn();
    await renderPreview(notExtractedFile, onFileRefreshed);

    fireEvent.click(extractionButton());

    await waitFor(() =>
      expect(onFileRefreshed).toHaveBeenCalledWith(failedFile)
    );

    expect(showErrorToast).toHaveBeenCalledWith(
      'message.memory-extraction-not-queued'
    );
    expect(getContextFileById).toHaveBeenCalledWith('file-1');
    expect(extractionButton()).toBeEnabled();
  });
});

describe('DocumentPreviewPanel — governance', () => {
  const tier1: TagLabel = {
    tagFQN: 'Tier.Tier1',
    source: TagSource.Classification,
  } as TagLabel;
  const glossaryTerm: TagLabel = {
    tagFQN: 'Business.Revenue',
    source: TagSource.Glossary,
  } as TagLabel;
  const governedFile: ContextFile = {
    ...baseFile,
    fullyQualifiedName: 'report.pdf',
    owners: [{ id: 'user-1', type: 'user' }],
    domains: [{ id: 'domain-1', type: 'domain' }],
    dataProducts: [{ id: 'dp-1', type: 'dataProduct' }],
    tags: [tier1, glossaryTerm],
    memoryCount: 3,
  };

  const renderGoverned = (onFileUpdated = jest.fn()) => {
    renderWithQueryClient(
      <DocumentPreviewPanel
        file={governedFile}
        url="http://x"
        onClose={jest.fn()}
        onFileUpdated={onFileUpdated}
      />
    );

    return onFileUpdated;
  };

  it('shows owners, domains, tier, glossary terms and tags read-only without edit rights', () => {
    renderGoverned();

    expect(screen.getByTestId('owners')).toHaveAttribute(
      'data-owner-ids',
      'user-1'
    );
    expect(screen.getByTestId('tier-section')).toHaveAttribute(
      'data-tier',
      'Tier.Tier1'
    );
    expect(screen.getByTestId('domains-section')).toHaveAttribute(
      'data-entity-type',
      'contextFile'
    );

    expect(screen.getByTestId('data-products-section')).toHaveAttribute(
      'data-ids',
      'dp-1'
    );
    expect(screen.getByTestId('data-products-section')).toHaveAttribute(
      'data-active-domains',
      'domain-1'
    );

    [
      'tier-section',
      'tags-section',
      'glossary-terms-section',
      'data-products-section',
    ].forEach((id) =>
      expect(screen.getByTestId(id)).toHaveAttribute('data-can-edit', 'false')
    );

    expect(screen.queryByTestId('edit-owners')).not.toBeInTheDocument();
  });

  it('enables every section for a user who can edit the document', () => {
    mockPermissions(true);
    renderGoverned();

    [
      'tier-section',
      'tags-section',
      'glossary-terms-section',
      'domains-section',
      'data-products-section',
    ].forEach((id) =>
      expect(screen.getByTestId(id)).toHaveAttribute('data-can-edit', 'true')
    );

    expect(screen.getByTestId('edit-owners')).toBeInTheDocument();
  });

  it('links an added data asset by id and settles cleanly on failure', async () => {
    mockPermissions(true);
    mockNextRelatedAssets = [{ id: 'table-1', type: 'table' }];
    const updated = {
      ...governedFile,
      relatedEntities: [{ id: 'table-1', type: 'table' }],
    };
    (addContextFileRelatedEntities as jest.Mock).mockResolvedValueOnce(updated);
    const onFileUpdated = renderGoverned();

    expect(screen.getByTestId('related-data-assets')).toHaveAttribute(
      'data-can-edit',
      'true'
    );
    expect(
      JSON.parse(
        screen
          .getByTestId('related-data-assets')
          .getAttribute('data-query-filter') ?? '{}'
      ).query.bool.must[0].terms.entityType
    ).toEqual(expect.arrayContaining(['table', 'dashboard']));

    fireEvent.click(screen.getByTestId('related-data-assets'));

    await waitFor(() => expect(onFileUpdated).toHaveBeenCalledWith(updated));

    expect(addContextFileRelatedEntities).toHaveBeenCalledWith('file-1', [
      { id: 'table-1', type: 'table' },
    ]);
    expect(removeContextFileRelatedEntities).not.toHaveBeenCalled();
    expect(updateContextFile).not.toHaveBeenCalled();

    (addContextFileRelatedEntities as jest.Mock).mockRejectedValueOnce(
      new AxiosError('denied')
    );
    fireEvent.click(screen.getByTestId('related-data-assets'));

    await expect(mockRelatedAssetsResult).resolves.toBeUndefined();

    expect(showErrorToast).toHaveBeenCalled();
  });

  it('unlinks only the removed data asset by id, whatever order the panel holds', async () => {
    mockPermissions(true);
    const orders = { id: 'table-orders', type: 'table', name: 'orders' };
    const invoices = { id: 'table-invoices', type: 'table', name: 'invoices' };
    mockNextRelatedAssets = [invoices];
    const updated = { ...governedFile, relatedEntities: [invoices] };
    (removeContextFileRelatedEntities as jest.Mock).mockResolvedValueOnce(
      updated
    );
    const onFileUpdated = jest.fn();
    renderWithQueryClient(
      <DocumentPreviewPanel
        file={{ ...governedFile, relatedEntities: [orders, invoices] }}
        url="http://x"
        onClose={jest.fn()}
        onFileUpdated={onFileUpdated}
      />
    );

    fireEvent.click(screen.getByTestId('related-data-assets'));

    await waitFor(() => expect(onFileUpdated).toHaveBeenCalledWith(updated));

    expect(removeContextFileRelatedEntities).toHaveBeenCalledWith('file-1', [
      orders,
    ]);
    expect(addContextFileRelatedEntities).not.toHaveBeenCalled();
    expect(updateContextFile).not.toHaveBeenCalled();
    expect(showSuccessToast).toHaveBeenCalled();
  });

  it('keeps a saved unlink on screen when the link after it fails', async () => {
    mockPermissions(true);
    const orders = { id: 'table-orders', type: 'table', name: 'orders' };
    const invoices = { id: 'table-invoices', type: 'table', name: 'invoices' };
    const unlinked = { ...governedFile, relatedEntities: [] };
    mockNextRelatedAssets = [invoices];
    (removeContextFileRelatedEntities as jest.Mock).mockResolvedValueOnce(
      unlinked
    );
    (addContextFileRelatedEntities as jest.Mock).mockRejectedValueOnce(
      new AxiosError('denied')
    );
    const onFileUpdated = jest.fn();
    renderWithQueryClient(
      <DocumentPreviewPanel
        file={{ ...governedFile, relatedEntities: [orders] }}
        url="http://x"
        onClose={jest.fn()}
        onFileUpdated={onFileUpdated}
      />
    );

    fireEvent.click(screen.getByTestId('related-data-assets'));

    await waitFor(() => expect(showErrorToast).toHaveBeenCalled());

    expect(onFileUpdated).toHaveBeenCalledWith(unlinked);
    expect(showSuccessToast).not.toHaveBeenCalled();
  });

  it('starts the data assets form over when the panel moves to another document', () => {
    mockPermissions(true);
    const orders = { id: 'table-orders', type: 'table', name: 'orders' };
    const invoices = { id: 'table-invoices', type: 'table', name: 'invoices' };
    const { rerender } = renderWithQueryClient(
      <DocumentPreviewPanel
        file={{ ...governedFile, relatedEntities: [orders] }}
        url="http://x"
        onClose={jest.fn()}
      />
    );

    rerender(
      <DocumentPreviewPanel
        file={{ ...governedFile, id: 'file-2', relatedEntities: [invoices] }}
        url="http://x"
        onClose={jest.fn()}
      />
    );

    expect(screen.getByTestId('related-data-assets')).toHaveAttribute(
      'data-form-ids',
      'table-invoices'
    );
  });

  it('keeps governance read-only and hides linked assets until the full document is read', () => {
    mockPermissions(true);
    renderWithQueryClient(
      <DocumentPreviewPanel
        file={governedFile}
        isDetailLoaded={false}
        url="http://x"
        onClose={jest.fn()}
      />
    );

    expect(
      screen.getByTestId('document-governance-loading')
    ).toBeInTheDocument();
    expect(screen.queryByTestId('tags-section')).not.toBeInTheDocument();
    expect(screen.queryByTestId('related-data-assets')).not.toBeInTheDocument();
  });

  it('lets data products be edited only with EditAll, as on articles', () => {
    mockPermissions(true, { EditAll: false });
    renderGoverned();

    expect(screen.getByTestId('data-products-section')).toHaveAttribute(
      'data-can-edit',
      'false'
    );
    expect(screen.getByTestId('domains-section')).toHaveAttribute(
      'data-can-edit',
      'true'
    );
  });

  it('patches the added tag and hands the server response up', async () => {
    mockPermissions(true);
    const updated = {
      ...governedFile,
      tags: [...(governedFile.tags ?? []), { tagFQN: 'PII.Sensitive' }],
    };
    (updateContextFile as jest.Mock).mockResolvedValue(updated);
    const onFileUpdated = renderGoverned();

    fireEvent.click(screen.getByTestId('tags-section'));

    await waitFor(() => expect(onFileUpdated).toHaveBeenCalledWith(updated));

    expect(updateContextFile).toHaveBeenCalledWith('file-1', [
      {
        op: 'add',
        path: '/tags/2',
        value: { tagFQN: 'PII.Sensitive', source: TagSource.Classification },
      },
    ]);
    expect(showSuccessToast).toHaveBeenCalled();
  });

  it('keeps the document unchanged and shows the error when the patch fails', async () => {
    mockPermissions(true);
    const error = new AxiosError('denied');
    (updateContextFile as jest.Mock).mockRejectedValue(error);
    const onFileUpdated = renderGoverned();

    fireEvent.click(screen.getByTestId('tags-section'));

    await waitFor(() => expect(showErrorToast).toHaveBeenCalledWith(error));

    expect(onFileUpdated).not.toHaveBeenCalled();
  });

  it('patches the chosen owners', async () => {
    mockPermissions(true);
    const updated = {
      ...governedFile,
      owners: [{ id: 'user-2', type: 'user' }],
    };
    (updateContextFile as jest.Mock).mockResolvedValue(updated);
    const onFileUpdated = renderGoverned();

    fireEvent.click(screen.getByTestId('edit-owners'));

    await waitFor(() => expect(onFileUpdated).toHaveBeenCalledWith(updated));

    expect(updateContextFile).toHaveBeenCalledWith('file-1', [
      { op: 'replace', path: '/owners/0/id', value: 'user-2' },
    ]);
  });

  it('shows the error and settles cleanly when saving owners fails', async () => {
    mockPermissions(true);
    const error = new AxiosError('denied');
    (updateContextFile as jest.Mock).mockRejectedValue(error);
    const onFileUpdated = renderGoverned();

    fireEvent.click(screen.getByTestId('edit-owners'));

    await expect(mockOwnerUpdateResult).resolves.toBeUndefined();
    expect(showErrorToast).toHaveBeenCalledWith(error);
    expect(onFileUpdated).not.toHaveBeenCalled();
  });

  it.each([
    ['tier', 'tier-section'],
    ['domain', 'domains-section'],
    ['data product', 'data-products-section'],
  ])(
    'refreshes the document from the server after a %s change',
    async (_, testId) => {
      mockPermissions(true);
      const stored = { ...governedFile, version: 0.2, updatedAt: 2 };
      (getContextFileById as jest.Mock).mockResolvedValue(stored);
      const onFileRefreshed = jest.fn();
      const onFileUpdated = jest.fn();
      renderWithQueryClient(
        <DocumentPreviewPanel
          file={governedFile}
          url="http://x"
          onClose={jest.fn()}
          onFileRefreshed={onFileRefreshed}
          onFileUpdated={onFileUpdated}
        />
      );

      fireEvent.click(screen.getByTestId(testId));

      await waitFor(() => expect(onFileRefreshed).toHaveBeenCalledWith(stored));

      expect(getContextFileById).toHaveBeenCalledWith('file-1');
      expect(onFileUpdated).not.toHaveBeenCalled();
    }
  );
});
