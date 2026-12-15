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
  Button,
  Card,
  SkeletonParagraph,
} from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { isEmpty } from 'lodash';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import CreatePlaceholder from '../../../components/common/EmptyPlaceholder/CreatePlaceholder';
import NextPrevious from '../../../components/common/NextPrevious/NextPrevious';
import { PagingHandlerParams } from '../../../components/common/NextPrevious/NextPrevious.interface';
import TitleBreadcrumb from '../../../components/common/TitleBreadcrumb/TitleBreadcrumb.component';
import { TitleBreadcrumbProps } from '../../../components/common/TitleBreadcrumb/TitleBreadcrumb.interface';
import { AddEditPersonaForm } from '../../../components/MyData/Persona/AddEditPersona/AddEditPersona.component';
import { PersonaDetailsCard } from '../../../components/MyData/Persona/PersonaDetailsCard/PersonaDetailsCard';
import PageHeader from '../../../components/PageHeader/PageHeader.component';
import PageLayoutV1 from '../../../components/PageLayoutV1/PageLayoutV1';
import { GRID_PAGE_SIZE_OPTIONS } from '../../../constants/constants';
import { GlobalSettingsMenuCategory } from '../../../constants/GlobalSettings.constants';
import { PAGE_HEADERS } from '../../../constants/PageHeaders.constant';
import { TabSpecificField } from '../../../enums/entity.enum';
import { CursorType } from '../../../enums/pagination.enum';
import { Persona } from '../../../generated/entity/teams/persona';
import { Paging } from '../../../generated/type/paging';
import { useAuth } from '../../../hooks/authHooks';
import { usePaging } from '../../../hooks/paging/usePaging';
import { getAllPersonas } from '../../../rest/PersonaAPI';
import { getSettingPageEntityBreadCrumb } from '../../../utils/GlobalSettingsUtils';
import { showErrorToast } from '../../../utils/ToastUtils';
import './persona-page.less';

// Three cards per row (two 8px gaps shared across three), wrapping below 300px.
const PERSONA_CARD_CLASS =
  'tw:h-30 tw:min-w-75 tw:flex-[0_0_calc(100%/3-var(--tw-spacing)*1.5)]';

export const PersonaPage = ({ pageTitle }: { pageTitle: string }) => {
  const { isAdminUser } = useAuth();
  const { t } = useTranslation();
  const [persona, setPersona] = useState<Persona[]>();

  const [addEditPersona, setAddEditPersona] = useState<Persona>();

  const [isLoading, setIsLoading] = useState(false);
  const {
    currentPage,
    handlePageChange,
    handlePagingChange,
    pageSize,
    paging,
    pagingCursor,
    showPagination,
  } = usePaging(undefined, GRID_PAGE_SIZE_OPTIONS);

  const breadcrumbs: TitleBreadcrumbProps['titleLinks'] = useMemo(
    () => getSettingPageEntityBreadCrumb(GlobalSettingsMenuCategory.PERSONA),
    []
  );

  const fetchPersonas = useCallback(
    async (params?: Partial<Paging>) => {
      try {
        setIsLoading(true);
        const { data, paging } = await getAllPersonas({
          limit: pageSize,
          fields: TabSpecificField.USERS,
          after: params?.after,
          before: params?.before,
        });

        setPersona(data);
        handlePagingChange(paging);
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setIsLoading(false);
      }
    },
    [pageSize, handlePagingChange]
  );

  // Initial load and when URL params change
  useEffect(() => {
    const cursorValue = pagingCursor.cursorValue;
    const cursorType = pagingCursor.cursorType as CursorType;

    if (cursorType && cursorValue) {
      fetchPersonas({ [cursorType]: cursorValue });
    } else {
      fetchPersonas();
    }
  }, [
    pagingCursor.cursorType,
    pagingCursor.cursorValue,
    pageSize,
    fetchPersonas,
  ]);

  const handleAddNewPersona = useCallback(() => {
    setAddEditPersona({} as Persona);
  }, []);

  const errorPlaceHolder = useMemo(
    () => (
      <div className="h-full text-center w-full p-x-box">
        <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
          <CreatePlaceholder
            buttonId="add-persona-button"
            data-testid={`create-error-placeholder-${t('label.persona')}`}
            heading={t('label.persona')}
            permission={isAdminUser}
            permissionValue={t('label.create-entity', {
              entity: t('label.persona'),
            })}
            onCreate={handleAddNewPersona}
          />
        </div>
      </div>
    ),
    [isAdminUser]
  );

  const handlePersonalAddEditCancel = useCallback(() => {
    setAddEditPersona(undefined);
  }, []);

  const handlePersonaAddEditSave = useCallback(() => {
    handlePersonalAddEditCancel();
    fetchPersonas({ [CursorType.AFTER]: paging[CursorType.AFTER] });
  }, [fetchPersonas, paging]);

  const handlePersonaPageChange = useCallback(
    ({ currentPage, cursorType }: PagingHandlerParams) => {
      const cursorValue = cursorType ? paging[cursorType] : undefined;
      handlePageChange(currentPage, {
        cursorType: cursorType as CursorType,
        cursorValue,
      });
      if (cursorType && cursorValue) {
        fetchPersonas({ [cursorType]: cursorValue });
      }
    },
    [handlePageChange, fetchPersonas, paging]
  );

  if (isEmpty(persona) && !isLoading) {
    return (
      <div className="flex-center full-height">
        {errorPlaceHolder}
        {Boolean(addEditPersona) && (
          <AddEditPersonaForm
            onCancel={handlePersonalAddEditCancel}
            onSave={handlePersonaAddEditSave}
          />
        )}
      </div>
    );
  }

  return (
    <PageLayoutV1
      mainContainerClassName="persona-main-container"
      pageTitle={pageTitle}>
      <div className="h-full d-flex flex-col">
        <div className="d-flex flex-col m-b-md">
          <div className="m-b-md">
            <TitleBreadcrumb titleLinks={breadcrumbs} />
          </div>
          <div className="d-flex justify-between align-center">
            <div className="flex-1">
              <PageHeader
                data={{
                  header: t(PAGE_HEADERS.PERSONAS.header),
                  subHeader: t(PAGE_HEADERS.PERSONAS.subHeader),
                }}
              />
            </div>
            <div>
              <Button
                color="primary"
                data-testid="add-persona-button"
                onClick={handleAddNewPersona}>
                {t('label.add-entity', { entity: t('label.persona') })}
              </Button>
            </div>
          </div>
        </div>

        {/* Main content area with flex-grow to take remaining space */}
        <div className="d-flex flex-col justify-between flex-1">
          {/* Persona cards section */}
          <div className="persona-cards-grid tw:flex tw:flex-wrap tw:gap-2">
            {isLoading
              ? [1, 2, 3].map((key) => (
                  <div
                    className={`skeleton-card-item ${PERSONA_CARD_CLASS}`}
                    data-testid="skeleton-card-loader"
                    key={key}>
                    <Card>
                      <Card.Content>
                        <SkeletonParagraph />
                      </Card.Content>
                    </Card>
                  </div>
                ))
              : persona?.map((persona) => (
                  <div
                    className={`persona-card-item ${PERSONA_CARD_CLASS}`}
                    key={persona.id}>
                    <div className="w-full h-full">
                      <PersonaDetailsCard persona={persona} />
                    </div>
                  </div>
                ))}
          </div>

          {/* Pagination at bottom of page */}
          {showPagination && (
            <div className="d-flex justify-center align-center m-b-sm m-t-sm">
              <NextPrevious
                currentPage={currentPage}
                isLoading={isLoading}
                pageSize={pageSize}
                paging={paging}
                pagingHandler={handlePersonaPageChange}
              />
            </div>
          )}
        </div>

        {Boolean(addEditPersona) && (
          <AddEditPersonaForm
            onCancel={handlePersonalAddEditCancel}
            onSave={handlePersonaAddEditSave}
          />
        )}
      </div>
    </PageLayoutV1>
  );
};
