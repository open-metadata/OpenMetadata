/*
 *  Copyright 2022 Collate.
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
  Breadcrumbs,
  Button,
  Typography,
} from '@openmetadata/ui-core-components';
import { Alert } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import { isEmpty, isUndefined } from 'lodash';
import { LoadingState, ServicesUpdateRequest } from 'Models';
import React, {
  lazy,
  Suspense,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import SomethingWentWrongPlaceholder from '../../components/common/EmptyPlaceholder/SomethingWentWrongPlaceholder';
import FormPanelBody, {
  getFormFirstPanelProps,
} from '../../components/common/FormPanelBody/FormPanelBody.component';
import Loader from '../../components/common/Loader/Loader';
import { NavigationBlocker } from '../../components/common/NavigationBlocker/NavigationBlocker';
import { NavigationGuardModal } from '../../components/common/NavigationGuardModal/NavigationGuardModal';
import ResizablePanels from '../../components/common/ResizablePanels/ResizablePanels';
import ServiceFlowStepper from '../../components/Settings/Services/AddService/ServiceFlowStepper/ServiceFlowStepper';
import ApplyFiltersToPipelines from '../../components/Settings/Services/ServiceConfig/ApplyFiltersToPipelines';
import { ConnectionConfigFormHandle } from '../../components/Settings/Services/ServiceConfig/ConnectionConfigForm.interface';
import { FiltersConfigFormHandle } from '../../components/Settings/Services/ServiceConfig/FiltersConfigForm.interface';
import {
  OPEN_METADATA,
  STEPS_FOR_EDIT_SERVICE,
} from '../../constants/Services.constant';
import { TabSpecificField } from '../../enums/entity.enum';
import { ServiceCategory } from '../../enums/service.enum';
import { IngestionPipeline } from '../../generated/entity/services/ingestionPipelines/ingestionPipeline';
import { withPageLayout } from '../../hoc/withPageLayout';
import { useFieldFocusManagement } from '../../hooks/useFieldFocusManagement';
import { useFqn } from '../../hooks/useFqn';
import { ConfigData, ServicesType } from '../../interface/service.interface';
import {
  getAllIngestionPipelines,
  updateIngestionPipeline,
} from '../../rest/ingestionPipelineAPI';
import { getServiceByFQN, patchService } from '../../rest/serviceAPI';
import connectionsRouterClassBase from '../../utils/ConnectionsRouterClassBase';
import { getEntityMissingError } from '../../utils/EntityDisplayPureUtils';
import { getServiceLogo } from '../../utils/EntityDisplayUtils';
import { getEntityName } from '../../utils/EntityNameUtils';
import { translateWithNestedKeys } from '../../utils/i18next/LocalUtil';
import {
  getPipelineFilterPatternPatch,
  getSyncedFilterFields,
} from '../../utils/IngestionConfigUtils';
import {
  getFilteredSchema,
  loadConnectionSchema,
} from '../../utils/ServiceConnectionUtils';
import {
  getServiceCategoryLabel,
  getServiceType,
} from '../../utils/ServicePureUtils';
import serviceUtilClassBase from '../../utils/ServiceUtilClassBase';
import { showErrorToast } from '../../utils/ToastUtils';
import { useRequiredParams } from '../../utils/useRequiredParams';

const ConnectionConfigForm = lazy(
  () =>
    import(
      '../../components/Settings/Services/ServiceConfig/ConnectionConfigForm'
    )
);
const FiltersConfigForm = lazy(
  () =>
    import('../../components/Settings/Services/ServiceConfig/FiltersConfigForm')
);
const ServiceDocPanel = lazy(
  () => import('../../components/common/ServiceDocPanel/ServiceDocPanel')
);

type BreadcrumbItem = { label: string; id: string; href?: string };

function EditConnectionFormPage() {
  const { serviceCategory } = useRequiredParams<{
    serviceCategory: ServiceCategory;
  }>();
  const { fqn: serviceFQN } = useFqn();
  const { t } = useTranslation();
  const isOpenMetadataService = useMemo(
    () => serviceFQN === OPEN_METADATA,
    [serviceFQN]
  );
  const navigate = useNavigate();
  const [saveServiceState, setSaveServiceState] =
    useState<LoadingState>('initial');
  const [isConnectionVerified, setIsConnectionVerified] = useState(false);
  const [activeServiceStep, setActiveServiceStep] = useState(1);
  // Leaving with nothing to save never enters the 'waiting' state that
  // otherwise disarms the blocker, so it disarms it explicitly.
  const [isLeaving, setIsLeaving] = useState(false);
  const connectionFormRef = useRef<ConnectionConfigFormHandle>(null);
  const filtersFormRef = useRef<FiltersConfigFormHandle>(null);
  const [isLoading, setIsLoading] = useState(!isOpenMetadataService);
  const [isError, setIsError] = useState(isOpenMetadataService);
  const [serviceDetails, setServiceDetails] = useState<ServicesType>();
  // Translated at render, not in the fetch, so a language change does not
  // refetch the service and drop unsaved edits.
  const slashedBreadcrumb = useMemo<BreadcrumbItem[]>(
    () =>
      serviceDetails
        ? [
            {
              label: getServiceCategoryLabel(serviceCategory),
              id: 'service-category',
            },
            {
              label: getEntityName(serviceDetails),
              id: 'service-name',
            },
            {
              label: t('label.edit-entity', { entity: t('label.connection') }),
              id: 'edit-connection',
            },
          ]
        : [],
    [serviceDetails, serviceCategory, t]
  );
  const { activeField, activeFieldMeta, handleFieldFocus } =
    useFieldFocusManagement();
  const [serviceConfig, setServiceConfig] = useState<ServicesType>();
  const [showBackStepConfirm, setShowBackStepConfirm] = useState(false);
  // Pipelines whose own filters the user may opt in to replacing on save:
  // ingestion reads a pipeline's filters, never the connection's.
  const [filterPipelines, setFilterPipelines] = useState<IngestionPipeline[]>(
    []
  );
  const [isApplyFiltersToPipelines, setIsApplyFiltersToPipelines] =
    useState(false);
  const [selectedPipelineIds, setSelectedPipelineIds] = useState<string[]>([]);
  const [connectionFilterFields, setConnectionFilterFields] = useState<
    string[]
  >([]);

  const translatedSteps = useMemo(
    () =>
      STEPS_FOR_EDIT_SERVICE.map((step) => ({
        ...step,
        name: translateWithNestedKeys(step.name, step.nameData),
      })),
    []
  );

  const handleConfigSave = (updatedData: ConfigData) => {
    const configData = serviceUtilClassBase.getEditConfigData(
      serviceDetails,
      updatedData
    );

    setServiceConfig(configData);
    setActiveServiceStep(2);
  };

  const applyFiltersToSelectedPipelines = async (
    connectionConfig: Record<string, unknown>
  ) => {
    const selectedPipelines = filterPipelines.filter((pipeline) =>
      selectedPipelineIds.includes(pipeline.id ?? '')
    );
    // No bulk endpoint patches pipelines, so each selected one gets its own call.
    // The server redeploys a deployed pipeline whose sourceConfig changes.
    const results = await Promise.allSettled(
      selectedPipelines.map((pipeline) => {
        const patch = getPipelineFilterPatternPatch({
          pipeline,
          connectionConfig,
          connectionFilterFields,
          serviceCategory,
        });

        return isEmpty(patch)
          ? Promise.resolve(pipeline)
          : // eslint-disable-next-line openmetadata-imports/no-api-calls-in-iteration -- no bulk pipeline patch endpoint
            updateIngestionPipeline(pipeline.id ?? '', patch);
      })
    );

    results.forEach((result, index) => {
      if (result.status === 'rejected') {
        showErrorToast(
          result.reason as AxiosError,
          t('server.entity-updating-error', {
            entity: getEntityName(selectedPipelines[index]),
          })
        );
      }
    });
  };

  const handleFiltersSave = async (updatedData: ConfigData) => {
    if (isUndefined(serviceDetails)) {
      return;
    }

    const configData: ServicesUpdateRequest = {
      ...serviceDetails,
      ...serviceConfig,
      connection: {
        config: {
          ...(typeof serviceDetails.connection?.config === 'object'
            ? serviceDetails.connection.config
            : {}),
          ...(typeof serviceConfig?.connection?.config === 'object'
            ? serviceConfig.connection.config
            : {}),
          ...updatedData,
        },
      },
    };

    const jsonPatch = compare(serviceDetails, configData);
    const shouldApplyToPipelines =
      isApplyFiltersToPipelines && !isEmpty(selectedPipelineIds);

    // Nothing to persist, but the form still has to close.
    if (isEmpty(jsonPatch) && !shouldApplyToPipelines) {
      setIsLeaving(true);

      return;
    }

    try {
      setSaveServiceState('waiting');
      if (!isEmpty(jsonPatch)) {
        const response = await patchService(
          serviceCategory,
          serviceDetails.id,
          jsonPatch
        );
        setServiceConfig({
          ...response,
          owners: response?.owners ?? serviceDetails?.owners,
        });
      }
      if (shouldApplyToPipelines) {
        await applyFiltersToSelectedPipelines(
          configData.connection?.config as Record<string, unknown>
        );
      }

      navigate(
        connectionsRouterClassBase.getPathByServiceFQN(
          serviceCategory,
          serviceFQN
        )
      );
    } catch (error) {
      showErrorToast(error as AxiosError);
    } finally {
      setSaveServiceState('initial');
    }
  };

  const fetchServiceDetail = useCallback(async () => {
    setIsLoading(true);
    try {
      const response = await getServiceByFQN(serviceCategory, serviceFQN, {
        fields: TabSpecificField.OWNERS,
      });
      setServiceDetails(response);
    } catch (err) {
      const error = err as AxiosError;
      if (error.response?.status === 404) {
        setIsError(true);
      } else {
        showErrorToast(error);
      }
    } finally {
      setIsLoading(false);
    }
  }, [serviceCategory, serviceFQN]);

  // From an effect, not inline: NavigationBlocker is a child, so its effects
  // have detached the history patches by the time this runs.
  useEffect(() => {
    if (isLeaving) {
      navigate(
        connectionsRouterClassBase.getPathByServiceFQN(
          serviceCategory,
          serviceFQN
        )
      );
    }
  }, [isLeaving, navigate, serviceCategory, serviceFQN]);

  const onCancel = () => {
    navigate(-1);
  };

  const handleFiltersInputBackClick = () => setActiveServiceStep(1);

  const handleConfirmedStepBack = () => {
    setShowBackStepConfirm(false);
    handleFiltersInputBackClick();
  };

  const handleBreadcrumbAction = useCallback(
    (id: React.Key) => {
      if (id === 'service-category') {
        navigate(
          connectionsRouterClassBase.getSettingsServicesPath(serviceCategory)
        );
      } else if (id === 'service-name') {
        navigate(
          connectionsRouterClassBase.getPathByServiceFQN(
            serviceCategory,
            serviceFQN
          )
        );
      }
    },
    [navigate, serviceCategory, serviceFQN]
  );

  useEffect(() => {
    fetchServiceDetail();
  }, [fetchServiceDetail]);

  const serviceType = serviceDetails?.serviceType;

  // The signal is aborted once the page moves to another service, so a late
  // response for the service it left is dropped.
  const fetchFilterPipelines = useCallback(
    async (type: string, signal: AbortSignal) => {
      try {
        const [connectionSchema, pipelines] = await Promise.all([
          loadConnectionSchema(serviceCategory, type),
          getAllIngestionPipelines({
            arrQueryFields: [],
            serviceFilter: serviceFQN,
          }),
        ]);
        if (signal.aborted) {
          return;
        }
        const fields = Object.keys(
          getFilteredSchema(
            (connectionSchema.schema.properties ?? {}) as Record<
              string,
              unknown
            >,
            false
          )
        );
        setConnectionFilterFields(fields);
        setFilterPipelines(
          pipelines.filter(
            (pipeline) =>
              !isEmpty(getSyncedFilterFields(pipeline, serviceCategory, fields))
          )
        );
      } catch {
        // The option is optional: without the list (e.g. no permission to
        // view pipelines) it is not offered, and the connection still saves.
      }
    },
    [serviceCategory, serviceFQN]
  );

  useEffect(() => {
    const controller = new AbortController();
    setFilterPipelines([]);
    setConnectionFilterFields([]);
    setIsApplyFiltersToPipelines(false);
    setSelectedPipelineIds([]);

    if (!isOpenMetadataService && serviceType) {
      fetchFilterPipelines(serviceType, controller.signal);
    }

    return () => controller.abort();
  }, [fetchFilterPipelines, serviceType, isOpenMetadataService]);

  useEffect(() => {
    serviceUtilClassBase.setEditServiceDetails(serviceDetails);
  }, [serviceDetails, serviceCategory]);

  if (isLoading) {
    return <Loader />;
  }

  if (isError && !isLoading) {
    return (
      <div className="tw:relative tw:flex-1 tw:h-[calc(100vh-80px)]">
        <SomethingWentWrongPlaceholder
          description={getEntityMissingError(serviceCategory, serviceFQN)}
          icon={<Alert />}
          title={t('message.something-went-wrong')}
        />
      </div>
    );
  }

  const isSavingService = saveServiceState === 'waiting';
  const resolvedServiceType = serviceDetails?.serviceType ?? '';

  const handleFooterBack = () => {
    if (activeServiceStep === 1) {
      onCancel();
    } else {
      setShowBackStepConfirm(true);
    }
  };

  const handleFooterNext = () => {
    if (activeServiceStep === 1) {
      connectionFormRef.current?.submit();
    } else {
      filtersFormRef.current?.submit();
    }
  };

  const footerNextText =
    activeServiceStep === 2 ? t('label.save') : t('label.next');

  const firstPanelChildren = (
    <FormPanelBody
      footer={
        <>
          <Button
            color="secondary"
            data-testid="previous-button"
            isDisabled={isSavingService}
            size="sm"
            type="button"
            onPress={handleFooterBack}>
            {t('label.back')}
          </Button>
          <Button
            color="primary"
            data-testid="next-button"
            isDisabled={isSavingService}
            size="sm"
            type="button"
            onPress={handleFooterNext}>
            {footerNextText}
          </Button>
        </>
      }>
      <>
        <Breadcrumbs
          items={slashedBreadcrumb}
          onAction={handleBreadcrumbAction}
        />
        <div className="tw:mt-6">
          <div className="tw:flex tw:items-center tw:gap-3 tw:pb-0">
            {getServiceLogo(
              resolvedServiceType,
              'tw:size-10 tw:max-w-10 tw:max-h-10 tw:object-contain'
            )}
            <Typography
              className="tw:m-0"
              data-testid="header"
              size="text-xl"
              weight="semibold">
              {t('message.edit-service-entity-connection', {
                entity: serviceFQN,
              })}
            </Typography>
          </div>

          <ServiceFlowStepper
            activeStep={activeServiceStep}
            className="tw:mt-6"
            steps={translatedSteps}
          />

          <Suspense fallback={<Loader />}>
            <div className="tw:mt-8">
              {activeServiceStep === 1 && (
                <ConnectionConfigForm
                  hideFooter
                  data={serviceDetails}
                  ref={connectionFormRef}
                  serviceCategory={serviceCategory}
                  serviceType={resolvedServiceType}
                  status={saveServiceState}
                  onFocus={handleFieldFocus}
                  onSave={async (e) => {
                    e.formData && handleConfigSave(e.formData);
                  }}
                  onTestConnectionStatusChange={setIsConnectionVerified}
                />
              )}

              {activeServiceStep === 2 && (
                <>
                  <FiltersConfigForm
                    hideFooter
                    data={serviceDetails}
                    ref={filtersFormRef}
                    serviceCategory={serviceCategory}
                    serviceType={resolvedServiceType}
                    showConnectedMessage={isConnectionVerified}
                    status={saveServiceState}
                    onFocus={handleFieldFocus}
                    onSave={async (e) => {
                      e.formData && handleFiltersSave(e.formData);
                    }}
                  />
                  <ApplyFiltersToPipelines
                    isEnabled={isApplyFiltersToPipelines}
                    pipelines={filterPipelines}
                    selectedPipelineIds={selectedPipelineIds}
                    onEnabledChange={setIsApplyFiltersToPipelines}
                    onSelectedPipelineIdsChange={setSelectedPipelineIds}
                  />
                </>
              )}
            </div>
          </Suspense>
        </div>
      </>
    </FormPanelBody>
  );

  return (
    <NavigationBlocker
      enabled={!isSavingService && !isLeaving}
      // Otherwise a confirmed back falls through to history.go(-2), which
      // assumes one guard entry; two are pushed, so it lands back on this page.
      leaveTo={connectionsRouterClassBase.getPathByServiceFQN(
        serviceCategory,
        serviceFQN
      )}
      renderModal={({ isOpen, onLeave, onStay }) => (
        <NavigationGuardModal
          isOpen={isOpen}
          onLeave={onLeave}
          onStay={onStay}
        />
      )}>
      <>
        <ResizablePanels
          className="edit-connection-page content-height-with-resizable-panel tw:bg-transparent"
          firstPanel={getFormFirstPanelProps(firstPanelChildren)}
          hideSecondPanel={!serviceDetails?.serviceType}
          pageTitle={t('label.edit-entity', { entity: t('label.connection') })}
          secondPanel={{
            children: (
              <Suspense fallback={null}>
                <ServiceDocPanel
                  focusedMode
                  activeField={activeField}
                  activeFieldMeta={activeFieldMeta}
                  serviceName={resolvedServiceType}
                  serviceType={getServiceType(serviceCategory)}
                />
              </Suspense>
            ),
            className: 'service-doc-panel content-resizable-panel-container',
            minWidth: 400,
            flex: 0.3,
          }}
        />
        <NavigationGuardModal
          isOpen={showBackStepConfirm}
          onLeave={handleConfirmedStepBack}
          onStay={() => setShowBackStepConfirm(false)}
        />
      </>
    </NavigationBlocker>
  );
}

export default withPageLayout(EditConnectionFormPage);
