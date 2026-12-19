/*
 *  Copyright 2025 Collate.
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
  Accordion,
  AccordionHeader,
  AccordionItem,
  AccordionPanel,
  Button,
  Grid,
  Typography,
} from '@openmetadata/ui-core-components';
import { Plus } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import React, {
  forwardRef,
  useCallback,
  useEffect,
  useImperativeHandle,
  useMemo,
  useState,
} from 'react';
import { useTranslation } from 'react-i18next';
import { ReactFlowProvider } from 'reactflow';
import { OperationPermission } from '../../../context/PermissionProvider/PermissionProvider.interface';
import { AssetsOfEntity } from '../../../enums/Assets.enum';
import { SearchIndex } from '../../../enums/search.enum';
import { DataProduct } from '../../../generated/entity/domains/dataProduct';
import {
  getDataProductInputPorts,
  getDataProductOutputPorts,
  getDataProductPortsView,
} from '../../../rest/dataProductAPI';
import { getQueryFilterForDataProductPorts } from '../../../utils/DataProductPureUtils';
import { getDerivedPermissionFlags } from '../../../utils/PermissionDerivation';
import { showErrorToast } from '../../../utils/ToastUtils';
import NoDataPlaceholder from '../../common/EmptyPlaceholder/NoDataPlaceholder';
import Loader from '../../common/Loader/Loader';
import { AssetSelectionDrawer } from '../../DataAssets/AssetsSelectionModal/AssetSelectionDrawer';
import { SearchedDataProps } from '../../SearchedData/SearchedData.interface';
import {
  InputOutputPortsTabProps,
  InputOutputPortsTabRef,
} from './InputOutputPortsTab.types';
import PortsLineageView from './PortsLineageView/PortsLineageView.component';
import PortsListView from './PortsListView/PortsListView.component';
import { PortsListViewRef } from './PortsListView/PortsListView.types';

interface LineageAccordionSectionProps {
  isLineageExpanded: boolean;
  onExpandedChange: (expanded: boolean) => void;
  isLineageCollapsed: boolean;
  inputPortsCount: number;
  outputPortsCount: number;
  isLoadingLineage: boolean;
  assetCount: number;
  dataProduct: DataProduct;
  lineageInputPortsData: SearchedDataProps['data'];
  lineageOutputPortsData: SearchedDataProps['data'];
  isLineageFullScreen: boolean;
  onPortClick: (port: SearchedDataProps['data'][number]['_source']) => void;
  onToggleFullScreen: () => void;
}

const LineageAccordionSection = ({
  isLineageExpanded,
  onExpandedChange,
  isLineageCollapsed,
  inputPortsCount,
  outputPortsCount,
  isLoadingLineage,
  assetCount,
  dataProduct,
  lineageInputPortsData,
  lineageOutputPortsData,
  isLineageFullScreen,
  onPortClick,
  onToggleFullScreen,
}: LineageAccordionSectionProps) => {
  const { t } = useTranslation();

  return (
    <Grid className="tw:w-full tw:shrink-0 tw:p-1" gap="4">
      <Grid.Item span={24}>
        <Accordion
          allowsMultipleExpanded
          expandedKeys={isLineageExpanded ? new Set(['lineage']) : new Set()}
          onExpandedChange={(keys) => onExpandedChange(keys.has('lineage'))}>
          <AccordionItem id="lineage">
            <AccordionHeader data-testid="toggle-lineage-collapse">
              <div className="tw:flex tw:items-baseline tw:gap-1">
                <Typography as="span" className="tw:text-md">
                  {t('label.port-plural')} {t('label.lineage')}
                </Typography>
                {isLineageCollapsed && (
                  <Typography
                    as="p"
                    className="tw:text-xs tw:text-secondary tw:font-light">
                    ({inputPortsCount} {t('label.input').toLowerCase()},{' '}
                    {outputPortsCount} {t('label.output').toLowerCase()})
                  </Typography>
                )}
              </div>
            </AccordionHeader>
            <AccordionPanel>
              {isLoadingLineage ? (
                <div
                  className="tw:flex tw:justify-center tw:items-center"
                  style={{ height: 250 }}>
                  <Loader />
                </div>
              ) : (
                <ReactFlowProvider>
                  <PortsLineageView
                    assetCount={assetCount}
                    dataProduct={dataProduct}
                    height={250}
                    inputPortsData={lineageInputPortsData}
                    isFullScreen={isLineageFullScreen}
                    outputPortsData={lineageOutputPortsData}
                    onPortClick={onPortClick}
                    onToggleFullScreen={onToggleFullScreen}
                  />
                </ReactFlowProvider>
              )}
            </AccordionPanel>
          </AccordionItem>
        </Accordion>
      </Grid.Item>
    </Grid>
  );
};

interface InputPortsAccordionSectionProps {
  isInputPortsExpanded: boolean;
  onExpandedChange: (expanded: boolean) => void;
  inputPortsCount: number;
  permissions: OperationPermission;
  /** Derived EditAll flag replacing the raw reads in this section. */
  canEditAll: boolean;
  dataProductFqn: string;
  inputPortsListRef: React.RefObject<PortsListViewRef>;
  onAddInputPort: () => void;
  onRemovePort: () => void;
}

const InputPortsAccordionSection = ({
  isInputPortsExpanded,
  onExpandedChange,
  inputPortsCount,
  permissions,
  canEditAll,
  dataProductFqn,
  inputPortsListRef,
  onAddInputPort,
  onRemovePort,
}: InputPortsAccordionSectionProps) => {
  const { t } = useTranslation();
  const showHeaderAddButton =
    canEditAll && isInputPortsExpanded && inputPortsCount > 0;

  return (
    <Grid.Item span={12}>
      <Accordion
        allowsMultipleExpanded
        expandedKeys={
          isInputPortsExpanded ? new Set(['input-ports']) : new Set()
        }
        onExpandedChange={(keys) => onExpandedChange(keys.has('input-ports'))}>
        <AccordionItem id="input-ports">
          <AccordionHeader data-testid="toggle-input-ports-collapse">
            <div className="tw:flex tw:items-center tw:justify-between tw:w-full tw:gap-2">
              <div className="tw:flex tw:items-baseline tw:gap-1">
                <Typography as="span" className="tw:text-md">
                  {t('label.entity-port-plural', {
                    entity: t('label.input'),
                  })}
                </Typography>
                <Typography
                  as="p"
                  className="tw:text-xs tw:text-secondary tw:font-light"
                  data-testid="input-port-count">
                  ({inputPortsCount})
                </Typography>
              </div>
              {showHeaderAddButton && (
                <Button
                  color="link-color"
                  data-testid="add-input-port-button"
                  iconLeading={Plus}
                  size="sm"
                  onClick={(e: React.MouseEvent<HTMLButtonElement>) => {
                    e.stopPropagation();
                    onAddInputPort();
                  }}>
                  {`${t('label.add')} ${t('label.port')}`}
                </Button>
              )}
            </div>
          </AccordionHeader>
          <AccordionPanel>
            <div
              className="tw:flex tw:flex-col tw:pb-2"
              style={{ height: 'calc(100vh - 460px)' }}>
              {inputPortsCount === 0 ? (
                <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
                  <NoDataPlaceholder
                    data-testid="no-input-ports-placeholder"
                    footer={
                      <>
                        {canEditAll && (
                          <Button
                            className="tw:mt-2"
                            color="primary"
                            data-testid="add-input-port-button"
                            iconLeading={Plus}
                            onClick={onAddInputPort}>
                            {t('label.add-entity', {
                              entity: t('label.entity-port-plural', {
                                entity: t('label.input'),
                              }),
                            })}
                          </Button>
                        )}
                      </>
                    }
                    title={t('message.no-input-ports-added')}
                  />
                </div>
              ) : (
                <PortsListView
                  dataProductFqn={dataProductFqn}
                  permissions={permissions}
                  portType="input"
                  ref={inputPortsListRef}
                  onRemovePort={onRemovePort}
                />
              )}
            </div>
          </AccordionPanel>
        </AccordionItem>
      </Accordion>
    </Grid.Item>
  );
};

interface OutputPortsAccordionSectionProps {
  isOutputPortsExpanded: boolean;
  onExpandedChange: (expanded: boolean) => void;
  outputPortsCount: number;
  assetCount: number;
  permissions: OperationPermission;
  /** Derived EditAll flag replacing the raw reads in this section. */
  canEditAll: boolean;
  dataProductFqn: string;
  outputPortsListRef: React.RefObject<PortsListViewRef>;
  onAddOutputPort: () => void;
  onRemovePort: () => void;
}

const OutputPortsAccordionSection = ({
  isOutputPortsExpanded,
  onExpandedChange,
  outputPortsCount,
  assetCount,
  permissions,
  canEditAll,
  dataProductFqn,
  outputPortsListRef,
  onAddOutputPort,
  onRemovePort,
}: OutputPortsAccordionSectionProps) => {
  const { t } = useTranslation();
  const showHeaderAddButton =
    canEditAll && isOutputPortsExpanded && outputPortsCount > 0;
  // The no-assets copy is guidance (description); the other is a headline.
  const emptyStateCopy =
    assetCount === 0
      ? { description: t('message.no-assets-for-output-ports') }
      : { title: t('message.no-output-ports-added') };
  const showEmptyStateAddButton = canEditAll && assetCount > 0;

  return (
    <Grid.Item span={12}>
      <Accordion
        allowsMultipleExpanded
        expandedKeys={
          isOutputPortsExpanded ? new Set(['output-ports']) : new Set()
        }
        onExpandedChange={(keys) => onExpandedChange(keys.has('output-ports'))}>
        <AccordionItem id="output-ports">
          <AccordionHeader data-testid="toggle-output-ports-collapse">
            <div className="tw:flex tw:items-center tw:justify-between tw:w-full tw:gap-2">
              <div className="tw:flex tw:items-baseline tw:gap-1">
                <Typography as="span" className="tw:text-md">
                  {t('label.entity-port-plural', {
                    entity: t('label.output'),
                  })}
                </Typography>
                <Typography
                  as="p"
                  className="tw:text-xs tw:text-secondary tw:font-light"
                  data-testid="output-port-count">
                  ({outputPortsCount})
                </Typography>
              </div>
              {showHeaderAddButton && (
                <Button
                  color="link-color"
                  data-testid="add-output-port-button"
                  iconLeading={Plus}
                  size="sm"
                  onClick={(e: React.MouseEvent<HTMLButtonElement>) => {
                    e.stopPropagation();
                    onAddOutputPort();
                  }}>
                  {`${t('label.add')} ${t('label.port')}`}
                </Button>
              )}
            </div>
          </AccordionHeader>
          <AccordionPanel>
            <div
              className="tw:flex tw:flex-col tw:pb-2"
              style={{ height: 'calc(100vh - 460px)' }}>
              {outputPortsCount === 0 ? (
                <div className="tw:relative tw:h-full tw:w-full tw:min-h-60 tw:rounded-xl tw:bg-surface">
                  <NoDataPlaceholder
                    data-testid="no-output-ports-placeholder"
                    {...emptyStateCopy}
                    footer={
                      <>
                        {showEmptyStateAddButton && (
                          <Button
                            className="tw:mt-2"
                            color="primary"
                            data-testid="add-output-port-button"
                            iconLeading={Plus}
                            onClick={onAddOutputPort}>
                            {t('label.add-entity', {
                              entity: t('label.entity-port-plural', {
                                entity: t('label.output'),
                              }),
                            })}
                          </Button>
                        )}
                      </>
                    }
                  />
                </div>
              ) : (
                <PortsListView
                  dataProductFqn={dataProductFqn}
                  permissions={permissions}
                  portType="output"
                  ref={outputPortsListRef}
                  onRemovePort={onRemovePort}
                />
              )}
            </div>
          </AccordionPanel>
        </AccordionItem>
      </Accordion>
    </Grid.Item>
  );
};

export const InputOutputPortsTab = forwardRef<
  InputOutputPortsTabRef,
  InputOutputPortsTabProps
>(
  (
    {
      dataProduct,
      dataProductFqn,
      permissions,
      assetCount,
      onPortsUpdate,
      onPortClick,
    },
    ref
  ) => {
    const { t } = useTranslation();
    const [isAddingInputPort, setIsAddingInputPort] = useState(false);
    const [isAddingOutputPort, setIsAddingOutputPort] = useState(false);
    const [excludedFromInputPicker, setExcludedFromInputPicker] = useState<
      string[]
    >([]);
    const [excludedFromOutputPicker, setExcludedFromOutputPicker] = useState<
      string[]
    >([]);
    const [isLineageFullScreen, setIsLineageFullScreen] = useState(false);
    const [isLineageExpanded, setIsLineageExpanded] = useState(false);
    const [isInputPortsExpanded, setIsInputPortsExpanded] = useState(true);
    const [isOutputPortsExpanded, setIsOutputPortsExpanded] = useState(true);
    const inputPortsListRef = React.useRef<PortsListViewRef>(null);
    const outputPortsListRef = React.useRef<PortsListViewRef>(null);

    // Lineage data - lazy loaded when expanded
    const [lineageInputPortsData, setLineageInputPortsData] = useState<
      SearchedDataProps['data']
    >([]);
    const [lineageOutputPortsData, setLineageOutputPortsData] = useState<
      SearchedDataProps['data']
    >([]);
    const [isLoadingLineage, setIsLoadingLineage] = useState(false);
    const [lineageLoaded, setLineageLoaded] = useState(false);

    // Port counts - fetched from portsView API
    const [inputPortsCount, setInputPortsCount] = useState(0);
    const [outputPortsCount, setOutputPortsCount] = useState(0);

    // Output ports must be assets of the data product, and an asset cannot be
    // both an input and an output port, so each picker hides the other kind.
    const outputPortQueryFilter = useMemo(
      () =>
        getQueryFilterForDataProductPorts(
          dataProductFqn,
          excludedFromOutputPicker
        ),
      [dataProductFqn, excludedFromOutputPicker]
    );

    const inputPortQueryFilter = useMemo(
      () =>
        excludedFromInputPicker.length > 0
          ? {
              query: {
                bool: {
                  must_not: [{ ids: { values: excludedFromInputPicker } }],
                },
              },
            }
          : undefined,
      [excludedFromInputPicker]
    );

    // Consumer via prop (Task 8 rule 2): `permissions` is the raw OperationPermission
    // fed straight through from DataProductUtils.tsx's `dataProductPermission`
    // (DataProductsDetailsPage's useEntityPermissions owner, Batch 1) — contract kept
    // raw. No `deleted` argument: old code's 4 `permissions.EditAll` reads were never
    // gated on `deleted` (DataProduct has no `deleted` field to gate on anyway).
    const { canEditAll } = useMemo(
      () => getDerivedPermissionFlags(permissions),
      [permissions]
    );

    // Fetch lineage data and counts (only when lineage section is expanded, or on initial load for counts)
    const fetchLineageData = useCallback(async () => {
      if (lineageLoaded || !dataProductFqn) {
        return;
      }

      setIsLoadingLineage(true);
      try {
        const data = await getDataProductPortsView(dataProductFqn);

        const inputPortsSearchData = data.inputPorts.data.map((entity) => ({
          _id: entity.id,
          _index: SearchIndex.DATA_ASSET,
          _source: entity,
        })) as unknown as SearchedDataProps['data'];

        const outputPortsSearchData = data.outputPorts.data.map((entity) => ({
          _id: entity.id,
          _index: SearchIndex.DATA_ASSET,
          _source: entity,
        })) as unknown as SearchedDataProps['data'];

        setLineageInputPortsData(inputPortsSearchData);
        setLineageOutputPortsData(outputPortsSearchData);
        setInputPortsCount(data.inputPorts.paging.total);
        setOutputPortsCount(data.outputPorts.paging.total);
        setLineageLoaded(true);
      } catch (error) {
        showErrorToast(error as AxiosError);
      } finally {
        setIsLoadingLineage(false);
      }
    }, [dataProductFqn, lineageLoaded]);

    // Fetch counts on initial load
    const fetchPortCounts = useCallback(async () => {
      if (!dataProductFqn) {
        return;
      }

      try {
        const data = await getDataProductPortsView(dataProductFqn);
        setInputPortsCount(data.inputPorts.paging.total);
        setOutputPortsCount(data.outputPorts.paging.total);
      } catch (error) {
        showErrorToast(error as AxiosError);
      }
    }, [dataProductFqn]);

    const refreshPorts = useCallback(() => {
      // Reset lineage data so it will be refetched when expanded
      setLineageLoaded(false);
      setLineageInputPortsData([]);
      setLineageOutputPortsData([]);

      // Refresh the PortsListView components
      inputPortsListRef.current?.refreshPorts();
      outputPortsListRef.current?.refreshPorts();

      // Refresh counts
      fetchPortCounts();

      // Notify parent
      onPortsUpdate();
    }, [onPortsUpdate, fetchPortCounts]);

    useImperativeHandle(ref, () => ({
      refreshPorts,
    }));

    // ponytail: first 1000 ports (the API max); a product past that can still
    // list an opposite port, which the save then rejects inline.
    // Each picker keeps its own list, so a late response for one picker can
    // never replace the other's exclusions.
    const fetchPortIds = useCallback(
      async (getPorts: typeof getDataProductInputPorts) => {
        try {
          const { data } = await getPorts(dataProductFqn, { limit: 1000 });

          return data.map(({ id }) => id as string);
        } catch (error) {
          showErrorToast(error as AxiosError);

          return [];
        }
      },
      [dataProductFqn]
    );

    const handleAddInputPort = useCallback(async () => {
      setExcludedFromInputPicker(await fetchPortIds(getDataProductOutputPorts));
      setIsAddingInputPort(true);
    }, [fetchPortIds]);

    const handleAddOutputPort = useCallback(async () => {
      setExcludedFromOutputPicker(await fetchPortIds(getDataProductInputPorts));
      setIsAddingOutputPort(true);
    }, [fetchPortIds]);

    const handleInputPortSave = useCallback(async () => {
      setIsAddingInputPort(false);
      refreshPorts();
    }, [refreshPorts]);

    const handleOutputPortSave = useCallback(async () => {
      setIsAddingOutputPort(false);
      refreshPorts();
    }, [refreshPorts]);

    const handleToggleFullScreen = useCallback(() => {
      setIsLineageFullScreen((prev) => !prev);
    }, []);

    const handleLineagePortClick = useCallback(
      (port: SearchedDataProps['data'][number]['_source']) => {
        if (onPortClick) {
          // The preview panel opens in the page layout, under the fullscreen
          // overlay, so leave fullscreen or the click looks like it did nothing.
          setIsLineageFullScreen(false);
          onPortClick({ details: port });
        }
      },
      [onPortClick]
    );

    const isLineageCollapsed = !isLineageExpanded;

    // Fetch port counts on initial load
    useEffect(() => {
      fetchPortCounts();
    }, [fetchPortCounts]);

    // Lazy load lineage data when section is expanded
    useEffect(() => {
      if (!isLineageCollapsed && !lineageLoaded) {
        fetchLineageData();
      }
    }, [isLineageCollapsed, lineageLoaded, fetchLineageData]);

    useEffect(() => {
      const handleKeyDown = (event: KeyboardEvent) => {
        if (event.key === 'Escape' && isLineageFullScreen) {
          setIsLineageFullScreen(false);
        }
      };

      if (isLineageFullScreen) {
        document.addEventListener('keydown', handleKeyDown);
      }

      return () => {
        document.removeEventListener('keydown', handleKeyDown);
      };
    }, [isLineageFullScreen]);

    return (
      <div
        className="tw:h-full tw:flex tw:flex-col tw:gap-5 tw:items-start tw:pb-3"
        data-testid="input-output-ports-tab">
        <LineageAccordionSection
          assetCount={assetCount}
          dataProduct={dataProduct}
          inputPortsCount={inputPortsCount}
          isLineageCollapsed={isLineageCollapsed}
          isLineageExpanded={isLineageExpanded}
          isLineageFullScreen={isLineageFullScreen}
          isLoadingLineage={isLoadingLineage}
          lineageInputPortsData={lineageInputPortsData}
          lineageOutputPortsData={lineageOutputPortsData}
          outputPortsCount={outputPortsCount}
          onExpandedChange={setIsLineageExpanded}
          onPortClick={handleLineagePortClick}
          onToggleFullScreen={handleToggleFullScreen}
        />

        <Grid className="tw:w-full tw:flex-1 tw:min-h-0 tw:p-1" gap="4">
          <InputPortsAccordionSection
            canEditAll={canEditAll}
            dataProductFqn={dataProductFqn}
            inputPortsCount={inputPortsCount}
            inputPortsListRef={inputPortsListRef}
            isInputPortsExpanded={isInputPortsExpanded}
            permissions={permissions}
            onAddInputPort={handleAddInputPort}
            onExpandedChange={setIsInputPortsExpanded}
            onRemovePort={refreshPorts}
          />

          <OutputPortsAccordionSection
            assetCount={assetCount}
            canEditAll={canEditAll}
            dataProductFqn={dataProductFqn}
            isOutputPortsExpanded={isOutputPortsExpanded}
            outputPortsCount={outputPortsCount}
            outputPortsListRef={outputPortsListRef}
            permissions={permissions}
            onAddOutputPort={handleAddOutputPort}
            onExpandedChange={setIsOutputPortsExpanded}
            onRemovePort={refreshPorts}
          />
        </Grid>

        <AssetSelectionDrawer
          entityFqn={dataProductFqn}
          open={isAddingInputPort}
          queryFilter={inputPortQueryFilter}
          title={t('label.add-entity', {
            entity: t('label.entity-port-plural', { entity: t('label.input') }),
          })}
          type={AssetsOfEntity.DATA_PRODUCT_INPUT_PORT}
          onCancel={() => setIsAddingInputPort(false)}
          onSave={handleInputPortSave}
        />

        <AssetSelectionDrawer
          entityFqn={dataProductFqn}
          infoBannerText={t('message.output-ports-from-data-product-assets')}
          open={isAddingOutputPort}
          queryFilter={outputPortQueryFilter}
          title={t('label.add-entity', {
            entity: t('label.entity-port-plural', {
              entity: t('label.output'),
            }),
          })}
          type={AssetsOfEntity.DATA_PRODUCT_OUTPUT_PORT}
          onCancel={() => setIsAddingOutputPort(false)}
          onSave={handleOutputPortSave}
        />
      </div>
    );
  }
);

InputOutputPortsTab.displayName = 'InputOutputPortsTab';
