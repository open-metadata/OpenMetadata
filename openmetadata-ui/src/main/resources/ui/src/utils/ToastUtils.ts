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
import { toast } from '@openmetadata/ui-core-components';
import { AxiosError } from 'axios';
import { get, isString } from 'lodash';
import React from 'react';
import { ClientErrors, ErrorTypes } from '../enums/Axios.enum';
import i18n from './i18next/LocalUtil';
import { getErrorText } from './StringUtils';

// A JSON patch built from a stale copy targets a member the server no longer has, or fails a
// `test` op that checks the copy is still current.
const STALE_PATCH_ERROR =
  /^(JSON Patch operation \d+ \(.+\) does not apply to the current version of the entity(: .+)?|The JSON Patch operation 'test' failed for path '.+')$/;

interface AxiosErrorResolution {
  errorMessage: string | JSX.Element;
  isRuleViolation: boolean;
  shouldSuppress: boolean;
}

// Pulled out of showErrorToast's 'config'/'response' branch: resolves the
// display message plus whether the toast should be a warning (rule
// violation) or suppressed entirely (unauthorized/forbidden GET, unless the
// message calls out a principal-domain issue).
const resolveAxiosErrorMessage = (
  error: AxiosError,
  fallbackText?: string
): AxiosErrorResolution => {
  const method = error.config?.method?.toUpperCase();
  const fallback =
    fallbackText && fallbackText.length > 0
      ? fallbackText
      : i18n.t('server.unexpected-error');
  const serverMessage = getErrorText(error, fallback);
  const errorMessage =
    method === 'PATCH' && STALE_PATCH_ERROR.test(serverMessage)
      ? i18n.t('server.entity-changed-refresh-and-retry')
      : serverMessage;
  const isRuleViolation =
    get(error, 'response.data.errorType') === ErrorTypes.RULE_VIOLATION;
  const isUnauthorizedOrForbiddenGet =
    error.response?.status === ClientErrors.UNAUTHORIZED ||
    (error.response?.status === ClientErrors.FORBIDDEN && method === 'GET');
  const shouldSuppress = Boolean(
    error &&
      isUnauthorizedOrForbiddenGet &&
      !errorMessage.includes('principal domain')
  );

  return { errorMessage, isRuleViolation, shouldSuppress };
};

// Pulled out of showErrorToast: resolves the display message plus the
// rule-violation/suppress flags for every accepted `error` shape (JSX
// element, plain string, or AxiosError), so the toast function itself only
// has to act on the resolved result.
const resolveErrorDetails = (
  error: AxiosError | string | JSX.Element,
  fallbackText?: string
): AxiosErrorResolution => {
  if (React.isValidElement(error)) {
    return {
      errorMessage: error,
      isRuleViolation: false,
      shouldSuppress: false,
    };
  }

  if (isString(error)) {
    return {
      errorMessage: error.toString(),
      isRuleViolation: false,
      shouldSuppress: false,
    };
  }

  if ('config' in error && 'response' in error) {
    return resolveAxiosErrorMessage(error, fallbackText);
  }

  return {
    errorMessage: fallbackText ?? i18n.t('server.unexpected-error'),
    isRuleViolation: false,
    shouldSuppress: false,
  };
};

/**
 * Display an error toast message.
 * @param error error text or AxiosError object
 * @param fallbackText Fallback error message to be displayed.
 * @param autoCloseTimer Set the delay in ms to close the toast automatically.
 * @returns the toast key, to dismiss it later; undefined when nothing was shown.
 */
export const showErrorToast = (
  error: AxiosError | string | JSX.Element,
  fallbackText?: string,
  autoCloseTimer?: number,
  callback?: (value: React.SetStateAction<string | JSX.Element>) => void
): string | undefined => {
  const { errorMessage, isRuleViolation, shouldSuppress } = resolveErrorDetails(
    error,
    fallbackText
  );
  // The key lets a caller dismiss this toast, e.g. to replace it with a newer one.
  let toastKey: string | undefined;

  if (!shouldSuppress) {
    callback && callback(errorMessage);
    const errorOptions = autoCloseTimer ? { timeout: autoCloseTimer } : {};
    toastKey = isRuleViolation
      ? toast.warning(errorMessage, { timeout: autoCloseTimer ?? 5000 })
      : toast.error(errorMessage, errorOptions);
  }

  return toastKey;
};

/**
 * Display a success toast message.
 * @param message success message.
 * @param autoCloseTimer Set the delay in ms to close the toast automatically. `Default: 5000`
 */
export const showSuccessToast = (message: string, autoCloseTimer = 3000) => {
  toast.success(message, { timeout: autoCloseTimer });
};

/**
 * Display a warning toast message.
 * @param message warning message.
 * @param autoCloseTimer Set the delay in ms to close the toast automatically. `Default: 5000`
 */
export const showWarningToast = (message: string, autoCloseTimer = 5000) => {
  toast.warning(message, { timeout: autoCloseTimer });
};

/**
 * Display an info toast message.
 * @param message info message.
 * @param autoCloseTimer Set the delay in ms to close the toast automatically. `Default: 5000`
 */
export const showInfoToast = (message: string, autoCloseTimer = 5000) => {
  toast.info(message, { timeout: autoCloseTimer });
};
