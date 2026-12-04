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
  Box,
  Button,
  Card,
  Grid,
  Typography,
} from '@openmetadata/ui-core-components';
import { CheckCircle02 } from '@openmetadata/ui-core-components/icons';
import { AxiosError } from 'axios';
import { isUndefined, startCase } from 'lodash';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { SOCKET_EVENTS } from '../../../constants/constants';
import { STEPS_FOR_IMPORT_ENTITY } from '../../../constants/entity.constants';
import { useWebSocketConnector } from '../../../context/WebSocketProvider/WebSocketProvider';
import {
  CSVImportResult,
  Status,
} from '../../../generated/type/csvImportResult';
import {
  CSVImportAsyncWebsocketResponse,
  CSVImportJobType,
} from '../../../pages/EntityImport/BulkEntityImportPage/BulkEntityImportPage.interface';
import {
  CsvDocumentation,
  getCsvDocumentation,
  resolveCsvImportResult,
} from '../../../rest/csvAPI';
import { getLayoutGutter } from '../../../utils/common/layout.utils';
import {
  getCsvUploadExpectations,
  NormalizedCsvUpload,
} from '../../../utils/CSV/CsvUpload.utils';
import { readCsvUpload } from '../../../utils/CSV/CsvUploadReader';
import { showErrorToast } from '../../../utils/ToastUtils';
import Stepper from '../../Settings/Services/Ingestion/IngestionStepper/IngestionStepper.component';
import UploadFile from '../../UploadFile/UploadFile';
import Banner from '../Banner/Banner';
import CsvUploadChecks from './CsvUploadChecks/CsvUploadChecks';
import './entity-import.style.less';
import { EntityImportProps } from './EntityImport.interface';
import { ImportStatus } from './ImportStatus/ImportStatus.component';

export const EntityImport = ({
  entityName,
  onImport,
  onSuccess,
  onCancel,
  children,
  onCsvResultUpdate,
  csvEntityType,
}: EntityImportProps) => {
  const { t } = useTranslation();

  const { socket } = useWebSocketConnector();
  const [activeAsyncImportJob, setActiveAsyncImportJob] =
    useState<CSVImportJobType>();
  const activeAsyncImportJobRef = useRef<CSVImportJobType>();

  const [isImporting, setIsImporting] = useState<boolean>(false);
  const [fileName, setFileName] = useState<string>('');
  const [csvFileResult, setCsvFileResult] = useState<string>('');
  const [csvImportResult, setCsvImportResult] = useState<CSVImportResult>();
  const [activeStep, setActiveStep] = useState<number>(1);
  const [csvUpload, setCsvUpload] = useState<NormalizedCsvUpload>();
  const [csvDocumentation, setCsvDocumentation] = useState<CsvDocumentation>();

  useEffect(() => {
    if (csvEntityType) {
      getCsvDocumentation(csvEntityType)
        .then(setCsvDocumentation)
        .catch(() => setCsvDocumentation(undefined));
    }
  }, [csvEntityType]);

  const csvUploadExpectations = useMemo(
    () => getCsvUploadExpectations(csvDocumentation, entityName),
    [csvDocumentation, entityName]
  );
  const { isFailure, isAborted } = useMemo(() => {
    const status = csvImportResult?.status;

    const isFailure = status === Status.Failure;
    const isAborted = status === Status.Aborted;

    return {
      isFailure,
      isAborted,
    };
  }, [csvImportResult]);

  const translatedSteps = useMemo(
    () =>
      STEPS_FOR_IMPORT_ENTITY.map((step) => ({
        ...step,
        name: startCase(t(step.name)),
      })),
    [t]
  );

  const handleLoadData = async (e: ProgressEvent<FileReader>, file?: File) => {
    try {
      const prepared = await readCsvUpload(
        String(e.target?.result ?? ''),
        file,
        csvUploadExpectations
      );
      setCsvUpload(prepared.upload);
      const result = prepared.content;
      if (result) {
        const response = await onImport(entityName, result);

        const jobData: CSVImportJobType = {
          ...response,
          type: 'initialLoad',
          initialResult: result,
        };

        setActiveAsyncImportJob(jobData);
        activeAsyncImportJobRef.current = jobData;
      }
    } catch (error) {
      setCsvImportResult(undefined);
    }
  };

  const handleImport = async () => {
    setIsImporting(true);
    try {
      const response = await onImport(entityName, csvFileResult, false);
      const jobData: CSVImportJobType = {
        ...response,
        type: 'onValidate',
      };
      setActiveAsyncImportJob(jobData);
      activeAsyncImportJobRef.current = jobData;
    } catch (error) {
      showErrorToast(error as AxiosError);
      setIsImporting(false);
    }
  };

  const handleCancel = () => {
    setCsvImportResult(undefined);
    setActiveStep(1);
  };

  const handleResetImportJob = useCallback(() => {
    setActiveAsyncImportJob(undefined);
    activeAsyncImportJobRef.current = undefined;
  }, [setActiveAsyncImportJob, activeAsyncImportJobRef]);

  // Handles the `COMPLETED` branch; extracted to keep handleImportWebsocketResponse simple.
  const handleCompletedImport = useCallback(
    async (
      activeImportJob: CSVImportJobType,
      websocketResponse: CSVImportAsyncWebsocketResponse
    ) => {
      // The completion frame is thin; fetch the persisted result by job id so a large
      // result never travels through the websocket relay (an inline result is used as-is).
      let importResults = websocketResponse.result;
      try {
        importResults = await resolveCsvImportResult(
          websocketResponse.jobId,
          websocketResponse.result
        );
      } catch (error) {
        showErrorToast(error as AxiosError);
      }

      if (!importResults) {
        // The result could not be fetched; the error toast above already informed the user.
        // Unblock the UI so the buttons aren't stuck disabled (the same hang this PR fixes).
        setIsImporting(false);
        handleResetImportJob();

        return;
      }

      // If the job is complete and the status is success and job was for initial load then
      // check if the initial result is available and then read the initial result.
      if (
        activeImportJob.type === 'initialLoad' &&
        activeImportJob.initialResult
      ) {
        setCsvImportResult(importResults);
        onCsvResultUpdate && onCsvResultUpdate(importResults);
        setCsvFileResult(activeImportJob.initialResult);
        setActiveStep(2);
        handleResetImportJob();

        return;
      }

      if (activeImportJob.type === 'onValidate') {
        setCsvImportResult(importResults);
        onCsvResultUpdate && onCsvResultUpdate(importResults);
        setActiveStep(3);
        setIsImporting(false);
        handleResetImportJob();
      }
    },
    [onCsvResultUpdate, handleResetImportJob]
  );

  const handleImportWebsocketResponse = useCallback(
    async (websocketResponse: CSVImportAsyncWebsocketResponse) => {
      if (!websocketResponse.jobId) {
        return;
      }

      const activeImportJob = activeAsyncImportJobRef.current;

      if (websocketResponse.jobId !== activeImportJob?.jobId) {
        return;
      }

      setActiveAsyncImportJob((job) => {
        if (!job) {
          return;
        }

        return {
          ...job,
          ...websocketResponse,
        };
      });

      if (websocketResponse.status === 'COMPLETED') {
        await handleCompletedImport(activeImportJob, websocketResponse);
      }
    },
    [activeAsyncImportJobRef, setActiveAsyncImportJob, handleCompletedImport]
  );

  useEffect(() => {
    if (socket) {
      socket.on(SOCKET_EVENTS.CSV_IMPORT_CHANNEL, (importResponse) => {
        if (importResponse) {
          const importResponseData = JSON.parse(
            importResponse
          ) as CSVImportAsyncWebsocketResponse;

          void handleImportWebsocketResponse(importResponseData);
        }
      });
    }

    return () => {
      socket && socket.off(SOCKET_EVENTS.CSV_IMPORT_CHANNEL);
    };
  }, [socket]);

  const importStartedBanner = useMemo(() => {
    return activeAsyncImportJob?.jobId ? (
      <Banner
        className="border-radius"
        isLoading={!activeAsyncImportJob.error}
        message={
          activeAsyncImportJob.error ?? activeAsyncImportJob.message ?? ''
        }
        type={activeAsyncImportJob.error ? 'error' : 'success'}
      />
    ) : null;
  }, [activeAsyncImportJob]);

  return (
    <Grid
      className="layout-row layout-grid entity-import-container"
      style={getLayoutGutter(16, 16)}>
      <Grid.Item className="layout-column" span={24}>
        <Stepper activeStep={activeStep} steps={translatedSteps} />
      </Grid.Item>
      <>
        {activeStep === 1 && (
          <>
            <Grid.Item className="layout-column" span={24}>
              {importStartedBanner}
              <CsvUploadChecks upload={csvUpload} />
            </Grid.Item>
            <Grid.Item
              className="layout-column"
              data-testid="upload-file-container"
              span={24}>
              <UploadFile
                beforeUpload={(file) => {
                  setFileName(file.name);
                }}
                fileType=".csv"
                onCSVUploaded={handleLoadData}
              />

              <Box className="tw:fixed tw:inset-x-0 tw:bottom-0 tw:z-4 tw:border-t tw:border-secondary tw:bg-surface tw:p-4">
                <Box
                  inline
                  align="center"
                  className="tw:w-full tw:pr-4"
                  gap={2}
                  justify="end">
                  <Button
                    color="secondary-brand"
                    data-testid="cancel-button"
                    // as we need to redirect back, from where we enter import screen
                    onClick={onCancel}>
                    {t('label.cancel')}
                  </Button>
                </Box>
              </Box>
            </Grid.Item>
          </>
        )}
        {activeStep === 2 && !isUndefined(csvImportResult) && (
          <Grid.Item className="layout-column" span={24}>
            {isAborted ? (
              <Card className="m-t-lg">
                <Card.Content>
                  <Box
                    inline
                    align="center"
                    className="layout-space w-full justify-center p-lg text-center"
                    direction="col"
                    gap={4}
                    itemClassName="layout-space-item">
                    <Typography
                      className="text-center"
                      data-testid="abort-reason">
                      <strong className="d-block">{t('label.aborted')}</strong>{' '}
                      {csvImportResult.abortReason}
                    </Typography>
                    <Box
                      inline
                      align="center"
                      className="layout-space layout-space-horizontal"
                      gap={4}
                      itemClassName="layout-space-item">
                      <Button
                        color="secondary-brand"
                        data-testid="cancel-button"
                        onClick={handleCancel}>
                        {t('label.back')}
                      </Button>
                    </Box>
                  </Box>
                </Card.Content>
              </Card>
            ) : (
              // added extra margin to prevent data lost due to fixed footer at bottom
              <div className="mb-16 m-t-lg">
                <Grid
                  className="layout-row layout-grid"
                  data-testid="import-results"
                  style={getLayoutGutter(16, 16)}>
                  <Grid.Item className="layout-column" span={24}>
                    {importStartedBanner}
                  </Grid.Item>
                  <Grid.Item className="layout-column" span={24}>
                    <CsvUploadChecks upload={csvUpload} />
                    <ImportStatus csvImportResult={csvImportResult} />
                  </Grid.Item>
                  <Grid.Item className="layout-column" span={24}>
                    {children}
                  </Grid.Item>
                </Grid>
                <Box className="tw:fixed tw:inset-x-0 tw:bottom-0 tw:z-4 tw:border-t tw:border-secondary tw:bg-surface tw:p-4">
                  <Box
                    inline
                    align="center"
                    className="tw:w-full tw:pr-4"
                    gap={2}
                    justify="end">
                    <Button
                      color="secondary-brand"
                      data-testid="preview-cancel-button"
                      isDisabled={isImporting}
                      onClick={handleCancel}>
                      {t('label.back')}
                    </Button>
                    {!isFailure && (
                      <Button
                        color="primary"
                        data-testid="import-button"
                        isDisabled={isImporting}
                        onClick={handleImport}>
                        {t('label.import')}
                      </Button>
                    )}
                  </Box>
                </Box>
              </div>
            )}
          </Grid.Item>
        )}

        {activeStep > 2 && (
          <Grid.Item className="layout-column" span={24}>
            <Card className="m-t-lg">
              <Card.Content>
                <Box
                  inline
                  align="center"
                  className="layout-space w-full justify-center p-lg"
                  direction="col"
                  gap={4}
                  itemClassName="layout-space-item">
                  <CheckCircle02
                    className="tw:text-utility-green-500"
                    data-testid="success-badge"
                    size={36}
                  />

                  <Typography>
                    <strong data-testid="file-name">{fileName}</strong>{' '}
                    {`${t('label.successfully-uploaded')}.`}
                  </Typography>
                  <Box
                    inline
                    align="center"
                    className="layout-space layout-space-horizontal"
                    gap={4}
                    itemClassName="layout-space-item">
                    <Button
                      color="primary"
                      data-testid="preview-button"
                      onClick={onSuccess}>
                      {t('label.view')}
                    </Button>
                  </Box>
                </Box>
              </Card.Content>
            </Card>
          </Grid.Item>
        )}
      </>
    </Grid>
  );
};
