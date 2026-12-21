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
  ArrowUpRight,
  BookOpen01,
  Key01,
  Lock01,
} from '@openmetadata/ui-core-components/icons';
import { TFunction } from 'i18next';
import { first, last, noop, startCase } from 'lodash';
import {
  FC,
  lazy,
  ReactNode,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { CONNECTORS_DOCS } from '../../../constants/docs.constants';
import {
  ENDS_WITH_NUMBER_REGEX,
  ONEOF_ANYOF_ALLOF_REGEX,
} from '../../../constants/regex.constants';
import { OPTIONAL_SCOPE_PROPERTIES } from '../../../constants/ServiceType.constant';
import { PipelineType } from '../../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { fetchMarkdownFile } from '../../../rest/miscAPI';
import { getServiceLogo } from '../../../utils/EntityDisplayUtils';
import { languageMap } from '../../../utils/i18next/i18nextUtil';
import { SupportedLocales } from '../../../utils/i18next/LocalUtil.interface';
import { ConnectionFieldSection } from '../../../utils/ServiceConnectionUtils';
import { getActiveFieldNameForAppDocs } from '../../../utils/ServicePureUtils';
import { processDocMarkdown } from '../../../utils/ServiceUtils';
import withSuspenseFallback from '../../AppRouter/withSuspenseFallback';
import { SearchedDataProps } from '../../SearchedData/SearchedData.interface';
import Loader from '../Loader/Loader';
import RichTextEditorPreviewerV1 from '../RichTextEditor/RichTextEditorPreviewerV1';
import './service-doc-panel.less';
const EntitySummaryPanel = withSuspenseFallback(
  lazy(
    () =>
      import('../../Explore/EntitySummaryPanel/EntitySummaryPanel.component')
  )
);
interface ServiceDocPanelProp {
  serviceName: string;
  serviceType: string;
  activeField?: string;
  activeFieldMeta?: {
    title?: string;
    description?: string;
    section?: ConnectionFieldSection;
  };
  focusedMode?: boolean;
  isWorkflow?: boolean;
  workflowType?: PipelineType;
  selectedEntity?: SearchedDataProps['data'][number]['_source'];
  /** Renders the selected-entity summary block above the docs (default true). */
  showEntitySummary?: boolean;
}

const supportedLocales = Object.values(SupportedLocales) as string[];
const AUTH_FIELD_NAMES = new Set([
  'authType',
  'password',
  'privateKey',
  'snowflakePrivatekeyPassphrase',
  'passphrase',
  'token',
  'apiKey',
  'secretKey',
  'clientSecret',
  'consumerSecret',
  'securityToken',
]);
const NESTED_FOCUS_FIELDS = new Set([
  'connectionOptions',
  'connectionArguments',
  'policyAgentConfig',
]);
const LINEAGE_FIELDS = new Set(['useAccessHistory', 'accessHistoryChunkSize']);

const SECTION_EYEBROW_LABELS: Record<ConnectionFieldSection, string> = {
  connection: 'label.connection',
  authentication: 'label.authentication',
  scope: 'label.scope-and-option-plural',
  advanced: 'label.advanced-config',
};

type FocusedSection = ConnectionFieldSection | 'identity';

const SECTION_DOC_COPY: Record<
  FocusedSection,
  { eyebrow: string; title: string; description: string }
> = {
  identity: {
    eyebrow: 'label.service-name',
    title: 'message.identity-doc-title',
    description: 'message.identity-doc-description',
  },
  connection: {
    eyebrow: 'label.connection',
    title: 'message.connection-doc-title',
    description: 'message.connection-doc-description',
  },
  authentication: {
    eyebrow: 'label.authentication',
    title: 'message.authentication-doc-title',
    description: 'message.authentication-doc-description',
  },
  scope: {
    eyebrow: 'label.scope-and-option-plural',
    title: 'message.scope-doc-title',
    description: 'message.scope-doc-description',
  },
  advanced: {
    eyebrow: 'label.advanced-config',
    title: 'message.advanced-doc-title',
    description: 'message.advanced-doc-description',
  },
};

const IDENTITY_FIELD_NAMES = new Set(['serviceName', 'serviceDescription']);

const resolveFocusedSection = (
  fieldName?: string,
  metaSection?: ConnectionFieldSection,
  isWorkflow?: boolean
): FocusedSection | undefined => {
  let section: FocusedSection | undefined;
  if (fieldName && !isWorkflow) {
    if (IDENTITY_FIELD_NAMES.has(fieldName)) {
      section = 'identity';
    } else if (metaSection) {
      section = metaSection;
    } else if (AUTH_FIELD_NAMES.has(fieldName)) {
      section = 'authentication';
    } else if (LINEAGE_FIELDS.has(fieldName)) {
      section = 'advanced';
    } else if (OPTIONAL_SCOPE_PROPERTIES.has(fieldName)) {
      section = 'scope';
    } else {
      section = 'connection';
    }
  }

  return section;
};

const getSectionEyebrow = (
  fieldName: string | undefined,
  isWorkflow: boolean | undefined,
  t: TFunction,
  resolvedSection?: ConnectionFieldSection
): string => {
  let eyebrow = t('label.connection');
  if (resolvedSection) {
    eyebrow = t(SECTION_EYEBROW_LABELS[resolvedSection]);
  } else if (fieldName && LINEAGE_FIELDS.has(fieldName)) {
    eyebrow = t('label.advanced-config');
  } else if (fieldName && OPTIONAL_SCOPE_PROPERTIES.has(fieldName)) {
    eyebrow = t('label.scope-and-option-plural');
  } else if (isWorkflow) {
    eyebrow = t('label.configuration');
  }

  return eyebrow;
};

interface FocusedDocDetails {
  eyebrow: string;
  title: string;
  description: string;
  markdown: string;
  showRequirements: boolean;
  beforeRequirements?: ReactNode;
}

interface RequirementLabels {
  autoClassification: string;
  lineage: string;
  metadata: string;
  profiler: string;
}

// A field whose popup is open, or focused and about to open it as the user
// types. Core Select/ComboBox inputs carry role="combobox" with no aria-haspopup.
const POPUP_FIELD =
  '[aria-haspopup="listbox"][aria-expanded="true"], [role="combobox"][aria-expanded="true"], ' +
  '[aria-haspopup="listbox"]:focus, [role="combobox"]:focus';

const getScrollParent = (node: HTMLElement | null): HTMLElement | null => {
  let parent = node?.parentElement ?? null;
  while (parent) {
    const { overflowY } = window.getComputedStyle(parent);
    if (
      /(auto|scroll|overlay)/.test(overflowY) &&
      parent.scrollHeight > parent.clientHeight
    ) {
      return parent;
    }
    parent = parent.parentElement;
  }

  return null;
};

/**
 * Scrolls the doc panel's own scroll container to reveal the active field's
 * documentation. We deliberately avoid `Element.scrollIntoView`, which scrolls
 * *every* scrollable ancestor: on this layout that includes the flex container
 * shared with the form, and scrolling a container that holds an open field
 * popover makes react-aria dismiss it (overlays close when a trigger ancestor
 * scrolls). Scrolling only the nearest scroll parent keeps the popover open.
 * When the doc panel is not its own scroller, that parent is the container
 * shared with the form (e.g. app configuration), so the scroll is skipped
 * while a popup field there is open or focused, and a smooth scroll still
 * running from an earlier field is stopped: focus comes before the popup
 * opens, so a scroll started or still running then would close it.
 */
const scrollDocElementIntoView = (
  element: HTMLElement,
  alignToStart: boolean
): void => {
  const scrollParent = getScrollParent(element);
  if ((scrollParent ?? document).querySelector(POPUP_FIELD)) {
    // With no scroll parent, the running scroll is scrollIntoView's on the page.
    const scroller = scrollParent ?? document.scrollingElement;
    scroller?.scrollTo({ top: scroller.scrollTop, behavior: 'instant' });

    return;
  }

  if (!scrollParent) {
    element.scrollIntoView({
      block: alignToStart ? 'start' : 'center',
      behavior: 'smooth',
      inline: 'nearest',
    });

    return;
  }

  const containerRect = scrollParent.getBoundingClientRect();
  const elementRect = element.getBoundingClientRect();
  const relativeTop = elementRect.top - containerRect.top;
  const delta = alignToStart
    ? relativeTop
    : relativeTop - scrollParent.clientHeight / 2 + elementRect.height / 2;

  scrollParent.scrollTo({
    top: scrollParent.scrollTop + delta,
    behavior: 'smooth',
  });
};

const getSupportedLanguage = (language: string): SupportedLocales => {
  if (supportedLocales.includes(language)) {
    return language as SupportedLocales;
  }

  return languageMap[language.split('-')[0]] ?? SupportedLocales.English;
};

/** Folder the docs tree files a service type under — `Api` lives at `ApiEntity`. */
const getDocsServiceType = (serviceType: string) =>
  serviceType === 'Api' ? 'ApiEntity' : serviceType;

const isUsableMarkdown = (content: string) => {
  const trimmedContent = content.trimStart().toLowerCase();

  return (
    Boolean(trimmedContent) &&
    !trimmedContent.startsWith('<!--') &&
    !trimmedContent.startsWith('<!doctype') &&
    !trimmedContent.startsWith('<html')
  );
};

const getSettledMarkdown = (result: PromiseSettledResult<string>): string =>
  result.status === 'fulfilled' && isUsableMarkdown(result.value)
    ? result.value
    : '';

const extractRequirementsMarkdown = (content: string): string => {
  const startIndex = content.search(/^## Requirements\b/m);
  if (startIndex < 0) {
    return '';
  }

  const fromRequirements = content.slice(startIndex);
  const nextHeadingIndex = fromRequirements.slice(1).search(/\n##\s/);

  return (
    nextHeadingIndex < 0
      ? fromRequirements
      : fromRequirements.slice(0, nextHeadingIndex + 1)
  ).trim();
};

const stripMarkdownScaffold = (content: string): string =>
  content
    .replace(/^\$\$section\s*$/gm, '')
    .replace(/^\$\$\s*$/gm, '')
    .replace(/\s*\$\(id="[^"]+"\)/g, '')
    .trim();

const stripRequirementMarkdownScaffold = (content: string): string =>
  content.replace(/\s*\$\(id="[^"]+"\)/g, '').trim();

const extractFocusedRequirementsMarkdown = (
  content: string,
  labels: RequirementLabels
): string => {
  const requirementsMarkdown = extractRequirementsMarkdown(content);
  const body = stripRequirementMarkdownScaffold(
    requirementsMarkdown.replace(/^## Requirements\s*/m, '')
  );

  if (!body) {
    return '';
  }

  const firstSubHeadingIndex = body.search(/^###\s/m);
  const markdownWithMetadataHeading =
    firstSubHeadingIndex > 0
      ? [
          `### ${labels.metadata}`,
          body.slice(0, firstSubHeadingIndex).trim(),
          body.slice(firstSubHeadingIndex).trim(),
        ].join('\n\n')
      : body;

  return markdownWithMetadataHeading
    .replace(/^### Usage & Lineage\b/gm, `### ${labels.lineage}`)
    .replace(/^### Profiler & Data Quality\b/gm, `### ${labels.profiler}`)
    .replace(/^### Auto Classification\b/gm, `### ${labels.autoClassification}`)
    .trim();
};

const extractHeadingSection = (
  content: string,
  heading: string,
  level: number
): string => {
  const escapedHeading = heading.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const startIndex = content.search(
    new RegExp(`^#{${level}}\\s+${escapedHeading}\\b`, 'm')
  );

  if (startIndex < 0) {
    return '';
  }

  const section = content.slice(startIndex);
  const nextHeadingIndex = section
    .slice(1)
    .search(new RegExp(`\\n#{1,${level}}\\s`));

  return stripMarkdownScaffold(
    (nextHeadingIndex < 0
      ? section
      : section.slice(0, nextHeadingIndex + 1)
    ).trim()
  );
};

const extractSectionById = (content: string, fieldName: string): string => {
  const section = content
    .split('$$section')
    .slice(1)
    .map((block) => `$$section${block}`)
    .find((block) => block.includes(`$(id="${fieldName}")`));

  return section?.trim() ?? '';
};

const getFocusedFieldNames = (fieldName?: string): string[] => {
  if (!fieldName) {
    return [];
  }

  if (fieldName === 'authType') {
    return [
      'password',
      'privateKey',
      'snowflakePrivatekeyPassphrase',
      'token',
      'apiKey',
      'secretKey',
      'clientSecret',
      'consumerSecret',
      'securityToken',
    ];
  }

  return [fieldName];
};

const getFieldMarkdown = (
  markdownContent: string,
  fieldName?: string
): string => {
  if (!fieldName) {
    return '';
  }

  if (LINEAGE_FIELDS.has(fieldName)) {
    return extractHeadingSection(markdownContent, 'Usage & Lineage', 3);
  }

  return stripMarkdownScaffold(
    getFocusedFieldNames(fieldName)
      .map((name) => extractSectionById(markdownContent, name))
      .filter(Boolean)
      .join('\n\n')
  );
};

const getFocusedMarkdown = (
  markdownContent: string,
  fieldName?: string
): string => {
  const fieldMarkdown = getFieldMarkdown(markdownContent, fieldName);

  return fieldMarkdown || markdownContent;
};

const normalizeConnectorSlug = (value: string) =>
  value.replace(/[^a-z0-9]/gi, '').toLowerCase();

const getConnectorDocsUrl = (markdownContent: string, serviceName: string) => {
  const paths = [
    ...markdownContent.matchAll(
      /https:\/\/docs\.open-metadata\.org\/(?:latest\/|v[\d.x]+\/)?connectors\/([^"'\s)]+)/g
    ),
  ].map((match) => match[1]);

  const normalizedServiceName = normalizeConnectorSlug(serviceName);
  const docsPath =
    paths.find(
      (path) =>
        normalizeConnectorSlug(path.split('/').pop() ?? '') ===
        normalizedServiceName
    ) ??
    // `connectors/ingestion/**` documents a workflow, not a connector, so it
    // must never stand in for the connector's own page.
    paths.find((path) => !path.startsWith('ingestion/'));

  return docsPath ? `${CONNECTORS_DOCS}/${docsPath}` : CONNECTORS_DOCS;
};

const getMarkdownHeading = (markdown: string) =>
  markdown.match(/^#{1,6}\s+(.+)$/m)?.[1];

const stripLeadingMarkdownHeading = (markdown: string) =>
  markdown.replace(/^#{1,6}\s+.+\n?/m, '').trim();

const getServiceTypeDisplay = (serviceType: string, serviceLabel: string) =>
  serviceType.endsWith('Service')
    ? startCase(serviceType)
    : `${startCase(serviceType)} ${serviceLabel}`;

const MarkdownBlock = ({
  markdown,
  className,
}: {
  markdown: string;
  className?: string;
}) => {
  const processedMarkdown = useMemo(
    () => processDocMarkdown(markdown),
    [markdown]
  );

  if (!markdown) {
    return null;
  }

  return (
    <RichTextEditorPreviewerV1
      className={`service-doc-content focused-doc-markdown${
        className ? ` ${className}` : ''
      }`}
      enableSeeMoreVariant={false}
      extensionOptions={{
        enableAdmonitionNode: true,
        enableCodeBlockCopy: true,
        enableSectionNode: true,
      }}
      markdown={processedMarkdown}
    />
  );
};

const AuthGuidance = ({
  passwordLabel,
  keyPairLabel,
  passwordDescription,
  keyPairDescription,
}: {
  passwordLabel: string;
  keyPairLabel: string;
  passwordDescription: string;
  keyPairDescription: string;
}) => (
  <div className="focused-doc-auth-grid">
    <div className="focused-doc-auth-card focused-doc-auth-card-password">
      <div className="focused-doc-auth-title-row">
        <Lock01 size={16} />
        <span>{passwordLabel}</span>
      </div>
      <p>{passwordDescription}</p>
    </div>
    <div className="focused-doc-auth-card focused-doc-auth-card-keypair">
      <div className="focused-doc-auth-title-row">
        <Key01 size={16} />
        <span>{keyPairLabel}</span>
      </div>
      <p>{keyPairDescription}</p>
    </div>
  </div>
);

const buildSectionDocDetails = (
  section: FocusedSection,
  activeFieldMarkdown: string,
  hasAuthMethodGuidance: boolean,
  t: TFunction
): FocusedDocDetails => {
  const sectionCopy = SECTION_DOC_COPY[section];
  const showAuthGuidance =
    section === 'authentication' && hasAuthMethodGuidance;

  return {
    eyebrow: t(sectionCopy.eyebrow),
    title: t(sectionCopy.title),
    description: t(sectionCopy.description, {
      brandName: process.env.BRAND_NAME ?? 'OpenMetadata',
    }),
    markdown: section === 'identity' ? '' : activeFieldMarkdown,
    showRequirements: section === 'connection',
    beforeRequirements: showAuthGuidance ? (
      <AuthGuidance
        keyPairDescription={t('message.key-pair-auth-doc-description')}
        keyPairLabel={t('label.key-pair')}
        passwordDescription={t('message.password-auth-doc-description')}
        passwordLabel={t('label.password')}
      />
    ) : undefined,
  };
};

const buildFieldDocDetails = (
  activeFieldName: string | undefined,
  activeFieldMarkdown: string,
  activeFieldMeta: ServiceDocPanelProp['activeFieldMeta'],
  isWorkflow: boolean | undefined,
  t: TFunction
): FocusedDocDetails => {
  const fieldTitle = getMarkdownHeading(activeFieldMarkdown);
  const fieldBody = stripLeadingMarkdownHeading(activeFieldMarkdown);

  if (activeFieldName && !activeFieldMarkdown) {
    return {
      eyebrow: getSectionEyebrow(
        activeFieldName,
        isWorkflow,
        t,
        activeFieldMeta?.section
      ),
      title: activeFieldMeta?.title ?? startCase(activeFieldName),
      description:
        activeFieldMeta?.description ??
        t('message.openmetadata-docs-description'),
      markdown: '',
      showRequirements: false,
    };
  }

  const fallbackTitle = activeFieldName
    ? startCase(activeFieldName)
    : t('label.setup-guide');
  const hasFieldContent = fieldBody || fieldTitle;

  return {
    eyebrow: getSectionEyebrow(
      activeFieldName,
      isWorkflow,
      t,
      activeFieldMeta?.section
    ),
    title: fieldTitle ?? fallbackTitle,
    description: hasFieldContent
      ? t('message.focused-docs-fallback-description')
      : t('message.openmetadata-docs-description'),
    markdown: fieldBody,
    showRequirements: !activeFieldName,
  };
};

const ServiceDocPanel: FC<ServiceDocPanelProp> = ({
  serviceType,
  serviceName,
  activeField,
  activeFieldMeta,
  focusedMode = false,
  isWorkflow,
  workflowType,
  selectedEntity,
  showEntitySummary = true,
}) => {
  const { i18n, t } = useTranslation();

  const [isLoading, setIsLoading] = useState<boolean>(false);

  const [markdownContent, setMarkdownContent] = useState<string>('');
  const [connectorMarkdown, setConnectorMarkdown] = useState<string>('');
  const [isMarkdownReady, setIsMarkdownReady] = useState<boolean>(false);
  const markdownRequestIdRef = useRef(0);
  const panelRef = useRef<HTMLDivElement>(null);

  const getActiveFieldName = useCallback(
    (activeFieldValue?: ServiceDocPanelProp['activeField']) => {
      if (!activeFieldValue) {
        return;
      }

      /**
       * active field is like root/fieldName
       * so we need to split and get the fieldName
       */
      const fieldNameArr = activeFieldValue.split('/');
      const nestedField = fieldNameArr.find((field) =>
        NESTED_FOCUS_FIELDS.has(field)
      );
      if (nestedField) {
        return nestedField;
      }

      /**
       * If active field ends with number then return the first index value
       */
      if (ENDS_WITH_NUMBER_REGEX.test(activeFieldValue)) {
        return fieldNameArr[1];
      }

      const fieldName = last(fieldNameArr) ?? '';

      /**
       * check if active field is select that is oneof, anyof or allof
       * then split it with "_" and return the first value
       */
      if (ONEOF_ANYOF_ALLOF_REGEX.test(fieldName)) {
        return first(fieldName.split('_'));
      } else {
        return fieldName;
      }
    },
    []
  );

  const fetchRequirement = async () => {
    const requestId = ++markdownRequestIdRef.current;
    setIsLoading(true);
    let response = '';
    try {
      const supportedServiceType = getDocsServiceType(serviceType);
      const language = getSupportedLanguage(i18n.language);
      const isEnglishLanguage = language === SupportedLocales.English;
      let filePath = `${language}/${supportedServiceType}/${serviceName}.md`;
      let fallbackFilePath = `${SupportedLocales.English}/${supportedServiceType}/${serviceName}.md`;

      if (isWorkflow && workflowType) {
        filePath = `${i18n.language}/${supportedServiceType}/workflows/${workflowType}.md`;
        fallbackFilePath = `${SupportedLocales.English}/${supportedServiceType}/workflows/${workflowType}.md`;
      }

      const [translation, fallbackTranslation] = await Promise.allSettled([
        fetchMarkdownFile(filePath),
        isEnglishLanguage
          ? Promise.reject(new Error('Fallback not needed for English locale'))
          : fetchMarkdownFile(fallbackFilePath),
      ]);

      response =
        getSettledMarkdown(translation) ||
        getSettledMarkdown(fallbackTranslation);
    } catch {
      response = '';
    }

    // The host pages render once before the service has loaded, so a first
    // request can still be in flight when a second one is made. Only the
    // newest may write, otherwise a stale response blanks the panel.
    if (requestId !== markdownRequestIdRef.current) {
      return;
    }

    setMarkdownContent(
      response.replaceAll(
        'OpenMetadata',
        process.env.BRAND_NAME ?? 'OpenMetadata'
      )
    );
    setIsLoading(false);
    setIsMarkdownReady(true);
  };

  useEffect(() => {
    fetchRequirement();
  }, [serviceName, serviceType]);

  /**
   * Workflow markdown is shared by every connector of a service type, so it can
   * never carry the connector's own docs link. Read the connector file for that
   * link alone — locale-independent, since we only take a URL out of it.
   */
  useEffect(() => {
    // The host pages render once with no service loaded yet, and the resulting
    // path names no connector — skip it rather than request it.
    if (!isWorkflow || !serviceName) {
      return;
    }

    let superseded = false;
    const connectorFile = `${SupportedLocales.English}/${getDocsServiceType(
      serviceType
    )}/${serviceName}.md`;

    fetchMarkdownFile(connectorFile)
      .catch(() => '')
      // A missing file resolves as the SPA's index.html rather than rejecting,
      // so the content is validated before it is kept. `superseded` drops a
      // response whose request a later service has already replaced.
      .then((content) => {
        if (!superseded) {
          setConnectorMarkdown(isUsableMarkdown(content) ? content : '');
        }
      });

    return () => {
      superseded = true;
    };
  }, [isWorkflow, serviceName, serviceType]);

  const activeFieldName = useMemo(
    () =>
      serviceType === 'Applications'
        ? getActiveFieldNameForAppDocs(activeField)
        : getActiveFieldName(activeField),
    [activeField, getActiveFieldName, serviceType]
  );

  useEffect(() => {
    if (!isMarkdownReady || focusedMode || !activeFieldName) {
      return;
    }

    const selector = `[data-id="${CSS.escape(activeFieldName)}"]`;
    let observer: MutationObserver | undefined;

    const highlight = () => {
      const element = panelRef.current?.querySelector<HTMLElement>(selector);
      if (!element) {
        return false;
      }

      observer?.disconnect();
      scrollDocElementIntoView(element, activeFieldName === 'selected-entity');
      element.dataset.highlighted = 'true';

      return true;
    };

    // Use requestAnimationFrame to ensure DOM is ready
    const frame = requestAnimationFrame(() => {
      // Remove all previous highlights first
      panelRef.current
        ?.querySelectorAll<HTMLElement>('[data-highlighted="true"]')
        .forEach((el) => {
          el.dataset.highlighted = 'false';
        });

      // The docs body is rendered by a lazily loaded editor, so a field
      // focused right after the markdown arrives can find no section yet.
      // Watch the panel until the section appears instead of giving up.
      if (!highlight() && panelRef.current) {
        observer = new MutationObserver(highlight);
        observer.observe(panelRef.current, { childList: true, subtree: true });
      }
    });

    return () => {
      cancelAnimationFrame(frame);
      observer?.disconnect();
    };
  }, [activeFieldName, focusedMode, isMarkdownReady]);

  const displayMarkdown = useMemo(
    () =>
      focusedMode
        ? getFocusedMarkdown(markdownContent, activeFieldName)
        : markdownContent,
    [activeFieldName, focusedMode, markdownContent]
  );

  const processedHtml = useMemo(
    () => (focusedMode ? '' : processDocMarkdown(displayMarkdown)),
    [displayMarkdown, focusedMode]
  );

  const activeFieldMarkdown = useMemo(
    () => getFieldMarkdown(markdownContent, activeFieldName),
    [activeFieldName, markdownContent]
  );

  // The password/key-pair guidance cards only make sense for connectors that
  // actually offer that choice — detected from the connector markdown.
  const hasAuthMethodGuidance = useMemo(
    () =>
      Boolean(
        extractSectionById(markdownContent, 'password') &&
          extractSectionById(markdownContent, 'privateKey')
      ),
    [markdownContent]
  );

  const focusedDocDetails = useMemo<FocusedDocDetails>(() => {
    const section = resolveFocusedSection(
      activeFieldName,
      activeFieldMeta?.section,
      isWorkflow
    );

    if (section) {
      return buildSectionDocDetails(
        section,
        activeFieldMarkdown,
        hasAuthMethodGuidance,
        t
      );
    }

    return buildFieldDocDetails(
      activeFieldName,
      activeFieldMarkdown,
      activeFieldMeta,
      isWorkflow,
      t
    );
  }, [
    activeFieldMarkdown,
    activeFieldMeta,
    activeFieldName,
    hasAuthMethodGuidance,
    isWorkflow,
    t,
  ]);

  const showFocusedRequirements = focusedDocDetails.showRequirements;

  const focusedRequirementsMarkdown = useMemo(
    () =>
      showFocusedRequirements
        ? extractFocusedRequirementsMarkdown(markdownContent, {
            autoClassification: t('label.auto-classification'),
            lineage: t('label.lineage'),
            metadata: t('label.metadata'),
            profiler: t('label.profiler'),
          })
        : '',
    [markdownContent, showFocusedRequirements, t]
  );

  const connectorDocsUrl = useMemo(
    () =>
      getConnectorDocsUrl(
        isWorkflow ? connectorMarkdown : markdownContent,
        serviceName
      ),
    [connectorMarkdown, isWorkflow, markdownContent, serviceName]
  );

  const docsPanel = useMemo(() => {
    if (focusedMode) {
      return (
        <div className="focused-service-docs">
          <div className="focused-service-docs-header">
            <div className="focused-service-docs-logo-wrap">
              {getServiceLogo(serviceName, 'focused-service-docs-logo')}
            </div>
            <div className="focused-service-docs-title-wrap">
              <div className="focused-service-docs-title">{serviceName}</div>
              <div className="focused-service-docs-subtitle">
                {getServiceTypeDisplay(serviceType, t('label.service'))}
              </div>
            </div>
          </div>

          <div className="focused-service-docs-intro">
            <div className="focused-service-docs-eyebrow">
              {focusedDocDetails.eyebrow}
            </div>
            <h1>{focusedDocDetails.title}</h1>
            <p>{focusedDocDetails.description}</p>
          </div>

          {focusedDocDetails.beforeRequirements}
          {focusedRequirementsMarkdown && (
            <div className="focused-service-docs-section">
              <h1>{t('label.requirement-plural')}</h1>
              <MarkdownBlock
                className="focused-service-docs-requirements-markdown"
                markdown={focusedRequirementsMarkdown}
              />
            </div>
          )}

          {focusedDocDetails.markdown && (
            <MarkdownBlock
              className="focused-service-docs-field-markdown"
              markdown={focusedDocDetails.markdown}
            />
          )}

          <div className="focused-service-docs-link-section">
            <a
              className="focused-service-docs-link"
              href={connectorDocsUrl}
              rel="noreferrer"
              target="_blank">
              <BookOpen01 size={16} />
              <span>
                {t('message.view-service-openmetadata-docs', {
                  serviceName,
                })}
              </span>
              <ArrowUpRight size={15} />
            </a>
            <span className="tw:text-xs tw:text-tertiary">
              {t('message.openmetadata-docs-description')}
            </span>
          </div>
        </div>
      );
    }

    return (
      <>
        {showEntitySummary && (
          <div className="entity-summary-in-docs" data-id="selected-entity">
            {selectedEntity && (
              <EntitySummaryPanel
                entityDetails={{
                  details: selectedEntity,
                }}
                handleClosePanel={noop}
              />
            )}
          </div>
        )}
        <RichTextEditorPreviewerV1
          className={`service-doc-content${
            focusedMode ? ' service-doc-content-focused' : ''
          }`}
          enableSeeMoreVariant={false}
          extensionOptions={{
            enableAdmonitionNode: true,
            enableCodeBlockCopy: true,
            enableSectionNode: true,
          }}
          markdown={processedHtml}
        />
      </>
    );
  }, [
    connectorDocsUrl,
    focusedDocDetails,
    focusedMode,
    processedHtml,
    focusedRequirementsMarkdown,
    selectedEntity,
    serviceName,
    serviceType,
    showEntitySummary,
    t,
  ]);

  if (isLoading) {
    return <Loader />;
  }

  return (
    <div
      className={focusedMode ? 'service-doc-panel-focused' : undefined}
      data-testid="service-requirements"
      ref={panelRef}>
      {docsPanel}
    </div>
  );
};

export default ServiceDocPanel;
