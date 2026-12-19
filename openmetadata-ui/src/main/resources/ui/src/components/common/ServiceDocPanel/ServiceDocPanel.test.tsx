/*
 *  Copyright 2023 Collate.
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
  act,
  fireEvent,
  render,
  screen,
  waitFor,
} from '@testing-library/react';
import { NodeViewProps } from '@tiptap/core';
import React from 'react';
import { CONNECTORS_DOCS } from '../../../constants/docs.constants';
import { PipelineType } from '../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { fetchMarkdownFile } from '../../../rest/miscAPI';
import { getActiveFieldNameForAppDocs } from '../../../utils/ServicePureUtils';
import { processDocMarkdown } from '../../../utils/ServiceUtils';
import CodeBlockComponent from '../../BlockEditor/Extensions/CodeBlock/CodeBlockComponent';
import ServiceDocPanel from './ServiceDocPanel';

jest.mock('../Loader/Loader', () =>
  jest.fn().mockReturnValue(<div data-testid="loader">Loader</div>)
);

jest.mock('@tiptap/react', () => ({
  NodeViewWrapper: ({
    children,
    ...props
  }: {
    children: React.ReactNode;
    [key: string]: unknown;
  }) => React.createElement('pre', props, children),
  NodeViewContent: ({ as: Tag = 'div' }: { as?: string }) =>
    React.createElement(Tag),
}));

jest.mock('../../Explore/EntitySummaryPanel/EntitySummaryPanel.component', () =>
  jest
    .fn()
    .mockReturnValue(
      <div data-testid="entity-summary-panel">Entity Summary</div>
    )
);

jest.mock('../../../rest/miscAPI', () => ({
  fetchMarkdownFile: jest.fn(),
}));

jest.mock('../../../utils/ServicePureUtils', () => ({
  getActiveFieldNameForAppDocs: jest.fn(),
}));

jest.mock('../../../utils/ServiceUtils', () => ({
  processDocMarkdown: jest.fn((content: string) => content),
}));

jest.mock('../RichTextEditor/RichTextEditorPreviewerV1', () =>
  jest.fn(
    ({ markdown, className }: { markdown: string; className?: string }) => (
      <div
        className={className ?? 'service-doc-content'}
        dangerouslySetInnerHTML={{ __html: markdown }}
      />
    )
  )
);

let mockLanguage = 'en-US';

jest.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string) => key,
    i18n: {
      language: mockLanguage,
    },
  }),
}));

const mockFetchMarkdownFile = fetchMarkdownFile as jest.MockedFunction<
  typeof fetchMarkdownFile
>;
const mockGetActiveFieldNameForAppDocs =
  getActiveFieldNameForAppDocs as jest.MockedFunction<
    typeof getActiveFieldNameForAppDocs
  >;
const mockProcessDocMarkdown = processDocMarkdown as jest.MockedFunction<
  typeof processDocMarkdown
>;

const mockScrollIntoView = jest.fn();
const mockScrollTo = jest.fn();

Object.defineProperty(window, 'requestAnimationFrame', {
  writable: true,
  value: jest.fn((callback: FrameRequestCallback) => callback(0)),
});

// jsdom does not implement scrollIntoView or Element.scrollTo.
Object.defineProperty(Element.prototype, 'scrollIntoView', {
  writable: true,
  value: mockScrollIntoView,
});
Object.defineProperty(Element.prototype, 'scrollTo', {
  writable: true,
  value: mockScrollTo,
});

// A container that overflows, so the panel finds it as its scroll parent.
const asScrollParent = (element: HTMLDivElement | null) => {
  if (element) {
    Object.defineProperty(element, 'scrollHeight', { value: 500 });
    Object.defineProperty(element, 'clientHeight', { value: 100 });
  }
};

const getSection = (container: HTMLElement, dataId: string) =>
  container.querySelector<HTMLElement>(`[data-id="${CSS.escape(dataId)}"]`);

const appendSection = (dataId: string) => {
  const section = document.createElement('section');
  section.dataset.id = dataId;
  screen.getByTestId('service-requirements').appendChild(section);

  return section;
};

const defaultProps = {
  serviceName: 'mysql',
  serviceType: 'DatabaseService',
};

const mockSelectedEntity = {
  id: 'entity-1',
  name: 'test-entity',
  displayName: 'Test Entity',
  serviceType: 'DatabaseService',
};

describe('ServiceDocPanel Component', () => {
  beforeEach(() => {
    jest.clearAllMocks();
    mockLanguage = 'en-US';
    mockFetchMarkdownFile.mockResolvedValue('markdown content');
    // clearAllMocks keeps per-test return values, which would hide the markdown.
    mockProcessDocMarkdown.mockImplementation((content: string) => content);
    mockGetActiveFieldNameForAppDocs.mockReturnValue(undefined);
  });

  describe('Core Functionality', () => {
    it('should render component and fetch markdown content', async () => {
      const { container } = render(<ServiceDocPanel {...defaultProps} />);

      await waitFor(() => {
        expect(screen.getByTestId('service-requirements')).toBeInTheDocument();
        expect(container.querySelector('.service-doc-content')).not.toBeNull();
        expect(mockFetchMarkdownFile).toHaveBeenCalledWith(
          'en-US/DatabaseService/mysql.md'
        );
      });
    });

    it('should show loader during fetch and hide when complete', async () => {
      const pendingPromise = Promise.resolve('markdown content');
      mockFetchMarkdownFile.mockReturnValue(pendingPromise);

      render(<ServiceDocPanel {...defaultProps} />);

      expect(screen.getByTestId('loader')).toBeInTheDocument();

      await waitFor(() => {
        expect(screen.queryByTestId('loader')).not.toBeInTheDocument();
      });
    });

    it('should handle Api service type conversion', async () => {
      render(<ServiceDocPanel serviceName="rest-api" serviceType="Api" />);

      await waitFor(() => {
        expect(mockFetchMarkdownFile).toHaveBeenCalledWith(
          'en-US/ApiEntity/rest-api.md'
        );
      });
    });

    it('should fetch workflow documentation when isWorkflow is true', async () => {
      render(
        <ServiceDocPanel
          {...defaultProps}
          isWorkflow
          workflowType={PipelineType.Metadata}
        />
      );

      await waitFor(() => {
        expect(mockFetchMarkdownFile).toHaveBeenCalledWith(
          'en-US/DatabaseService/workflows/metadata.md'
        );
      });
    });

    it('should normalize short language codes before fetching markdown', async () => {
      mockLanguage = 'en';

      render(<ServiceDocPanel {...defaultProps} />);

      await waitFor(() => {
        expect(mockFetchMarkdownFile).toHaveBeenCalledWith(
          'en-US/DatabaseService/mysql.md'
        );
      });
    });
  });

  describe('Error Handling', () => {
    it('should handle fetch failures gracefully', async () => {
      mockFetchMarkdownFile.mockRejectedValue(new Error('Network error'));

      render(<ServiceDocPanel {...defaultProps} />);

      await waitFor(() => {
        expect(screen.getByTestId('service-requirements')).toBeInTheDocument();
        expect(screen.queryByTestId('loader')).not.toBeInTheDocument();
      });
    });
  });

  describe('Admonition Rendering', () => {
    it('should render a note admonition block', async () => {
      mockProcessDocMarkdown.mockReturnValue(
        '<div class="admonition admonition-note"><p>This is a note</p></div>'
      );

      const { container } = render(<ServiceDocPanel {...defaultProps} />);

      await waitFor(() => {
        expect(
          container.querySelector('.admonition.admonition-note')
        ).toBeInTheDocument();
      });
    });

    it('should render a warning admonition block', async () => {
      mockProcessDocMarkdown.mockReturnValue(
        '<div class="admonition admonition-warning"><p>This is a warning</p></div>'
      );

      const { container } = render(<ServiceDocPanel {...defaultProps} />);

      await waitFor(() => {
        expect(
          container.querySelector('.admonition.admonition-warning')
        ).toBeInTheDocument();
      });
    });

    it('should pass fetched markdown through processDocMarkdown', async () => {
      mockFetchMarkdownFile.mockResolvedValue('$$note\nsome note\n$$');

      render(<ServiceDocPanel {...defaultProps} />);

      await waitFor(() => {
        expect(mockProcessDocMarkdown).toHaveBeenCalledWith(
          '$$note\nsome note\n$$'
        );
      });
    });

    it('should render section docs, requirements and the focused field docs for a connection field', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        [
          '# Snowflake',
          '## Requirements',
          'Grant metadata privileges.',
          '## Connection Details',
          '$$section',
          '### Database $(id="database")',
          'Database guidance.',
          '$$',
          '$$section',
          '### Warehouse $(id="warehouse")',
          'Warehouse guidance.',
          '$$',
        ].join('\n')
      );

      const { container } = render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          activeField="root/database"
        />
      );

      await waitFor(() => {
        expect(
          container.querySelector('.focused-service-docs-intro')
        ).toHaveTextContent('message.connection-doc-title');
        expect(
          container.querySelector('.focused-service-docs-intro')
        ).toHaveTextContent('message.connection-doc-description');
        expect(mockProcessDocMarkdown).toHaveBeenCalledWith(
          expect.stringContaining('Grant metadata privileges.')
        );
        expect(mockProcessDocMarkdown).toHaveBeenCalledWith(
          expect.stringContaining('Database guidance.')
        );
        expect(mockProcessDocMarkdown).not.toHaveBeenCalledWith(
          expect.stringContaining('Warehouse guidance.')
        );
      });
    });

    it('should render full requirements on focused docs landing state', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        [
          '# Snowflake',
          '## Requirements',
          'Grant metadata privileges.',
          '$$note',
          'Use Snowflake 8.0.0 and up.',
          '$$',
          '### Usage & Lineage',
          'Grant lineage privileges.',
          '### Profiler & Data Quality',
          'Grant profiler privileges.',
          '## Connection Details',
          '$$section',
          '### Database $(id="database")',
          'Database guidance.',
          '$$',
        ].join('\n')
      );

      render(<ServiceDocPanel {...defaultProps} focusedMode />);

      await waitFor(() => {
        expect(mockProcessDocMarkdown).toHaveBeenCalledWith(
          expect.stringContaining('### label.metadata')
        );
        expect(mockProcessDocMarkdown).toHaveBeenCalledWith(
          expect.stringContaining('Grant metadata privileges.')
        );
        expect(mockProcessDocMarkdown).toHaveBeenCalledWith(
          expect.stringContaining('$$note\nUse Snowflake 8.0.0 and up.\n$$')
        );
        expect(mockProcessDocMarkdown).toHaveBeenCalledWith(
          expect.stringContaining('### label.lineage')
        );
        expect(mockProcessDocMarkdown).toHaveBeenCalledWith(
          expect.stringContaining('Grant lineage privileges.')
        );
        expect(mockProcessDocMarkdown).toHaveBeenCalledWith(
          expect.stringContaining('### label.profiler')
        );
        expect(mockProcessDocMarkdown).toHaveBeenCalledWith(
          expect.stringContaining('Grant profiler privileges.')
        );
        expect(mockProcessDocMarkdown).not.toHaveBeenCalledWith(
          expect.stringContaining('Database guidance.')
        );
      });
    });

    it('should show the identity section docs for the service name focused field', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        [
          '# Snowflake',
          '## Requirements',
          'Grant metadata privileges.',
          '## Connection Details',
          '$$section',
          '### Database $(id="database")',
          'Database guidance.',
          '$$',
        ].join('\n')
      );

      render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          activeField="serviceName"
        />
      );

      await waitFor(() => {
        expect(
          screen.getByText('message.identity-doc-title')
        ).toBeInTheDocument();
        expect(
          screen.getByText('message.identity-doc-description')
        ).toBeInTheDocument();
        expect(mockProcessDocMarkdown).not.toHaveBeenCalledWith(
          expect.stringContaining('Grant metadata privileges.')
        );
        expect(mockProcessDocMarkdown).not.toHaveBeenCalledWith(
          expect.stringContaining('Database guidance.')
        );
      });
    });

    it('should show section docs without synthesizing field docs when a focused field has no matching docs section', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        [
          '# Salesforce',
          '## Requirements',
          'Grant metadata privileges.',
          '## Connection Details',
          '$$section',
          '### Username $(id="username")',
          'Username guidance.',
          '$$',
        ].join('\n')
      );

      const { container } = render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          activeField="root/account"
        />
      );

      await waitFor(() => {
        expect(
          container.querySelector('.focused-service-docs-intro')
        ).toHaveTextContent('message.connection-doc-title');
        expect(
          container.querySelector('.focused-service-docs-field-markdown')
        ).not.toBeInTheDocument();
        expect(mockProcessDocMarkdown).toHaveBeenCalledWith(
          expect.stringContaining('Grant metadata privileges.')
        );
        expect(mockProcessDocMarkdown).not.toHaveBeenCalledWith(
          expect.stringContaining('Username guidance.')
        );
      });
    });

    it('should ignore schema field metadata and keep the section docs when a focused field has no matching docs section', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        [
          '# Salesforce',
          '## Requirements',
          'Grant metadata privileges.',
          '## Connection Details',
          '$$section',
          '### Username $(id="username")',
          'Username guidance.',
          '$$',
        ].join('\n')
      );

      render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          activeField="root/account"
          activeFieldMeta={{
            title: 'Account Name',
            description: 'The Snowflake account identifier.',
          }}
        />
      );

      await waitFor(() => {
        expect(screen.queryByText('Account Name')).not.toBeInTheDocument();
        expect(
          screen.queryByText('The Snowflake account identifier.')
        ).not.toBeInTheDocument();
        expect(
          screen.getByText('message.connection-doc-title')
        ).toBeInTheDocument();
      });
    });

    it('should show scope section docs without requirements for a scope field', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        [
          '# MySQL',
          '## Requirements',
          'Grant metadata privileges.',
          '## Connection Details',
          '$$section',
          '### Database Filter Pattern $(id="databaseFilterPattern")',
          'Database filter pattern guidance.',
          '$$',
        ].join('\n')
      );

      render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          activeField="root/databaseFilterPattern"
        />
      );

      await waitFor(() => {
        expect(screen.getByText('message.scope-doc-title')).toBeInTheDocument();
        expect(mockProcessDocMarkdown).toHaveBeenCalledWith(
          expect.stringContaining('Database filter pattern guidance.')
        );
        expect(mockProcessDocMarkdown).not.toHaveBeenCalledWith(
          expect.stringContaining('Grant metadata privileges.')
        );
      });
    });

    it('should show the auth section docs with guidance cards for the authType field', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        [
          '# Snowflake',
          '## Connection Details',
          '$$section',
          '### Password $(id="password")',
          'Password guidance.',
          '$$',
          '$$section',
          '### Private Key $(id="privateKey")',
          'Private key guidance.',
          '$$',
        ].join('\n')
      );

      const { container } = render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          activeField="root/authType"
        />
      );

      await waitFor(() => {
        expect(
          screen.getByText('message.authentication-doc-title')
        ).toBeInTheDocument();
        expect(
          container.querySelector('.focused-doc-auth-grid')
        ).toBeInTheDocument();
        expect(mockProcessDocMarkdown).toHaveBeenCalledWith(
          expect.stringContaining('Password guidance.')
        );
      });
    });

    it('should show guidance cards for any auth field when the connector offers password and key pair', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        [
          '# Snowflake',
          '## Connection Details',
          '$$section',
          '### Password $(id="password")',
          'Password guidance.',
          '$$',
          '$$section',
          '### Private Key $(id="privateKey")',
          'Private key guidance.',
          '$$',
        ].join('\n')
      );

      const { container } = render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          activeField="root/authType/password"
        />
      );

      await waitFor(() => {
        expect(
          container.querySelector('.focused-doc-auth-grid')
        ).toBeInTheDocument();
        expect(
          screen.getByText('message.password-auth-doc-description')
        ).toBeInTheDocument();
        expect(
          screen.getByText('message.key-pair-auth-doc-description')
        ).toBeInTheDocument();
        expect(mockProcessDocMarkdown).toHaveBeenCalledWith(
          expect.stringContaining('Password guidance.')
        );
      });
    });

    it('should not show guidance cards when the connector has no key-pair option', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        [
          '# Mysql',
          '## Connection Details',
          '$$section',
          '### Password $(id="password")',
          'Password guidance.',
          '$$',
        ].join('\n')
      );

      const { container } = render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          activeField="root/authType"
        />
      );

      await waitFor(() => {
        expect(
          screen.getByText('message.authentication-doc-title')
        ).toBeInTheDocument();
        expect(
          container.querySelector('.focused-doc-auth-grid')
        ).not.toBeInTheDocument();
      });
    });

    it('should show the auth section docs without guidance cards for other auth fields when key pair is unavailable', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        [
          '# Snowflake',
          '## Connection Details',
          '$$section',
          '### Password $(id="password")',
          'Password guidance.',
          '$$',
        ].join('\n')
      );

      const { container } = render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          activeField="root/password"
        />
      );

      await waitFor(() => {
        expect(
          screen.getByText('message.authentication-doc-title')
        ).toBeInTheDocument();
        expect(
          container.querySelector('.focused-doc-auth-grid')
        ).not.toBeInTheDocument();
        expect(mockProcessDocMarkdown).toHaveBeenCalledWith(
          expect.stringContaining('Password guidance.')
        );
      });
    });

    it('should show advanced section docs without requirements for a lineage field', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        [
          '# Snowflake',
          '## Requirements',
          'Grant metadata privileges.',
          '### Usage & Lineage',
          'Lineage guidance.',
        ].join('\n')
      );

      render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          activeField="root/useAccessHistory"
        />
      );

      await waitFor(() => {
        expect(
          screen.getByText('message.advanced-doc-title')
        ).toBeInTheDocument();
        expect(
          screen.getByText('message.advanced-doc-description')
        ).toBeInTheDocument();
        expect(mockProcessDocMarkdown).toHaveBeenCalledWith(
          expect.stringContaining('Lineage guidance.')
        );
        expect(mockProcessDocMarkdown).not.toHaveBeenCalledWith(
          expect.stringContaining('Grant metadata privileges.')
        );
      });
    });

    it('should show the identity section docs for the service description focused field', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        ['# Snowflake', '## Requirements', 'Grant metadata privileges.'].join(
          '\n'
        )
      );

      render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          activeField="serviceDescription"
        />
      );

      await waitFor(() => {
        expect(
          screen.getByText('message.identity-doc-title')
        ).toBeInTheDocument();
        expect(mockProcessDocMarkdown).not.toHaveBeenCalledWith(
          expect.stringContaining('Grant metadata privileges.')
        );
      });
    });

    it('should render the requirements block before the focused field docs', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        [
          '# Snowflake',
          '## Requirements',
          'Grant metadata privileges.',
          '## Connection Details',
          '$$section',
          '### Database $(id="database")',
          'Database guidance.',
          '$$',
        ].join('\n')
      );

      const { container } = render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          activeField="root/database"
        />
      );

      await waitFor(() => {
        const requirementsBlock = container.querySelector(
          '.focused-service-docs-section'
        );
        const fieldBlock = container.querySelector(
          '.focused-service-docs-field-markdown'
        );

        expect(requirementsBlock).toBeInTheDocument();
        expect(fieldBlock).toBeInTheDocument();
        expect(
          requirementsBlock &&
            fieldBlock &&
            requirementsBlock.compareDocumentPosition(fieldBlock) &
              Node.DOCUMENT_POSITION_FOLLOWING
        ).toBeTruthy();
      });
    });

    it('should not render requirements for the authType focused field even when the markdown has them', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        [
          '# Snowflake',
          '## Requirements',
          'Grant metadata privileges.',
          '## Connection Details',
          '$$section',
          '### Password $(id="password")',
          'Password guidance.',
          '$$',
        ].join('\n')
      );

      const { container } = render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          activeField="root/authType"
        />
      );

      await waitFor(() => {
        expect(
          screen.getByText('message.authentication-doc-title')
        ).toBeInTheDocument();
        expect(
          container.querySelector('.focused-service-docs-section')
        ).not.toBeInTheDocument();
        expect(mockProcessDocMarkdown).not.toHaveBeenCalledWith(
          expect.stringContaining('Grant metadata privileges.')
        );
      });
    });

    it('should keep the legacy field-title docs for workflow pages', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        [
          '# Metadata Workflow',
          '$$section',
          '### Enable Debug Log $(id="enableDebugLog")',
          'Debug log guidance.',
          '$$',
        ].join('\n')
      );

      render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          isWorkflow
          activeField="root/enableDebugLog"
          workflowType={PipelineType.Metadata}
        />
      );

      await waitFor(() => {
        expect(screen.getByText('Enable Debug Log')).toBeInTheDocument();
        expect(
          screen.queryByText('message.connection-doc-title')
        ).not.toBeInTheDocument();
        expect(mockProcessDocMarkdown).toHaveBeenCalledWith(
          expect.stringContaining('Debug log guidance.')
        );
      });
    });

    it('should fall back to the field schema metadata when the workflow markdown documents no such field', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        [
          '# Metadata Workflow',
          '$$section',
          '### Enable Debug Log $(id="enableDebugLog")',
          'Debug log guidance.',
          '$$',
        ].join('\n')
      );

      render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          isWorkflow
          activeField="root/ownerConfig/database"
          activeFieldMeta={{
            title: 'Database',
            description: 'Owner for database entities.',
          }}
          workflowType={PipelineType.Metadata}
        />
      );

      await waitFor(() => {
        expect(screen.getByText('Database')).toBeInTheDocument();
        expect(
          screen.getByText('Owner for database entities.')
        ).toBeInTheDocument();
      });
    });

    it('should prefer the curated workflow markdown over the field schema metadata', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        [
          '# Metadata Workflow',
          '$$section',
          '### Database Filter Pattern $(id="databaseFilterPattern")',
          'Include and exclude regex guidance with examples.',
          '$$',
        ].join('\n')
      );

      render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          isWorkflow
          activeField="root/databaseFilterPattern"
          activeFieldMeta={{
            title: 'Database Filter Pattern',
            description: 'Regex to only include/exclude databases.',
          }}
          workflowType={PipelineType.Metadata}
        />
      );

      await waitFor(() => {
        expect(mockProcessDocMarkdown).toHaveBeenCalledWith(
          expect.stringContaining('Include and exclude regex guidance')
        );
        expect(
          screen.queryByText('Regex to only include/exclude databases.')
        ).not.toBeInTheDocument();
      });
    });
  });

  describe('Focused Doc Eyebrow', () => {
    it('should show the Scope & Options eyebrow for a scope field with no matching docs section', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        [
          '# MySQL',
          '## Connection Details',
          '$$section',
          '### Host Port $(id="hostPort")',
          'Host port guidance.',
          '$$',
        ].join('\n')
      );

      const { container } = render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          activeField="root/databaseFilterPattern"
        />
      );

      await waitFor(() => {
        expect(
          container.querySelector('.focused-service-docs-eyebrow')
        ).toHaveTextContent('label.scope-and-option-plural');
      });
    });

    it('should show the Scope & Options eyebrow for a scope field with a matching docs section', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        [
          '# MySQL',
          '## Connection Details',
          '$$section',
          '### Database Filter Pattern $(id="databaseFilterPattern")',
          'Database filter pattern guidance.',
          '$$',
        ].join('\n')
      );

      const { container } = render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          activeField="root/databaseFilterPattern"
        />
      );

      await waitFor(() => {
        expect(
          container.querySelector('.focused-service-docs-eyebrow')
        ).toHaveTextContent('label.scope-and-option-plural');
      });
    });

    it('should still show the Connection eyebrow for a plain connection field', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        [
          '# MySQL',
          '## Connection Details',
          '$$section',
          '### Host Port $(id="hostPort")',
          'Host port guidance.',
          '$$',
        ].join('\n')
      );

      const { container } = render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          activeField="root/hostPort"
        />
      );

      await waitFor(() => {
        expect(
          container.querySelector('.focused-service-docs-eyebrow')
        ).toHaveTextContent('label.connection');
      });
    });

    it('should still show the Advanced Config eyebrow for a lineage field', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        ['# MySQL', '### Usage & Lineage', 'Lineage guidance.'].join('\n')
      );

      const { container } = render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          activeField="root/useAccessHistory"
        />
      );

      await waitFor(() => {
        expect(
          container.querySelector('.focused-service-docs-eyebrow')
        ).toHaveTextContent('label.advanced-config');
      });
    });

    it('should prioritize activeFieldMeta.section over the field-name heuristic', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        [
          '# BigQuery',
          '## Connection Details',
          '$$section',
          '### Usage Location $(id="usageLocation")',
          'Usage location guidance.',
          '$$',
        ].join('\n')
      );

      const { container } = render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          activeField="root/usageLocation"
          activeFieldMeta={{ section: 'scope' }}
        />
      );

      await waitFor(() => {
        expect(
          container.querySelector('.focused-service-docs-eyebrow')
        ).toHaveTextContent('label.scope-and-option-plural');
      });
    });

    it('should use activeFieldMeta.section even when a matching docs section is absent', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        ['# BigQuery', '## Connection Details'].join('\n')
      );

      const { container } = render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          activeField="root/usageLocation"
          activeFieldMeta={{ section: 'scope' }}
        />
      );

      await waitFor(() => {
        expect(
          container.querySelector('.focused-service-docs-eyebrow')
        ).toHaveTextContent('label.scope-and-option-plural');
      });
    });
  });

  describe('Brand Name Replacement', () => {
    const originalEnv = process.env;

    afterEach(() => {
      process.env = originalEnv;
    });

    it('should replace OpenMetadata with BRAND_NAME when env var is set', async () => {
      process.env = { ...originalEnv, BRAND_NAME: 'Collate' };
      mockFetchMarkdownFile.mockResolvedValue(
        'Connect to OpenMetadata using OpenMetadata SDK'
      );

      render(<ServiceDocPanel {...defaultProps} />);

      await waitFor(() => {
        expect(mockProcessDocMarkdown).toHaveBeenCalledWith(
          'Connect to Collate using Collate SDK'
        );
      });
    });

    it('should keep OpenMetadata when BRAND_NAME env var is not set', async () => {
      process.env = { ...originalEnv };
      delete process.env.BRAND_NAME;
      mockFetchMarkdownFile.mockResolvedValue(
        'Connect to OpenMetadata using OpenMetadata SDK'
      );

      render(<ServiceDocPanel {...defaultProps} />);

      await waitFor(() => {
        expect(mockProcessDocMarkdown).toHaveBeenCalledWith(
          'Connect to OpenMetadata using OpenMetadata SDK'
        );
      });
    });

    it('should replace all occurrences of OpenMetadata with BRAND_NAME', async () => {
      process.env = { ...originalEnv, BRAND_NAME: 'MyBrand' };
      mockFetchMarkdownFile.mockResolvedValue(
        'OpenMetadata is great. Use OpenMetadata for metadata management.'
      );

      render(<ServiceDocPanel {...defaultProps} />);

      await waitFor(() => {
        expect(mockProcessDocMarkdown).toHaveBeenCalledWith(
          'MyBrand is great. Use MyBrand for metadata management.'
        );
      });
    });
  });

  describe('Field Highlighting', () => {
    it('should highlight and scroll to active field', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        '<section data-id="host"></section><section data-id="name"></section>'
      );

      const { container } = render(
        <ServiceDocPanel {...defaultProps} activeField="root/database/name" />
      );

      await waitFor(() => {
        // The section has no scrollable ancestor, so the panel falls back
        // to scrollIntoView. It uses inline: 'nearest' to avoid horizontal
        // scrolling of the shared flex container (the scroll-parent path,
        // exercised in the real layout, scrolls only that container so an open
        // react-aria field popover is not dismissed).
        expect(mockScrollIntoView).toHaveBeenCalledWith({
          block: 'center',
          behavior: 'smooth',
          inline: 'nearest',
        });
        expect(getSection(container, 'name')?.dataset.highlighted).toBe('true');
      });

      expect(mockScrollIntoView).toHaveBeenCalledTimes(1);
      expect(
        getSection(container, 'host')?.dataset.highlighted
      ).toBeUndefined();
    });

    it('should highlight without scrolling while a field listbox is open', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        '<section data-id="host"></section><section data-id="name"></section>'
      );

      const { container } = render(
        <>
          <button aria-expanded="true" aria-haspopup="listbox" type="button">
            Language
          </button>
          <ServiceDocPanel {...defaultProps} activeField="root/database/name" />
        </>
      );

      await waitFor(() => {
        expect(getSection(container, 'name')?.dataset.highlighted).toBe('true');
      });

      expect(mockScrollIntoView).not.toHaveBeenCalled();
    });

    it('should highlight without scrolling while a core combobox is open', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        '<section data-id="host"></section><section data-id="name"></section>'
      );

      const { container } = render(
        <>
          <input aria-expanded="true" aria-label="Entities" role="combobox" />
          <ServiceDocPanel {...defaultProps} activeField="root/database/name" />
        </>
      );

      await waitFor(() => {
        expect(getSection(container, 'name')?.dataset.highlighted).toBe('true');
      });

      expect(mockScrollIntoView).not.toHaveBeenCalled();
    });

    it('should highlight without scrolling while a combobox is focused, before its list opens', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        '<section data-id="host"></section><section data-id="name"></section>'
      );

      const { container, getByRole } = render(
        <>
          <input aria-expanded="false" aria-label="Entities" role="combobox" />
          <ServiceDocPanel {...defaultProps} activeField="root/database/name" />
        </>
      );
      getByRole('combobox').focus();

      await waitFor(() => {
        expect(getSection(container, 'name')?.dataset.highlighted).toBe('true');
      });

      expect(mockScrollIntoView).not.toHaveBeenCalled();
    });

    it('should stop a running page scroll while a combobox is focused', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        '<section data-id="host"></section><section data-id="name"></section>'
      );
      const page = document.createElement('div');
      Object.defineProperty(document, 'scrollingElement', {
        configurable: true,
        value: page,
      });

      const { container, getByRole } = render(
        <>
          <input aria-expanded="false" aria-label="Entities" role="combobox" />
          <ServiceDocPanel {...defaultProps} activeField="root/database/name" />
        </>
      );
      getByRole('combobox').focus();

      await waitFor(() => {
        expect(getSection(container, 'name')?.dataset.highlighted).toBe('true');
      });

      expect(mockScrollTo).toHaveBeenCalledWith({
        top: 0,
        behavior: 'instant',
      });
      expect(mockScrollTo.mock.contexts).toEqual([page]);

      Reflect.deleteProperty(document, 'scrollingElement');
    });

    describe('inside a scroll container shared with the form', () => {
      const renderInScroller = () =>
        render(
          <div ref={asScrollParent} style={{ overflowY: 'auto' }}>
            <input
              aria-expanded="false"
              aria-label="Entities"
              role="combobox"
            />
            <ServiceDocPanel
              {...defaultProps}
              activeField="root/database/name"
            />
          </div>
        );

      beforeEach(() => {
        mockFetchMarkdownFile.mockResolvedValue(
          '<section data-id="host"></section><section data-id="name"></section>'
        );
      });

      it('should smooth-scroll only that container to the active field', async () => {
        const { container } = renderInScroller();

        await waitFor(() => {
          expect(mockScrollTo).toHaveBeenCalledWith(
            expect.objectContaining({ behavior: 'smooth' })
          );
        });

        expect(getSection(container, 'name')?.dataset.highlighted).toBe('true');
        expect(mockScrollIntoView).not.toHaveBeenCalled();
      });

      it('should stop the running container scroll instead while a combobox is focused', async () => {
        const { container, getByRole } = renderInScroller();
        getByRole('combobox').focus();

        await waitFor(() => {
          expect(getSection(container, 'name')?.dataset.highlighted).toBe(
            'true'
          );
        });

        expect(mockScrollTo).toHaveBeenCalledWith({
          top: 0,
          behavior: 'instant',
        });
        expect(mockScrollTo).not.toHaveBeenCalledWith(
          expect.objectContaining({ behavior: 'smooth' })
        );
      });
    });

    it('should align the selected entity summary to the top of the panel', async () => {
      const { container } = render(
        <ServiceDocPanel
          {...defaultProps}
          activeField="root/selected-entity"
          selectedEntity={mockSelectedEntity}
        />
      );

      await waitFor(() => {
        expect(
          getSection(container, 'selected-entity')?.dataset.highlighted
        ).toBe('true');
        expect(mockScrollIntoView).toHaveBeenCalledWith({
          block: 'start',
          behavior: 'smooth',
          inline: 'nearest',
        });
      });
    });

    it('should handle Applications service type with custom field processing', async () => {
      mockGetActiveFieldNameForAppDocs.mockReturnValue('config.database');
      mockFetchMarkdownFile.mockResolvedValue(
        '<section data-id="config.database"></section>'
      );

      const { container } = render(
        <ServiceDocPanel
          activeField="root/config/database"
          serviceName="app-service"
          serviceType="Applications"
        />
      );

      await waitFor(() => {
        expect(mockGetActiveFieldNameForAppDocs).toHaveBeenCalledWith(
          'root/config/database'
        );
        expect(
          getSection(container, 'config.database')?.dataset.highlighted
        ).toBe('true');
      });
    });

    it('should clean up previous highlights before highlighting new element', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        '<section data-id="name" data-highlighted="true"></section><section data-id="host"></section>'
      );

      const { container } = render(
        <ServiceDocPanel {...defaultProps} activeField="root/database/host" />
      );

      await waitFor(() => {
        expect(getSection(container, 'name')?.dataset.highlighted).toBe(
          'false'
        );
        expect(getSection(container, 'host')?.dataset.highlighted).toBe('true');
      });
    });

    it('should highlight a field section that renders after the field is focused', async () => {
      render(
        <ServiceDocPanel {...defaultProps} activeField="root/database/name" />
      );

      await waitFor(() => {
        expect(window.requestAnimationFrame).toHaveBeenCalledTimes(1);
      });

      // The lazily loaded editor renders the section into the panel later.
      let lateSection: HTMLElement | undefined;
      await act(async () => {
        lateSection = appendSection('name');
      });

      expect(lateSection?.dataset.highlighted).toBe('true');
      expect(mockScrollIntoView).toHaveBeenCalledTimes(1);
    });

    it('should stop waiting for a section once another field is focused', async () => {
      const { rerender } = render(
        <ServiceDocPanel {...defaultProps} activeField="root/database/host" />
      );

      await waitFor(() => {
        expect(window.requestAnimationFrame).toHaveBeenCalledTimes(1);
      });

      rerender(
        <ServiceDocPanel {...defaultProps} activeField="root/database/port" />
      );

      await waitFor(() => {
        expect(window.requestAnimationFrame).toHaveBeenCalledTimes(2);
      });

      // Both sections render in one mutation. Async so the MutationObserver
      // callbacks (microtasks) run before the assertions.
      let hostSection: HTMLElement | undefined;
      let portSection: HTMLElement | undefined;
      await act(async () => {
        hostSection = appendSection('host');
        portSection = appendSection('port');
      });

      // The current field's observer fired, so the stale one would have too
      // had it not been disconnected.
      expect(portSection?.dataset.highlighted).toBe('true');
      expect(hostSection?.dataset.highlighted).toBeUndefined();
    });

    it('should handle field names with special patterns', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        '<section data-id="database"></section>'
      );

      const { container } = render(
        <ServiceDocPanel
          {...defaultProps}
          activeField="root/database/items/0"
        />
      );

      await waitFor(() => {
        expect(getSection(container, 'database')?.dataset.highlighted).toBe(
          'true'
        );
      });
    });
  });

  describe('Entity Integration', () => {
    it('should render EntitySummaryPanel when selectedEntity is provided', async () => {
      render(
        <ServiceDocPanel
          {...defaultProps}
          selectedEntity={mockSelectedEntity}
        />
      );

      await waitFor(() => {
        expect(screen.getByTestId('entity-summary-panel')).toBeInTheDocument();
      });
    });

    it('omits the entity summary block when showEntitySummary is false', async () => {
      const { container } = render(
        <ServiceDocPanel
          {...defaultProps}
          selectedEntity={mockSelectedEntity}
          showEntitySummary={false}
        />
      );

      await waitFor(() => {
        expect(container.querySelector('.service-doc-content')).not.toBeNull();
      });

      expect(screen.queryByTestId('entity-summary-panel')).toBeNull();
      expect(container.querySelector('.entity-summary-in-docs')).toBeNull();
    });

    it('should handle complete integration with entity and highlighting', async () => {
      mockGetActiveFieldNameForAppDocs.mockReturnValue('application.config');
      mockFetchMarkdownFile.mockResolvedValue(
        '<section data-id="application.config"></section>'
      );

      const { container } = render(
        <ServiceDocPanel
          activeField="root/application/config"
          selectedEntity={mockSelectedEntity}
          serviceName="custom-app"
          serviceType="Applications"
        />
      );

      await waitFor(() => {
        expect(screen.getByTestId('entity-summary-panel')).toBeInTheDocument();
        expect(container.querySelector('.service-doc-content')).not.toBeNull();
        expect(mockGetActiveFieldNameForAppDocs).toHaveBeenCalledWith(
          'root/application/config'
        );
        expect(
          getSection(container, 'application.config')?.dataset.highlighted
        ).toBe('true');
      });
    });
  });

  describe('Stale markdown responses', () => {
    // fetchRequirement runs on the same serviceName that starts empty and then
    // changes, so a superseded response must not be allowed to blank the panel.
    it('should ignore a superseded panel markdown response when switching service', async () => {
      const release: Record<string, (v: string) => void> = {};

      mockFetchMarkdownFile.mockImplementation(
        (filePath: string) =>
          new Promise<string>((resolve) => {
            release[filePath.includes('Snowflake') ? 'snowflake' : 'bigquery'] =
              resolve;
          })
      );

      const { rerender } = render(
        <ServiceDocPanel {...defaultProps} serviceName="BigQuery" />
      );
      await waitFor(() => expect(release.bigquery).toBeDefined());

      rerender(<ServiceDocPanel {...defaultProps} serviceName="Snowflake" />);
      await waitFor(() => expect(release.snowflake).toBeDefined());

      await act(async () => {
        release.snowflake('# Snowflake docs body');
      });
      await waitFor(() => {
        expect(mockProcessDocMarkdown).toHaveBeenCalledWith(
          expect.stringContaining('Snowflake docs body')
        );
      });

      mockProcessDocMarkdown.mockClear();

      // the superseded BigQuery request answers last
      await act(async () => {
        release.bigquery('# BigQuery docs body');
      });

      expect(mockProcessDocMarkdown).not.toHaveBeenCalledWith(
        expect.stringContaining('BigQuery docs body')
      );
    });
  });

  describe('Connector Docs URL', () => {
    const getDocsLink = (container: HTMLElement) =>
      container.querySelector('.focused-service-docs-link');

    it('should link to the connector own docs page', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        [
          '# Oracle',
          '## Requirements',
          '### Profiler & Data Quality',
          'More information on data quality tests <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/data-quality" target="_blank">here</a>.',
          'You can find further information on the Oracle connector in the <a href="https://docs.open-metadata.org/connectors/database/oracle" target="_blank">docs</a>.',
        ].join('\n')
      );

      const { container } = render(
        <ServiceDocPanel {...defaultProps} focusedMode serviceName="oracle" />
      );

      await waitFor(() => {
        expect(getDocsLink(container)).toHaveAttribute(
          'href',
          `${CONNECTORS_DOCS}/database/oracle`
        );
      });
    });

    it('should fall back to the connectors overview page when the markdown has no docs.open-metadata.org link', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        ['# Exasol', '## Requirements', '* Exasol >= 7.1'].join('\n')
      );

      const { container } = render(
        <ServiceDocPanel {...defaultProps} focusedMode serviceName="exasol" />
      );

      await waitFor(() => {
        expect(getDocsLink(container)).toHaveAttribute('href', CONNECTORS_DOCS);
      });
    });

    it('should match the canonical link even when its slug is hyphenated but the service name is not', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        [
          '# SapHana',
          '## Requirements',
          'More information on data quality tests <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/data-quality" target="_blank">here</a>.',
          'You can find further information on the SAP Hana connector in the <a href="https://docs.open-metadata.org/connectors/database/sap-hana" target="_blank">docs</a>.',
        ].join('\n')
      );

      const { container } = render(
        <ServiceDocPanel {...defaultProps} focusedMode serviceName="SapHana" />
      );

      await waitFor(() => {
        expect(getDocsLink(container)).toHaveAttribute(
          'href',
          `${CONNECTORS_DOCS}/database/sap-hana`
        );
      });
    });

    it('should fall back to the connectors overview page rather than a connectors/ingestion workflow page', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        [
          '# MockConnector',
          '## Requirements',
          'See <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/usage" target="_blank">here</a>.',
        ].join('\n')
      );

      const { container } = render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          serviceName="mock-connector"
        />
      );

      await waitFor(() => {
        expect(getDocsLink(container)).toHaveAttribute('href', CONNECTORS_DOCS);
      });
    });

    it('should resolve the connector docs from the connector markdown, not the workflow markdown', async () => {
      mockFetchMarkdownFile.mockImplementation((filePath: string) =>
        Promise.resolve(
          filePath.includes('/workflows/')
            ? 'Checkout <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/metadata/filter-patterns/database">this</a>.'
            : 'See the <a href="https://docs.open-metadata.org/connectors/database/bigquery">docs</a>.'
        )
      );

      const { container } = render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          isWorkflow
          serviceName="BigQuery"
          workflowType={PipelineType.Metadata}
        />
      );

      await waitFor(() => {
        expect(getDocsLink(container)).toHaveAttribute(
          'href',
          `${CONNECTORS_DOCS}/database/bigquery`
        );
      });
    });

    // A connector file that does not exist is served as the SPA's index.html
    // with a 200, so the guard is on the content and not on a rejection.
    // The host pages render once with no service loaded, so the panel is first
    // mounted with an empty serviceName. That path names no connector and must
    // not be requested at all.
    it('should not request a connector file while no service is loaded', async () => {
      mockFetchMarkdownFile.mockResolvedValue('# Metadata');

      render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          isWorkflow
          serviceName=""
          workflowType={PipelineType.Metadata}
        />
      );

      await waitFor(() => {
        expect(mockFetchMarkdownFile).toHaveBeenCalled();
      });

      expect(mockFetchMarkdownFile).not.toHaveBeenCalledWith(
        expect.stringMatching(/\/\.md$/)
      );
    });

    // Navigating between two services reuses the component, so serviceName can
    // change without a remount and the first response can land last.
    it('should ignore a superseded connector response when switching service', async () => {
      const release: Record<string, (v: string) => void> = {};
      const link = (slug: string) =>
        `See the <a href="https://docs.open-metadata.org/connectors/database/${slug}">docs</a>.`;

      mockFetchMarkdownFile.mockImplementation((filePath: string) => {
        if (filePath.includes('/workflows/')) {
          return Promise.resolve('# Metadata');
        }

        return new Promise<string>((resolve) => {
          release[filePath.includes('Snowflake') ? 'snowflake' : 'bigquery'] =
            resolve;
        });
      });

      const { container, rerender } = render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          isWorkflow
          serviceName="BigQuery"
          workflowType={PipelineType.Metadata}
        />
      );

      await waitFor(() => expect(release.bigquery).toBeDefined());

      rerender(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          isWorkflow
          serviceName="Snowflake"
          workflowType={PipelineType.Metadata}
        />
      );

      await waitFor(() => expect(release.snowflake).toBeDefined());

      // the newer service answers first
      await act(async () => {
        release.snowflake(link('snowflake'));
      });

      await waitFor(() => {
        expect(getDocsLink(container)).toHaveAttribute(
          'href',
          `${CONNECTORS_DOCS}/database/snowflake`
        );
      });

      // the superseded BigQuery request now answers last
      await act(async () => {
        release.bigquery(link('bigquery'));
      });

      expect(getDocsLink(container)).toHaveAttribute(
        'href',
        `${CONNECTORS_DOCS}/database/snowflake`
      );
    });

    it('should fall back to the connectors overview page when the connector markdown is unavailable in workflow mode', async () => {
      mockFetchMarkdownFile.mockImplementation((filePath: string) =>
        Promise.resolve(
          filePath.includes('/workflows/')
            ? 'Checkout <a href="https://docs.open-metadata.org/connectors/ingestion/workflows/metadata/filter-patterns/database">this</a>.'
            : '<!doctype html><html><body><div id="root"></div></body></html>'
        )
      );

      const { container } = render(
        <ServiceDocPanel
          {...defaultProps}
          focusedMode
          isWorkflow
          serviceName="BigQuery"
          workflowType={PipelineType.Metadata}
        />
      );

      await waitFor(() => {
        expect(getDocsLink(container)).toHaveAttribute('href', CONNECTORS_DOCS);
      });
    });
  });

  describe('Props Updates', () => {
    it('should refetch content when serviceName changes', async () => {
      const { rerender } = render(<ServiceDocPanel {...defaultProps} />);

      await waitFor(() => {
        expect(mockFetchMarkdownFile).toHaveBeenCalledTimes(1);
      });

      rerender(<ServiceDocPanel {...defaultProps} serviceName="postgres" />);

      await waitFor(() => {
        expect(mockFetchMarkdownFile).toHaveBeenCalledTimes(2);
        expect(mockFetchMarkdownFile).toHaveBeenLastCalledWith(
          'en-US/DatabaseService/postgres.md'
        );
      });
    });

    it('should update highlighting when activeField changes', async () => {
      mockFetchMarkdownFile.mockResolvedValue(
        '<section data-id="field1"></section><section data-id="field2"></section>'
      );

      const { container, rerender } = render(
        <ServiceDocPanel {...defaultProps} activeField="root/field1" />
      );

      await waitFor(() => {
        expect(getSection(container, 'field1')?.dataset.highlighted).toBe(
          'true'
        );
      });

      rerender(<ServiceDocPanel {...defaultProps} activeField="root/field2" />);

      await waitFor(() => {
        expect(getSection(container, 'field2')?.dataset.highlighted).toBe(
          'true'
        );
        expect(getSection(container, 'field1')?.dataset.highlighted).toBe(
          'false'
        );
      });
    });
  });
});

describe('CodeBlockComponent', () => {
  const mockWriteText = jest.fn().mockResolvedValue(undefined);

  const mockNode = {
    textContent: 'SELECT * FROM table;',
  } as unknown as NodeViewProps['node'];

  const mockNodeViewProps = {
    node: mockNode,
  } as unknown as NodeViewProps;

  beforeEach(() => {
    jest.clearAllMocks();
    Object.defineProperty(navigator, 'clipboard', {
      value: { writeText: mockWriteText },
      writable: true,
    });
    Object.defineProperty(window, 'isSecureContext', {
      value: true,
      writable: true,
      configurable: true,
    });
  });

  it('should render the copy button', () => {
    render(<CodeBlockComponent {...mockNodeViewProps} />);

    expect(screen.getByTestId('code-block-copy-icon')).toBeInTheDocument();
  });

  it('should copy node text content to clipboard on click', async () => {
    render(<CodeBlockComponent {...mockNodeViewProps} />);

    fireEvent.click(screen.getByTestId('code-block-copy-icon'));

    await waitFor(() => {
      expect(mockWriteText).toHaveBeenCalledWith('SELECT * FROM table;');
    });
  });

  it('should show the copied state after clicking copy', async () => {
    render(<CodeBlockComponent {...mockNodeViewProps} />);

    fireEvent.click(screen.getByTestId('code-block-copy-icon'));

    await waitFor(() => {
      expect(screen.getByTestId('code-block-copy-icon').className).toContain(
        'tw:bg-success-solid'
      );
    });
  });

  it('should remain in copied state after rapid clicks', async () => {
    render(<CodeBlockComponent {...mockNodeViewProps} />);

    fireEvent.click(screen.getByTestId('code-block-copy-icon'));

    await waitFor(() => {
      expect(mockWriteText).toHaveBeenCalledTimes(1);
    });

    fireEvent.click(screen.getByTestId('code-block-copy-icon'));

    await waitFor(() => {
      expect(mockWriteText).toHaveBeenCalledTimes(2);
    });

    expect(screen.getByTestId('code-block-copy-icon').className).toContain(
      'tw:bg-success-solid'
    );
  });
});
