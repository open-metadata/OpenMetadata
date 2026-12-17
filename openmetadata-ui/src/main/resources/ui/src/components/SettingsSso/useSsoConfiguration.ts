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

import { removeSession } from '@analytics/session-utils';
import { IChangeEvent } from '@rjsf/core';
import {
  CustomValidator,
  ErrorSchema,
  FormValidation,
  getDefaultFormState,
  RJSFSchema,
} from '@rjsf/utils';
import validator from '@rjsf/validator-ajv8';
import { AxiosError } from 'axios';
import { compare } from 'fast-json-patch';
import { cloneDeep, isEmpty, merge, upperFirst } from 'lodash';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  AuthenticationConfiguration,
  AuthorizerConfiguration,
  getSSOUISchema,
  GOOGLE_SSO_DEFAULTS,
  MAX_XML_SIZE,
  NON_OIDC_SPECIFIC_FIELDS,
  OIDC_SPECIFIC_FIELDS,
  VALIDATION_STATUS,
} from '../../constants/SSO.constant';
import { User } from '../../generated/entity/teams/user';
import { SamlSSOClientConfig } from '../../generated/security/client/samlSSOClientConfig';
import { AuthProvider, ClientType } from '../../generated/settings/settings';
import { Status as TestLoginStatus } from '../../generated/system/testLoginResult';
import { useApplicationStore } from '../../hooks/useApplicationStore';
import authenticationConfigSchema from '../../jsons/configuration/authenticationConfiguration.json';
import authorizerConfigSchema from '../../jsons/configuration/authorizerConfiguration.json';
import {
  applySecurityConfiguration,
  getSecurityConfiguration,
  patchSecurityConfiguration,
  SecurityConfiguration,
  SecurityValidationResponse,
  validateSecurityConfiguration,
} from '../../rest/securityConfigAPI';
import { createScrollToErrorHandler } from '../../utils/formPureUtils';
import {
  applyManagedPathsToUiSchema,
  isPointerManaged,
  pinManagedFields,
} from '../../utils/platform/settingsSource.utils';
import {
  applySamlConfiguration,
  cleanupProviderSpecificFields,
  clearFieldError,
  createFreshFormData,
  DISPLAYED_AUTHORIZER_FALLBACKS,
  dropDisplayedDefaults,
  findChangedFields,
  getEditedFieldPaths,
  handleClientTypeChange,
  hasFieldValidationErrors,
  isValidNonBasicProvider,
  parseSamlMetadataXml,
  parseValidationErrors,
  removeRequiredFields,
  removeSchemaFields,
  updateLoadingState,
} from '../../utils/SSOUtils';
import { getErrorText } from '../../utils/StringUtils';
import { setOidcToken, setRefreshToken } from '../../utils/SwTokenStorageUtils';
import {
  showErrorToast,
  showSuccessToast,
  showWarningToast,
} from '../../utils/ToastUtils';
import {
  FormData,
  SecurityManagedPaths,
  SSOConfigurationFormProps,
  UISchemaField,
  UISchemaObject,
} from './SSOConfigurationForm/SSOConfigurationForm.interface';
import { ConfigurationCheckOutcome } from './SsoTestLogin/SsoTestLogin.interface';
import { requiresTestLogin } from './SsoTestLogin/SsoTestLogin.utils';
import { useSsoTestLogin } from './SsoTestLogin/useSsoTestLogin';

export interface UseSsoConfigurationOptions
  extends Pick<
    SSOConfigurationFormProps,
    | 'forceEditMode'
    | 'onChangeProvider'
    | 'onProviderSelect'
    | 'selectedProvider'
    | 'securityConfig'
    | 'managedPaths'
    | 'isReadOnly'
  > {
  /** Scroll parent searched for the first field error after a failed save. */
  scrollContainer?: string;
  errorSelector?: string;
}

const NO_MANAGED_PATHS: string[] = [];

// Fields a SAML metadata upload overwrites.
const SAML_METADATA_POINTERS = [
  '/samlConfiguration/idp/entityId',
  '/samlConfiguration/idp/ssoLoginUrl',
  '/samlConfiguration/idp/idpX509Certificate',
];

const HIDDEN_FIELD = { 'ui:widget': 'hidden', 'ui:hideError': true };

/**
 * java-saml applies Want Messages Signed and Want Assertions Signed only in strict mode, so the
 * form offers them only while Strict Mode is on
 * (ADR:2026-11-10-saml-security-settings-mean-what-the-form-shows).
 */
const withSamlSigningSwitchesForStrictMode = (
  samlUiSchema: UISchemaObject,
  isStrictMode: boolean
): UISchemaObject =>
  isStrictMode
    ? samlUiSchema
    : {
        ...samlUiSchema,
        security: {
          ...(samlUiSchema.security as UISchemaObject),
          wantAssertionsSigned: HIDDEN_FIELD,
          wantMessagesSigned: HIDDEN_FIELD,
        },
      };

/** What the deployment configuration leaves the admin free to change on this form. */
const getFormLocks = (
  managedPaths: SecurityManagedPaths | undefined,
  isReadOnly: boolean
) => {
  const authenticationManagedPaths =
    managedPaths?.authenticationConfiguration ?? NO_MANAGED_PATHS;
  const isSamlMetadataManaged = SAML_METADATA_POINTERS.some((pointer) =>
    isPointerManaged(authenticationManagedPaths, pointer)
  );

  return {
    authenticationManagedPaths,
    authorizerManagedPaths:
      managedPaths?.authorizerConfiguration ?? NO_MANAGED_PATHS,
    canChangeProvider:
      !isReadOnly && !isPointerManaged(authenticationManagedPaths, '/provider'),
    canUploadSamlMetadata: !isReadOnly && !isSamlMetadataManaged,
  };
};

/**
 * State and save / validate / Test Login flow of the SSO configuration form,
 * shared by the classic settings page and the profile settings modal so the
 * lock-out safeguards stay identical in both.
 */
export const useSsoConfiguration = ({
  forceEditMode = false,
  onChangeProvider,
  onProviderSelect,
  selectedProvider,
  securityConfig,
  managedPaths,
  isReadOnly = false,
  scrollContainer = '.resizable-first-panel > .overflow-y-auto',
  errorSelector = '.field-error.has-error, .form-field-error',
}: UseSsoConfigurationOptions) => {
  const { t } = useTranslation();
  const { setIsAuthenticated, setCurrentUser } = useApplicationStore();

  const [isEditMode, setIsEditMode] = useState<boolean>(false);
  const [isLoading, setIsLoading] = useState<boolean>(false);
  const [isInitializing, setIsInitializing] = useState<boolean>(true);
  const [internalData, setInternalData] = useState<FormData | undefined>();
  const [savedData, setSavedData] = useState<FormData | undefined>();
  const [currentProvider, setCurrentProvider] = useState<string | undefined>();
  const [showProviderSelector, setShowProviderSelector] =
    useState<boolean>(false);
  const [hasExistingConfig, setHasExistingConfig] = useState<boolean>(false);
  const [showForm, setShowForm] = useState<boolean>(false);
  const [showCancelModal, setShowCancelModal] = useState<boolean>(false);
  const [modalSaveLoading, setModalSaveLoading] = useState<boolean>(false);
  const [isModalSave, setIsModalSave] = useState<boolean>(false);
  const [errorClearTrigger, setErrorClearTrigger] = useState<number>(0);
  const [metadataUploadStatus, setMetadataUploadStatus] = useState<
    'success' | 'error' | null
  >(null);
  const [metadataUploadFileName, setMetadataUploadFileName] =
    useState<string>('');
  const [showTestLoginModal, setShowTestLoginModal] = useState<boolean>(false);
  const {
    isTesting: isTestingLogin,
    isAwaitingCredentials: isAwaitingTestLoginCredentials,
    configurationCheck: testLoginConfigurationCheck,
    result: testLoginResult,
    error: testLoginError,
    runTestLogin,
    submitCredentials: submitTestLoginCredentials,
    reset: resetTestLogin,
  } = useSsoTestLogin();
  // The exact candidate a Test Login last passed for: any later edit re-arms the save gate.
  const [passedTestLoginKey, setPassedTestLoginKey] = useState<string>();
  const testedPayloadKeyRef = useRef<string>();
  const fieldErrorsRef = useRef<ErrorSchema>({});
  // Fields the admin changed since the last load or save, keyed by their joined path. Only these
  // leave the form on a save; the rest of the form is RJSF-filled defaults shown for display.
  const editedPathsRef = useRef(new Map<string, string[]>());
  const markEdited = (paths: string[][]) => {
    for (const path of paths) {
      editedPathsRef.current.set(JSON.stringify(path), path);
    }
  };

  // Helper function to setup configuration state - extracted to avoid redundancy
  const setupConfigurationState = useCallback(
    (config: SecurityConfiguration) => {
      if (!isValidNonBasicProvider(config)) {
        setShowProviderSelector(true);

        return;
      }

      setHasExistingConfig(true);
      setCurrentProvider(config.authenticationConfiguration.provider);

      const configData = cloneDeep({
        authenticationConfiguration: config.authenticationConfiguration,
        authorizerConfiguration: config.authorizerConfiguration,
      });

      if (config.authenticationConfiguration.provider === AuthProvider.Saml) {
        applySamlConfiguration(configData);
      }

      // The saved snapshot is what a save compares against, so the form gets
      // its own copy and nothing done to the form can change the snapshot.
      editedPathsRef.current.clear();
      setSavedData(configData);
      setInternalData(cloneDeep(configData));
      setShowForm(true);

      if (forceEditMode) {
        setIsEditMode(true);
        setShowForm(true);
      }
    },
    [forceEditMode]
  );

  // Fetch existing configuration on mount (only if no selectedProvider is passed and no securityConfig provided)
  useEffect(() => {
    const fetchExistingConfig = async () => {
      try {
        if (selectedProvider) {
          setIsInitializing(false);

          return;
        }

        // Only fetch if no securityConfig is provided
        if (!securityConfig) {
          const response = await getSecurityConfiguration();
          const config = response.data;
          setupConfigurationState(config);
        }
      } catch {
        // No existing configuration, show provider selector
        setShowProviderSelector(true);
      } finally {
        setIsInitializing(false);
      }
    };

    // Only run if no securityConfig is provided by parent
    if (securityConfig) {
      setIsInitializing(false);
    } else {
      void fetchExistingConfig();
    }
  }, [selectedProvider, setupConfigurationState, securityConfig]);

  // Separate effect to handle securityConfig changes
  useEffect(() => {
    if (securityConfig && !selectedProvider) {
      setupConfigurationState(securityConfig);
    }
  }, [securityConfig, selectedProvider, setupConfigurationState]);

  // Handle selectedProvider prop - initialize fresh form when provider is selected
  useEffect(() => {
    if (!selectedProvider) {
      return;
    }

    // If provider is Basic, show provider selector instead
    if (selectedProvider === AuthProvider.Basic) {
      setShowProviderSelector(true);
      setShowForm(false);
      setIsEditMode(false);
      setIsInitializing(false);

      return;
    }

    // Clear all existing state first
    setHasExistingConfig(false);
    setSavedData(undefined);
    setMetadataUploadStatus(null);
    setMetadataUploadFileName('');

    // Initialize fresh form data for the selected provider
    setCurrentProvider(selectedProvider);
    setIsEditMode(true);
    setShowForm(true);
    setShowProviderSelector(false);
    setIsInitializing(false);

    // Create fresh form data using utility function
    const freshFormData = createFreshFormData(selectedProvider as AuthProvider);
    setInternalData(freshFormData);
  }, [selectedProvider]);

  const scrollToFirstError = useMemo(
    () =>
      createScrollToErrorHandler({
        scrollContainer,
        errorSelector,
        offsetTop: 100,
        delay: 100,
        behavior: 'smooth',
      }),
    [scrollContainer, errorSelector]
  );

  // Wrapper for clearFieldError to work with useCallback and ref
  const handleClearFieldError = useCallback((fieldPath: string) => {
    clearFieldError(fieldErrorsRef, fieldPath);
  }, []);

  const handleMetadataFileUpload = useCallback(
    (files: FileList) => {
      const file = files[0];
      if (!file) {
        return;
      }

      if (file.size > MAX_XML_SIZE) {
        showErrorToast(t('message.file-size-exceeded', { size: '1 MB' }));

        return;
      }

      const updateIdpFields = (fields: {
        entityId?: string;
        ssoLoginUrl?: string;
        idpX509Certificate?: string;
      }) => {
        markEdited(
          Object.keys(fields).map((field) => [
            'authenticationConfiguration',
            'samlConfiguration',
            'idp',
            field,
          ])
        );
        setInternalData((prev) => {
          if (!prev) {
            return prev;
          }

          return {
            ...prev,
            authenticationConfiguration: {
              ...prev.authenticationConfiguration,
              samlConfiguration: {
                ...prev.authenticationConfiguration?.samlConfiguration,
                idp: {
                  ...(prev.authenticationConfiguration.samlConfiguration
                    ?.idp as object),
                  ...fields,
                },
              },
            },
          };
        });
      };

      file
        .text()
        .then((xmlContent) => {
          try {
            const parsed = parseSamlMetadataXml(xmlContent);

            updateIdpFields({
              entityId: parsed.entityId,
              ssoLoginUrl: parsed.ssoLoginUrl,
              idpX509Certificate: parsed.idpX509Certificate,
            });
            setMetadataUploadFileName(file.name);
            setMetadataUploadStatus('success');
          } catch {
            updateIdpFields({
              entityId: '',
              ssoLoginUrl: '',
              idpX509Certificate: '',
            });
            setMetadataUploadFileName(file.name);
            setMetadataUploadStatus('error');
          }
        })
        .catch(() => {
          setMetadataUploadFileName(file.name);
          setMetadataUploadStatus('error');
        });
    },
    [t]
  );

  // Marks each field a validation named, so the form shows the problem where it is.
  const highlightFieldErrors = useCallback(
    (errors: Array<{ field: string; error: string }>) => {
      const fieldErrors = errors.filter(
        (e) => e.field && e.field.trim() !== ''
      );
      if (fieldErrors.length > 0) {
        // Store in ref immediately - this is what customValidate will use
        fieldErrorsRef.current = parseValidationErrors(fieldErrors);

        // Scroll to the first error field
        scrollToFirstError();
      }
    },
    [scrollToFirstError]
  );

  const handleValidationErrors = useCallback(
    (
      validationResult:
        | SecurityValidationResponse
        | { status: string; errors: Array<{ field: string; error: string }> }
    ) => {
      if (
        'errors' in validationResult &&
        Array.isArray(validationResult.errors)
      ) {
        highlightFieldErrors(validationResult.errors);

        // Show toast only for general errors (no field specified)
        const generalErrors = validationResult.errors.filter(
          (e) => !e.field || e.field.trim() === ''
        );
        for (const error of generalErrors) {
          showErrorToast(error.error);
        }
      }
    },
    [highlightFieldErrors]
  );

  const getProviderSpecificSchema = (
    provider: string | undefined,
    isConfigured = false
  ) => {
    const createSchemaWithAuth = (authSchema: Record<string, unknown>) => ({
      properties: {
        authenticationConfiguration: authSchema,
        authorizerConfiguration: authorizerConfigSchema,
      },
    });

    if (!provider) {
      return createSchemaWithAuth(authenticationConfigSchema) as RJSFSchema;
    }

    // Deep clone the schema to avoid mutating the original
    const authSchema = structuredClone(authenticationConfigSchema);

    // For configured SSO, remove providerName from required fields
    if (isConfigured) {
      removeRequiredFields(authSchema, ['providerName']);
    }

    // Provider-specific schema modifications
    if (
      [AuthProvider.Saml, AuthProvider.LDAP].includes(provider as AuthProvider)
    ) {
      removeSchemaFields(authSchema, OIDC_SPECIFIC_FIELDS);
      removeRequiredFields(authSchema, OIDC_SPECIFIC_FIELDS);
    } else if (provider === AuthProvider.CustomOidc) {
      removeSchemaFields(authSchema, NON_OIDC_SPECIFIC_FIELDS);
      removeRequiredFields(authSchema, NON_OIDC_SPECIFIC_FIELDS);
    }

    return createSchemaWithAuth(authSchema) as RJSFSchema;
  };

  const schema = useMemo(() => {
    return getProviderSpecificSchema(currentProvider, hasExistingConfig);
  }, [currentProvider, hasExistingConfig]);

  // RJSF fills schema defaults into the form data lazily, so two snapshots of one configuration can
  // differ only by defaults. Normalizing both sides before comparing keeps a re-render from reading
  // as an edit — for the stale-result check, the Test Login key, and the save gate alike.
  const normalizeFormData = useCallback(
    (data?: FormData) =>
      getDefaultFormState(validator, schema, data) as FormData | undefined,
    [schema]
  );

  // Both sides of every comparison go through exactly this pipeline; mixing the order of
  // normalizing and cleaning re-adds defaults for fields the cleanup removed.
  const comparableFormData = useCallback(
    (data?: FormData) =>
      cleanupProviderSpecificFields(
        normalizeFormData(data),
        data?.authenticationConfiguration?.provider as string
      ),
    [normalizeFormData]
  );

  // Dynamic UI schema using the optimized constants
  // Custom validate function to inject our validation errors
  const customValidate: CustomValidator<FormData> = useCallback(
    (_formData: FormData | undefined, errors: FormValidation<FormData>) => {
      if (
        !fieldErrorsRef.current ||
        Object.keys(fieldErrorsRef.current).length === 0
      ) {
        return errors;
      }

      // Helper to add error messages to form validation object
      const addErrorMessages = (
        errorMessages: string[],
        formErrorObj: FormValidation<unknown>
      ): void => {
        // Server messages can come straight from the identity provider in lower case
        // (LDAP answers "invalid credentials"); show them as sentences.
        const messages = errorMessages.map(upperFirst);
        if (typeof formErrorObj.addError === 'function') {
          for (const msg of messages) {
            formErrorObj.addError(msg);
          }
        } else {
          formErrorObj.__errors ??= [];

          formErrorObj.__errors.push(...messages);
        }
      };

      // Helper to recursively add errors from error schema to form errors
      const applyErrorsRecursively = (
        errorSchema: ErrorSchema,
        formErrors: FormValidation<unknown>
      ): void => {
        for (const [key, value] of Object.entries(errorSchema)) {
          if (key === '__errors' && Array.isArray(value)) {
            addErrorMessages(value, formErrors);
          } else if (value && typeof value === 'object') {
            const formErrorsRecord = formErrors as unknown as Record<
              string,
              FormValidation<unknown>
            >;
            formErrorsRecord[key] ??= {} as FormValidation<unknown>;
            applyErrorsRecursively(value as ErrorSchema, formErrorsRecord[key]);
          }
        }
      };

      // Helper to apply errors for a specific configuration section
      const applyConfigurationErrors = <T>(
        configKey: 'authenticationConfiguration' | 'authorizerConfiguration'
      ): void => {
        const fieldErrors = fieldErrorsRef.current?.[configKey];
        if (!fieldErrors) {
          return;
        }

        errors[configKey] ??= {} as FormValidation<T>;

        applyErrorsRecursively(
          fieldErrors,
          errors[configKey] as FormValidation<unknown>
        );
      };

      applyConfigurationErrors<AuthenticationConfiguration>(
        'authenticationConfiguration'
      );
      applyConfigurationErrors<AuthorizerConfiguration>(
        'authorizerConfiguration'
      );

      return errors;
    },
    []
  );

  const {
    authenticationManagedPaths,
    authorizerManagedPaths,
    canChangeProvider,
    canUploadSamlMetadata,
  } = getFormLocks(managedPaths, isReadOnly);

  const currentSamlConfiguration = internalData?.authenticationConfiguration
    ?.samlConfiguration as SamlSSOClientConfig | undefined;
  const isSamlStrictMode = Boolean(
    currentSamlConfiguration?.security?.strictMode
  );

  const providerUiSchema = useMemo(() => {
    if (!currentProvider) {
      return {};
    }
    const baseSchema = getSSOUISchema(currentProvider, hasExistingConfig);

    const currentClientType =
      internalData?.authenticationConfiguration?.clientType;

    const authConfig = baseSchema.authenticationConfiguration as UISchemaObject;

    // Always hide provider field since we have separate provider selection screen
    authConfig.provider = {
      'ui:widget': 'hidden',
      'ui:hideError': true,
    };

    // SAML and LDAP are always public clients, so there is no choice to show.
    if (
      currentProvider === AuthProvider.Saml ||
      currentProvider === AuthProvider.LDAP
    ) {
      authConfig.clientType = {
        'ui:widget': 'hidden',
        'ui:hideError': true,
      };
    } else if (hasExistingConfig && savedData) {
      // A saved configuration cannot switch between the public and confidential flows, but
      // admins still need to see which one is in use.
      authConfig.clientType = {
        ...(authConfig.clientType as UISchemaField),
        'ui:disabled': true,
        'ui:help': t('message.sso-client-type-locked'),
      };
    }

    // Show oidcConfiguration for confidential clients, hide for public clients
    if (currentClientType === ClientType.Public) {
      authConfig.oidcConfiguration = {
        'ui:widget': 'hidden',
        'ui:hideError': true,
      };
      // Ensure callback URL is visible for public clients
      authConfig.callbackUrl = {
        'ui:title': 'Callback URL',
        'ui:placeholder': 'e.g. https://myapp.com/callback',
      } as UISchemaObject;
      // Ensure publicKeyUrls is visible for public clients (not auto-populated)
      authConfig.publicKeyUrls = {
        'ui:title': 'Public Key URLs',
        'ui:placeholder':
          'Enter value (e.g. https://www.googleapis.com/oauth2/v3/certs) and press ENTER',
      } as UISchemaObject;
      // Ensure authority is visible for public clients
      authConfig.authority = {
        'ui:title': 'Authority',
        'ui:placeholder': 'e.g. https://accounts.google.com',
      } as UISchemaObject;
    } else if (currentClientType === ClientType.Confidential) {
      // The schema will be shown with OIDC prefixed labels from the constants
      authConfig['oidcConfiguration'] ??= {
        'ui:title': 'OIDC Configuration',
      };
      // Hide root-level clientId and callbackUrl for confidential clients since we have OIDC equivalents
      authConfig.clientId = {
        'ui:widget': 'hidden',
        'ui:hideError': true,
      };
      authConfig.callbackUrl = {
        'ui:widget': 'hidden',
        'ui:hideError': true,
      };

      // For Google, show authority even in Confidential mode
      const isGoogle = currentProvider === AuthProvider.Google;
      if (isGoogle) {
        authConfig.authority = {
          'ui:title': 'Authority',
          'ui:placeholder': GOOGLE_SSO_DEFAULTS.authority,
        } as UISchemaObject;
      }
    }

    if (currentProvider === AuthProvider.Saml) {
      authConfig.samlConfiguration = withSamlSigningSwitchesForStrictMode(
        authConfig.samlConfiguration as UISchemaObject,
        isSamlStrictMode
      );
    }

    const finalSchema = {
      ...baseSchema,
      authenticationConfiguration: {
        ...baseSchema.authenticationConfiguration,
        ...authConfig,
        'ui:classNames': 'hide-section-title',
      },
      authorizerConfiguration: {
        ...baseSchema.authorizerConfiguration,
        'ui:classNames': 'hide-section-title',
      },
    };

    return finalSchema;
  }, [
    currentProvider,
    internalData?.authenticationConfiguration?.clientType,
    hasExistingConfig,
    savedData,
    isSamlStrictMode,
    t,
  ]);

  // Fields the deployment configuration owns are shown but cannot be edited: a change to one
  // would be rejected on save.
  const uiSchema = useMemo(
    () =>
      applyManagedPathsToUiSchema(
        applyManagedPathsToUiSchema(
          providerUiSchema,
          authenticationManagedPaths,
          'authenticationConfiguration'
        ),
        authorizerManagedPaths,
        'authorizerConfiguration'
      ),
    [providerUiSchema, authenticationManagedPaths, authorizerManagedPaths]
  );

  // Handle form data changes
  const clearErrorsForChangedFields = (newFormData: FormData) => {
    // Clear field-specific errors for changed fields
    if (
      !fieldErrorsRef.current ||
      Object.keys(fieldErrorsRef.current).length === 0
    ) {
      return;
    }
    const changedFields = findChangedFields(internalData, newFormData);
    if (changedFields.length > 0) {
      for (const fieldPath of changedFields) {
        handleClearFieldError(fieldPath);
      }
      // Force form to re-render and re-validate with cleared errors
      setErrorClearTrigger((prev) => prev + 1);
    }
  };

  const handleProviderChange = (newFormData: FormData) => {
    const newProvider = newFormData?.authenticationConfiguration?.provider;
    if (newProvider && newProvider !== currentProvider) {
      setCurrentProvider(newProvider);
      onProviderSelect?.(newProvider as AuthProvider);
    }
  };

  const handleOnChange = (e: IChangeEvent<FormData>) => {
    if (!e.formData) {
      return;
    }
    const newFormData = { ...e.formData };
    const authConfig = newFormData.authenticationConfiguration;

    clearErrorsForChangedFields(newFormData);

    handleClientTypeChange(
      authConfig,
      internalData?.authenticationConfiguration?.clientType,
      authConfig?.clientType
    );

    // Normalized on both sides, RJSF filling in defaults is not an edit, while setting a field
    // back to its default still is.
    markEdited(
      getEditedFieldPaths(
        normalizeFormData(internalData),
        normalizeFormData(newFormData)
      )
    );
    setInternalData(newFormData);
    handleProviderChange(newFormData);
  };

  // Helper: Process validation error and update loading state
  const handleValidationError = useCallback(
    (
      validationResult:
        | SecurityValidationResponse
        | { status: string; errors: Array<{ field: string; error: string }> }
    ) => {
      handleValidationErrors(validationResult);
      updateLoadingState(isModalSave, setIsLoading, false);
    },
    [isModalSave, handleValidationErrors]
  );

  // Helper: Process API error response
  const handleApiError = useCallback(
    (error: unknown) => {
      if (hasFieldValidationErrors(error)) {
        handleValidationErrors(error.response.data);
      } else {
        showErrorToast(error as AxiosError);
      }
      updateLoadingState(isModalSave, setIsLoading, false);
    },
    [isModalSave, handleValidationErrors]
  );

  // Helper: Validate new SSO configuration
  const validateConfiguration = useCallback(
    async (payload: SecurityConfiguration): Promise<boolean> => {
      try {
        const validationResponse: {
          data:
            | SecurityValidationResponse
            | {
                status: string;
                errors: Array<{ field: string; error: string }>;
              };
        } = await validateSecurityConfiguration(payload);
        const validationResult = validationResponse.data;

        // Check for field-level errors (new format)
        if (
          'errors' in validationResult &&
          Array.isArray(validationResult.errors) &&
          validationResult.errors.length > 0
        ) {
          handleValidationError(validationResult);

          return false;
        }

        // Check for status-based errors (old format)
        if (
          validationResult.status === 'failed' ||
          validationResult.status !== VALIDATION_STATUS.SUCCESS
        ) {
          handleValidationError(validationResult);

          return false;
        }

        return true;
      } catch (error) {
        handleApiError(error);

        return false;
      }
    },
    [handleValidationError, handleApiError]
  );

  // Helper: Save existing configuration using PATCH. Resolves to the configuration now stored.
  const saveExistingConfiguration = useCallback(
    async (cleanedFormData: FormData): Promise<FormData | undefined> => {
      if (!savedData) {
        return undefined;
      }

      // A field the deployment owns keeps its saved value, so a stale form cannot send a change
      // the server would reject.
      const candidate = pinManagedFields(
        pinManagedFields(
          cleanedFormData,
          savedData,
          authenticationManagedPaths,
          'authenticationConfiguration'
        ),
        savedData,
        authorizerManagedPaths,
        'authorizerConfiguration'
      );
      // Edits made while the request is out land in a fresh set, so they are not lost with it.
      const sentEdits = editedPathsRef.current;
      editedPathsRef.current = new Map();
      const storedData = dropDisplayedDefaults(
        candidate,
        savedData,
        [...sentEdits.values()],
        merge(
          { authorizerConfiguration: { ...DISPLAYED_AUTHORIZER_FALLBACKS } },
          normalizeFormData(savedData)
        )
      );
      const allPatches = compare(savedData, storedData);
      try {
        if (allPatches.length > 0) {
          await patchSecurityConfiguration(allPatches);
        }
      } catch (error) {
        editedPathsRef.current = new Map([
          ...sentEdits,
          ...editedPathsRef.current,
        ]);

        throw error;
      }

      return storedData;
    },
    [
      savedData,
      normalizeFormData,
      authenticationManagedPaths,
      authorizerManagedPaths,
    ]
  );

  // Helper: Save new configuration with validation
  const saveNewConfiguration = useCallback(
    async (payload: SecurityConfiguration): Promise<boolean> => {
      const isValid = await validateConfiguration(payload);
      if (!isValid) {
        return false;
      }

      await applySecurityConfiguration(payload);

      return true;
    },
    [validateConfiguration]
  );

  // Helper: Handle post-save actions (logout or success toast)
  const handlePostSaveActions = useCallback(
    async (cleanedFormData: FormData) => {
      if (hasExistingConfig) {
        // For existing configs, update saved data and show success
        setSavedData(cleanedFormData);
        updateLoadingState(isModalSave, setIsLoading, false);
        showSuccessToast(t('message.configuration-save-success'));
      } else {
        // For new configs, clear session and redirect to signin
        try {
          sessionStorage.clear();
          localStorage.clear();
          await setOidcToken('');
          await setRefreshToken('');
          setIsAuthenticated(false);
          setCurrentUser({} as User);
          removeSession();
        } catch {
          // Silent fail for storage operations
        }
        globalThis.location.replace('/signin');
      }
    },
    [hasExistingConfig, isModalSave, t, setIsAuthenticated, setCurrentUser]
  );

  // Helper: Build the cleaned form data + security configuration payload
  const buildPayload = useCallback(():
    | { cleanedFormData: FormData; payload: SecurityConfiguration }
    | undefined => {
    const cleanedFormData = cleanupProviderSpecificFields(
      internalData,
      internalData?.authenticationConfiguration?.provider as string
    );

    if (!cleanedFormData) {
      return undefined;
    }

    const payload: SecurityConfiguration = {
      authenticationConfiguration: cleanedFormData.authenticationConfiguration,
      authorizerConfiguration: cleanedFormData.authorizerConfiguration,
    };

    return { cleanedFormData, payload };
  }, [internalData]);

  // Test Login starts with the checks a save runs (fields, reachability, credentials) and signs in
  // only when they pass. Problems tied to a field are marked in the form; the modal lists them all.
  const checkConfiguration = useCallback(
    async (
      payload: SecurityConfiguration
    ): Promise<ConfigurationCheckOutcome> => {
      fieldErrorsRef.current = {};
      setErrorClearTrigger(0);
      try {
        const { data } = await validateSecurityConfiguration(payload);
        const errors = data.errors ?? [];
        highlightFieldErrors(errors);

        return {
          passed:
            errors.length === 0 && data.status === VALIDATION_STATUS.SUCCESS,
          problems: errors.map((e) => e.error),
        };
      } catch (error) {
        const errors = hasFieldValidationErrors(error)
          ? error.response.data.errors
          : [];
        highlightFieldErrors(errors);

        return {
          passed: false,
          problems: isEmpty(errors)
            ? [
                getErrorText(
                  error as AxiosError,
                  t('message.sso-test-login-error')
                ),
              ]
            : errors.map((e) => e.error),
        };
      }
    },
    [highlightFieldErrors, t]
  );

  // Interactive round-trip: sign in via the IdP in an isolated popup and confirm
  // the resolved identity, without ever touching the admin's current session.
  const handleTestLogin = () => {
    const built = buildPayload();
    if (!built) {
      return;
    }

    testedPayloadKeyRef.current = JSON.stringify(
      comparableFormData(internalData)
    );
    resetTestLogin();
    setShowTestLoginModal(true);
    void runTestLogin(built.payload, checkConfiguration);
  };

  // Closing the modal abandons a test still in flight: its popup closes and polling stops. A pass
  // already recorded for this configuration stays.
  const handleTestLoginModalClose = () => {
    resetTestLogin();
    setShowTestLoginModal(false);
  };

  useEffect(() => {
    if (
      testLoginResult?.status === TestLoginStatus.Success &&
      testedPayloadKeyRef.current
    ) {
      setPassedTestLoginKey(testedPayloadKeyRef.current);
    }
  }, [testLoginResult]);

  const canTestLogin =
    !!currentProvider && currentProvider !== AuthProvider.Basic;

  // A new configuration, or an edit that changes how users sign in, must be proven by a passing
  // Test Login before it can be saved — saving an unproven one is how admins lock themselves out.
  // "Save anyway" remains the explicit override.
  const isSaveGatedOnTestLogin = useMemo(() => {
    const built = buildPayload();
    if (!built || !canTestLogin) {
      return false;
    }
    const candidate = comparableFormData(internalData);
    // Compare like with like, or an untouched configuration would look edited and be gated.
    const saved = hasExistingConfig ? comparableFormData(savedData) : undefined;

    return (
      requiresTestLogin(saved, candidate) &&
      passedTestLoginKey !== JSON.stringify(candidate)
    );
  }, [
    buildPayload,
    canTestLogin,
    comparableFormData,
    hasExistingConfig,
    internalData,
    passedTestLoginKey,
    savedData,
  ]);

  const testLoginGateMessage = hasExistingConfig
    ? t('message.sso-test-login-required-for-edit')
    : t('message.sso-test-login-required-before-save');

  const handleSave = async () => {
    updateLoadingState(isModalSave, setIsLoading, true);
    fieldErrorsRef.current = {};
    setErrorClearTrigger(0);

    try {
      const built = buildPayload();
      if (!built) {
        updateLoadingState(isModalSave, setIsLoading, false);

        return;
      }

      const { cleanedFormData, payload } = built;

      // Save configuration (PATCH for existing, PUT with validation for new)
      let storedData: FormData | undefined;
      try {
        if (hasExistingConfig && savedData) {
          storedData = await saveExistingConfiguration(cleanedFormData);
        } else if (await saveNewConfiguration(payload)) {
          storedData = cleanedFormData;
        }

        if (!storedData) {
          return;
        }
      } catch (error) {
        handleApiError(error);

        return;
      }

      // Handle post-save actions
      await handlePostSaveActions(storedData);
    } catch (error) {
      const errorMessage =
        error instanceof Error
          ? error.message
          : t('message.configuration-save-failed');
      showErrorToast(errorMessage);
      updateLoadingState(isModalSave, setIsLoading, false);
    } finally {
      updateLoadingState(isModalSave, setIsLoading, false);
    }
  };

  const handleCancelConfirm = () => {
    setShowCancelModal(false);
    fieldErrorsRef.current = {};
    setErrorClearTrigger(0);

    // For existing/configured SSO, discard changes and stay on the same page
    if (hasExistingConfig && savedData) {
      editedPathsRef.current.clear();
      setInternalData(savedData);

      return;
    }

    // For new SSO setup, reset to provider selection
    setShowProviderSelector(true);
    setShowForm(false);
    setIsEditMode(false);
    setCurrentProvider(undefined);
    setInternalData(undefined);
    setSavedData(undefined);
    setHasExistingConfig(false);

    // Notify parent component about change
    if (onChangeProvider) {
      onChangeProvider();
    }
  };

  const handleCancelModalClose = () => {
    setShowCancelModal(false);
  };

  // Handle cancel button click
  const handleCancelClick = () => {
    // Always show the modal - let the user decide what they want to do
    setShowCancelModal(true);
  };

  const handleSaveAndExit = async () => {
    // The unsaved-changes modal must not become a way around the Test Login gate; "Save anyway"
    // on the form stays the only override.
    if (isSaveGatedOnTestLogin) {
      setShowCancelModal(false);
      showWarningToast(testLoginGateMessage);

      return;
    }

    setModalSaveLoading(true);
    setIsModalSave(true);

    try {
      if (internalData) {
        await handleSave();
      }

      setShowCancelModal(false);
      setModalSaveLoading(false);
      setIsModalSave(false);

      // If existing config is present, just save and do nothing (stay on form)
      if (hasExistingConfig) {
        // For existing config, just close modal and stay on form - no logout process
        return;
      }

      // If fresh/new form, proceed with logout process and redirect
      // This will trigger the logout and sign-in redirect process
      handleCancelConfirm();
    } catch {
      setShowCancelModal(false);
      setModalSaveLoading(false);
      setIsModalSave(false);
    }
  };

  const handleProviderSelect = (provider: AuthProvider) => {
    // If selecting a new provider when one already exists, don't overwrite the saved data
    setCurrentProvider(provider);
    setShowProviderSelector(false);
    setShowForm(true);
    setIsEditMode(true);

    if (onProviderSelect) {
      onProviderSelect(provider);
    }

    // Create fresh form data using utility function
    const freshFormData = createFreshFormData(provider);
    setInternalData(freshFormData);
  };

  return {
    isEditMode,
    isLoading,
    isInitializing,
    internalData,
    savedData,
    comparableFormData,
    currentProvider,
    showProviderSelector,
    hasExistingConfig,
    showForm,
    showCancelModal,
    modalSaveLoading,
    errorClearTrigger,
    metadataUploadStatus,
    setMetadataUploadStatus,
    metadataUploadFileName,
    showTestLoginModal,
    isTestingLogin,
    isAwaitingTestLoginCredentials,
    testLoginConfigurationCheck,
    testLoginResult,
    testLoginError,
    submitTestLoginCredentials,
    fieldErrorsRef,
    schema,
    uiSchema,
    canChangeProvider,
    canUploadSamlMetadata,
    customValidate,
    canTestLogin,
    isSaveGatedOnTestLogin,
    testLoginGateMessage,
    handleClearFieldError,
    handleMetadataFileUpload,
    handleOnChange,
    handleTestLogin,
    handleTestLoginModalClose,
    handleSave,
    handleCancelConfirm,
    handleCancelModalClose,
    handleCancelClick,
    handleSaveAndExit,
    handleProviderSelect,
  };
};
