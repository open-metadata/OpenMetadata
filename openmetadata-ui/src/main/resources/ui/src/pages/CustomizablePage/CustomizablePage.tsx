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
import { Grid } from '@openmetadata/ui-core-components';
import { Database01 } from '@openmetadata/ui-core-components/icons';
import { useQueryClient } from '@tanstack/react-query';
import { getSettingsLink } from '../../utils/SettingsModalLinkUtils';

import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import { cloneDeep, isUndefined } from 'lodash';
import { lazy, ReactElement, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import withSuspenseFallback from '../../components/AppRouter/withSuspenseFallback';
import DocumentTitle from '../../components/common/DocumentTitle/DocumentTitle';
import NoDataPlaceholder from '../../components/common/EmptyPlaceholder/NoDataPlaceholder';
import SomethingWentWrongPlaceholder from '../../components/common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import Loader from '../../components/common/Loader/Loader';
import CustomizeMyData from '../../components/MyData/CustomizableComponents/CustomizeMyData/CustomizeMyData';
import {
  GlobalSettingOptions,
  GlobalSettingsMenuCategory,
} from '../../constants/GlobalSettings.constants';
import { ClientErrors } from '../../enums/Axios.enum';
import { EntityType } from '../../enums/entity.enum';
import { Document } from '../../generated/entity/docStore/document';
import { Persona } from '../../generated/entity/teams/persona';
import { Page, PageType } from '../../generated/system/ui/page';
import { UICustomization } from '../../generated/system/ui/uiCustomization';
import { PersonaPreferences } from '../../generated/type/personaPreferences';
import { useApplicationStore } from '../../hooks/useApplicationStore';
import { useFqn } from '../../hooks/useFqn';
import {
  createDocument,
  getDocumentByFQN,
  updateDocument,
} from '../../rest/DocStoreAPI';
import { getPersonaByName } from '../../rest/PersonaAPI';
import { docStoreQueryKey } from '../../rest/queries/docStoreQuery';
import {
  normalizePersonaDocument,
  PersonaAppLayoutPreferences,
  updatePersonaAppLayout,
  updatePersonaDocumentPage,
} from '../../utils/CustomizePage/PersonaPage.utils';
import { Transi18next } from '../../utils/i18next/LocalUtil';
import { getOwnHandler } from '../../utils/RecordUtils';
import { getSettingPath } from '../../utils/RouterUtils';
import { showErrorToast, showSuccessToast } from '../../utils/ToastUtils';
import { useRequiredParams } from '../../utils/useRequiredParams';
import CustomizableDataMarketplacePage from '../CustomizableDataMarketplacePage/CustomizableDataMarketplacePage';
import CustomizableDataProductPage from '../CustomizableDataProductPage/CustomizableDataProductPage';
import CustomizableDomainPage from '../CustomizableDomainPage/CustomizableDomainPage';
import { CustomizeDetailsPage } from '../CustomizeDetailsPage/CustomizeDetailsPage';
import { SettingsNavigationPage } from '../SettingsNavigationPage/SettingsNavigationPage';
import { useCustomizeStore } from './CustomizeStore';

const CustomizeGlossaryTermDetailPage = withSuspenseFallback(
  lazy(
    () =>
      import(
        '../../components/MyData/CustomizableComponents/CustomiseGlossaryTermDetailPage/CustomiseGlossaryTermDetailPage'
      )
  )
);

const PersonaAppLayoutPage = withSuspenseFallback(
  lazy(() =>
    import(
      '../platform/persona/PersonaAppLayoutPage/PersonaAppLayoutPage'
    ).then((m) => ({
      default: m.PersonaAppLayoutPage,
    }))
  )
);

const CustomizeAppModeSidebarPage = withSuspenseFallback(
  lazy(
    () => import('../CustomizeAppModeSidebarPage/CustomizeAppModeSidebarPage')
  )
);

interface CustomizePageRenderContext {
  personaDetails: Persona;
  personaDocument: Document | null;
  currentPage: Page | null;
  backgroundColor?: string;
  onSaveLayout: (newPage?: Page) => Promise<void>;
  onNavigationSave: (
    uiNavigation: UICustomization['navigation']
  ) => Promise<void>;
  onAppLayoutSave: (preferences: PersonaAppLayoutPreferences) => Promise<void>;
  onBackgroundColorUpdate: (color?: string) => Promise<void>;
}

// Page types that all render the generic CustomizeDetailsPage.
const DETAILS_PAGE_TYPES: PageType[] = [
  PageType.Table,
  PageType.Topic,
  PageType.StoredProcedure,
  PageType.DashboardDataModel,
  PageType.Dashboard,
  PageType.Pipeline,
  PageType.DatabaseSchema,
  PageType.Database,
  PageType.Container,
  PageType.SearchIndex,
  PageType.Metric,
  PageType.MlModel,
  PageType.APIEndpoint,
  PageType.APICollection,
  PageType.Chart,
  PageType.Directory,
  PageType.File,
  PageType.Spreadsheet,
  PageType.Worksheet,
];

const getCustomizePageContent = (
  pageFqn: string,
  ctx: CustomizePageRenderContext
): ReactElement => {
  const {
    personaDetails,
    personaDocument,
    currentPage,
    backgroundColor,
    onSaveLayout,
    onNavigationSave,
    onAppLayoutSave,
    onBackgroundColorUpdate,
  } = ctx;

  const renderLandingPage = () => (
    <CustomizeMyData
      backgroundColor={backgroundColor}
      initialPageData={currentPage}
      personaDetails={personaDetails}
      onBackgroundColorUpdate={onBackgroundColorUpdate}
      onSaveLayout={onSaveLayout}
    />
  );

  const renderDetailsPage = () => (
    <CustomizeDetailsPage
      initialPageData={currentPage}
      isGlossary={false}
      personaDetails={personaDetails}
      onSaveLayout={onSaveLayout}
    />
  );

  const renderers: Record<string, () => ReactElement> = {
    navigation: () => (
      <SettingsNavigationPage
        persona={personaDetails}
        onSave={onNavigationSave}
      />
    ),
    'app-layout': () => (
      <PersonaAppLayoutPage
        personaDetails={personaDetails}
        personaDocument={personaDocument}
        onSave={onAppLayoutSave}
      />
    ),
    askCollateSidebar: () => <CustomizeAppModeSidebarPage />,
    [PageType.LandingPage]: renderLandingPage,
    homepage: renderLandingPage,
    [PageType.DataMarketplace]: () => (
      <CustomizableDataMarketplacePage
        initialPageData={currentPage}
        personaDetails={personaDetails}
        onSaveLayout={onSaveLayout}
      />
    ),
    [PageType.Domain]: () => (
      <CustomizableDomainPage
        initialPageData={currentPage}
        personaDetails={personaDetails}
        onSaveLayout={onSaveLayout}
      />
    ),
    [PageType.DataProduct]: () => (
      <CustomizableDataProductPage
        initialPageData={currentPage}
        personaDetails={personaDetails}
        onSaveLayout={onSaveLayout}
      />
    ),
    [PageType.Glossary]: () => (
      <CustomizeGlossaryTermDetailPage
        isGlossary
        initialPageData={currentPage}
        personaDetails={personaDetails}
        onSaveLayout={onSaveLayout}
      />
    ),
    [PageType.GlossaryTerm]: () => (
      <CustomizeGlossaryTermDetailPage
        initialPageData={currentPage}
        isGlossary={false}
        personaDetails={personaDetails}
        onSaveLayout={onSaveLayout}
      />
    ),
  };

  DETAILS_PAGE_TYPES.forEach((type) => {
    renderers[type] = renderDetailsPage;
  });

  const renderer = getOwnHandler(renderers, pageFqn);

  return renderer ? (
    renderer()
  ) : (
    <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
      <NoDataPlaceholder data-testid="no-data-placeholder" />
    </div>
  );
};

const CustomizablePageContent = () => {
  const { pageFqn } = useRequiredParams<{ pageFqn: string }>();
  const { fqn: personaFQN } = useFqn();
  const { t } = useTranslation();
  const { theme } = useApplicationStore();
  const queryClient = useQueryClient();
  const [isLoading, setIsLoading] = useState(true);
  const [personaDetails, setPersonaDetails] = useState<Persona>();
  const [reloadCount, setReloadCount] = useState(0);
  const { document, setDocument, currentPage, setCurrentPageType, reset } =
    useCustomizeStore();

  const backgroundColor = useMemo(
    () =>
      document?.data.personPreferences?.find(
        (persona: PersonaPreferences) =>
          persona.personaId === personaDetails?.id
      )?.landingPageSettings?.headerColor,
    [document, personaDetails]
  );

  const syncSavedDocument = (response: Document) => {
    const normalizedResponse = normalizePersonaDocument(response);

    setDocument(normalizedResponse);
    queryClient.setQueryData(
      docStoreQueryKey(document?.fullyQualifiedName ?? ''),
      normalizedResponse
    );
  };

  const handlePageCustomizeSave = async (newPage?: Page) => {
    if (!document) {
      return;
    }
    const newDoc = updatePersonaDocumentPage(document, pageFqn, newPage);

    if (newDoc === document) {
      return;
    }

    try {
      let response: Document;

      if (document.id) {
        const jsonPatch = compare(document, newDoc);

        response = await updateDocument(document.id ?? '', jsonPatch);
      } else {
        response = await createDocument({
          ...newDoc,
          domains: newDoc.domains
            ?.map((d) => d.fullyQualifiedName)
            .filter(Boolean) as string[],
        });
      }
      syncSavedDocument(response);

      showSuccessToast(
        t('server.page-layout-operation-success', {
          operation: document.id
            ? t('label.updated-lowercase')
            : t('label.created-lowercase'),
        })
      );
    } catch {
      showErrorToast(
        t('server.page-layout-operation-error', {
          operation: document.id
            ? t('label.updating-lowercase')
            : t('label.creating-lowercase'),
        })
      );
    }
  };

  const handleNavigationSave = async (
    uiNavigation: UICustomization['navigation']
  ) => {
    if (!document) {
      return;
    }
    try {
      let response: Document;
      const newDoc = cloneDeep(document);

      newDoc.data.navigation = uiNavigation;

      if (document.id) {
        const jsonPatch = compare(document, newDoc);

        response = await updateDocument(document.id ?? '', jsonPatch);
      } else {
        response = await createDocument({
          ...newDoc,
          domains: newDoc.domains
            ?.map((d) => d.fullyQualifiedName)
            .filter(Boolean) as string[],
        });
      }
      syncSavedDocument(response);

      showSuccessToast(
        t('server.page-layout-operation-success', {
          operation: document.id
            ? t('label.updated-lowercase')
            : t('label.created-lowercase'),
        })
      );
    } catch {
      // Error
      showErrorToast(
        t('server.page-layout-operation-error', {
          operation: document.id
            ? t('label.updating-lowercase')
            : t('label.creating-lowercase'),
        })
      );
    }
  };

  const handleBackgroundColorUpdate = async (color?: string) => {
    if (!document) {
      return;
    }
    try {
      let response: Document;
      const newDoc = cloneDeep(document);

      newDoc.data.personPreferences =
        document.id && document.data.personPreferences?.length
          ? newDoc.data.personPreferences.map((persona: PersonaPreferences) => {
              if (persona.personaId === personaDetails?.id) {
                return {
                  ...persona,
                  landingPageSettings: {
                    ...persona.landingPageSettings,
                    headerColor: color,
                  },
                };
              }

              return persona;
            })
          : [
              ...(newDoc.data.personPreferences ?? []),
              {
                personaName: personaDetails?.name,
                personaId: personaDetails?.id,
                landingPageSettings: {
                  ...newDoc.data.personPreferences?.landingPageSettings,
                  headerColor: color,
                },
              },
            ];

      if (document.id) {
        const jsonPatch = compare(document, newDoc);

        response = await updateDocument(document.id ?? '', jsonPatch);
      } else {
        response = await createDocument({
          ...newDoc,
          domains: newDoc.domains
            ?.map((d) => d.fullyQualifiedName)
            .filter(Boolean) as string[],
        });
      }
      syncSavedDocument(response);

      showSuccessToast(
        t('server.page-layout-operation-success', {
          operation: document.id
            ? t('label.updated-lowercase')
            : t('label.created-lowercase'),
        })
      );
    } catch {
      // Error
      showErrorToast(
        t('server.page-layout-operation-error', {
          operation: document.id
            ? t('label.updating-lowercase')
            : t('label.creating-lowercase'),
        })
      );
    }
  };

  const handleAppLayoutSave = async (
    preferences: PersonaAppLayoutPreferences
  ) => {
    if (!document || !personaDetails) {
      return;
    }
    try {
      let response: Document;
      const newDoc = cloneDeep(document);

      newDoc.data.personaPreferences = updatePersonaAppLayout(
        (newDoc.data.personaPreferences ?? []) as PersonaPreferences[],
        personaDetails,
        preferences
      );

      if (document.id) {
        const jsonPatch = compare(document, newDoc);
        response = await updateDocument(document.id ?? '', jsonPatch);
      } else {
        response = await createDocument({
          ...newDoc,
          domains: newDoc.domains
            ?.map((d) => d.fullyQualifiedName)
            .filter(Boolean) as string[],
        });
      }
      syncSavedDocument(response);

      showSuccessToast(
        t('server.page-layout-operation-success', {
          operation: document.id
            ? t('label.updated-lowercase')
            : t('label.created-lowercase'),
        })
      );
    } catch (error) {
      showErrorToast(
        t('server.page-layout-operation-error', {
          operation: document.id
            ? t('label.updating-lowercase')
            : t('label.creating-lowercase'),
        })
      );

      // NavigationBlocker's "Save and leave" only stays on the page when the
      // save rejects; swallowing it here would navigate away and drop the edits.
      throw error;
    }
  };

  const initializeCustomizeStore = async (isActive: () => boolean) => {
    setIsLoading(true);
    setPersonaDetails(undefined);
    // The store is module-global: drop the previous persona's document so a
    // failed fetch cannot leave the customizer saving against it.
    reset();
    const pageLayoutFQN = `${EntityType.PERSONA}.${personaFQN}`;
    try {
      const personaDetails = await getPersonaByName(personaFQN);
      if (!isActive()) {
        return;
      }
      setPersonaDetails(personaDetails);

      if (personaDetails) {
        try {
          const pageData = await getDocumentByFQN(pageLayoutFQN);
          if (!isActive()) {
            return;
          }

          setDocument(pageData);
          setCurrentPageType(pageFqn as PageType);
        } catch (error) {
          if (!isActive()) {
            return;
          }
          if (
            (error as AxiosError).response?.status === ClientErrors.NOT_FOUND
          ) {
            setDocument({
              name: `${personaDetails.name}-${personaFQN}`,
              fullyQualifiedName: pageLayoutFQN,
              entityType: EntityType.PAGE,
              data: {
                pages: [],
                navigation: null,
              },
            });
            setCurrentPageType(pageFqn as PageType);
          } else {
            showErrorToast(error as AxiosError);
          }
        }
      }
    } catch (error) {
      if (isActive()) {
        showErrorToast(error as AxiosError);
      }
    } finally {
      if (isActive()) {
        setIsLoading(false);
      }
    }
  };

  useEffect(() => {
    let active = true;
    void initializeCustomizeStore(() => active);

    return () => {
      active = false;
    };
  }, [personaFQN, pageFqn, reloadCount]);

  if (isLoading) {
    return <Loader />;
  }

  if (isUndefined(personaDetails)) {
    return (
      <Grid className="layout-row layout-grid bg-white h-full">
        <Grid.Item className="layout-column" span={24}>
          <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
            <NoDataPlaceholder
              data-testid="no-data-placeholder"
              description={
                <Transi18next
                  i18nKey="message.no-persona-message"
                  renderElement={
                    <Link
                      style={{ color: theme.primaryColor }}
                      to={getSettingsLink(
                        getSettingPath(
                          GlobalSettingsMenuCategory.MEMBERS,
                          GlobalSettingOptions.PERSONA
                        )
                      )}
                    />
                  }
                  values={{
                    link: t('label.here-lowercase'),
                  }}
                />
              }
              icon={<Database01 />}
            />
          </div>
        </Grid.Item>
      </Grid>
    );
  }

  // Only a non-404 document fetch error leaves the document empty here.
  if (!document) {
    return (
      <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
        <SomethingWentWrongPlaceholder
          data-testid="something-went-wrong-placeholder"
          onReload={() => setReloadCount((count) => count + 1)}
        />
      </div>
    );
  }

  return getCustomizePageContent(pageFqn, {
    personaDetails,
    personaDocument: document,
    currentPage,
    backgroundColor,
    onSaveLayout: handlePageCustomizeSave,
    onNavigationSave: handleNavigationSave,
    onAppLayoutSave: handleAppLayoutSave,
    onBackgroundColorUpdate: handleBackgroundColorUpdate,
  });
};

/**
 * The content has many exits — a loader, a no-persona placeholder, a
 * per-page-type customizer, and an unknown-page fallback — and only the
 * customizers carry a title of their own. Setting one here, before the
 * content, gives every branch a floor while letting a customizer that
 * registers its own Helmet later still win.
 */
export const CustomizablePage = () => {
  const { t } = useTranslation();

  return (
    <>
      <DocumentTitle
        title={t('label.customize-entity', { entity: t('label.page') })}
      />
      <CustomizablePageContent />
    </>
  );
};
