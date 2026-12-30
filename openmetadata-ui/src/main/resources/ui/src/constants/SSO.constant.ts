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

import { ClientType } from '../generated/configuration/securityConfiguration';
import i18next from '../utils/i18next/LocalUtil';
import {
  getAuthorityUrl,
  getCallbackUrl,
  getServerUrl,
} from '../utils/SSOURLUtils';

const OIDC_CALLBACK_URL_TITLE = 'OIDC Callback URL';
// Its title is read when the form schema is built, like the SAML titles below.
const getEnableSelfSignupField = () => ({
  get 'ui:title'() {
    return i18next.t('label.enable-self-signup');
  },
});
const AUTO_GENERATED_CALLBACK_URL_HELP =
  'Auto-generated callback URL. Copy this and register it as Redirect URI in your OIDC provider configuration.';

export const MAX_XML_SIZE = 1 * 1024 * 1024;

// Default callback URL for SSO configuration
export const DEFAULT_CALLBACK_URL = getCallbackUrl();

// OIDC-specific default values
export const OIDC_SSO_DEFAULTS = {
  tokenValidity: 3600,
  serverUrl: getServerUrl(),
  callbackUrl: getCallbackUrl(),
  sessionExpiry: 604800,
  preferredJwsAlgorithm: 'RS256',
  responseType: 'code',
  tokenValidationAlgorithm: 'RS256',
};

// Google-specific default values
export const GOOGLE_SSO_DEFAULTS = {
  authority: 'https://accounts.google.com',
  publicKeyUrls: ['https://www.googleapis.com/oauth2/v3/certs'],
  discoveryUri: 'https://accounts.google.com/.well-known/openid-configuration',
};

// Example values for the fields whose format depends on the identity provider. Providers
// without an entry (LDAP, SAML, basic) don't show these fields.
export const SSO_PROVIDER_PLACEHOLDERS: Record<
  string,
  {
    authority: string;
    clientId: string;
    discoveryUri: string;
    publicKeyUrl: string;
  }
> = {
  google: {
    authority: GOOGLE_SSO_DEFAULTS.authority,
    clientId: '123456890-abcdef.apps.googleusercontent.com',
    discoveryUri: GOOGLE_SSO_DEFAULTS.discoveryUri,
    publicKeyUrl: GOOGLE_SSO_DEFAULTS.publicKeyUrls[0],
  },
  azure: {
    authority: 'https://login.microsoftonline.com/{tenant-id}',
    clientId: '11111111-2222-3333-4444-555555555555',
    discoveryUri:
      'https://login.microsoftonline.com/{tenant-id}/v2.0/.well-known/openid-configuration',
    publicKeyUrl:
      'https://login.microsoftonline.com/{tenant-id}/discovery/v2.0/keys',
  },
  okta: {
    authority: 'https://dev-123456.okta.com/oauth2/default',
    clientId: '0oa1b2c3d4e5f6g7h8i9',
    discoveryUri:
      'https://dev-123456.okta.com/oauth2/default/.well-known/openid-configuration',
    publicKeyUrl: 'https://dev-123456.okta.com/oauth2/default/v1/keys',
  },
  auth0: {
    authority: 'https://dev-abc123.us.auth0.com',
    clientId: 'aBcD1234eFgH5678iJkL9012mNoP3456',
    discoveryUri:
      'https://dev-abc123.us.auth0.com/.well-known/openid-configuration',
    publicKeyUrl: 'https://dev-abc123.us.auth0.com/.well-known/jwks.json',
  },
  'aws-cognito': {
    authority:
      'https://cognito-idp.us-east-1.amazonaws.com/us-east-1_ABC123DEF',
    clientId: '1a2b3c4d5e6f7g8h9i0j1k2l3m',
    discoveryUri:
      'https://cognito-idp.us-east-1.amazonaws.com/us-east-1_ABC123DEF/.well-known/openid-configuration',
    publicKeyUrl:
      'https://cognito-idp.us-east-1.amazonaws.com/us-east-1_ABC123DEF/.well-known/jwks.json',
  },
  'custom-oidc': {
    authority: 'https://idp.company.com',
    clientId: 'openmetadata',
    discoveryUri: 'https://idp.company.com/.well-known/openid-configuration',
    publicKeyUrl: 'https://idp.company.com/.well-known/jwks.json',
  },
};

const getExamplePlaceholder = (value: string) =>
  i18next.t('message.example-value', { value });

// Public clients show publicKeyUrls and authority, which confidential clients get from discovery
// Without an example, the array field falls back to its own "press Enter" hint.
export const getPublicClientUISchema = (provider: string) => {
  const examples = SSO_PROVIDER_PLACEHOLDERS[provider];

  return {
    publicKeyUrls: {
      'ui:title': 'Public Key URLs',
      ...(examples && {
        'ui:placeholder': i18next.t(
          'message.enter-value-example-and-press-enter',
          {
            value: examples.publicKeyUrl,
          }
        ),
      }),
    },
    authority: {
      'ui:title': 'Authority',
      ...(examples && {
        'ui:placeholder': getExamplePlaceholder(examples.authority),
      }),
    },
  };
};

// SAML-specific default values
export const SAML_SSO_DEFAULTS = {
  authority: getAuthorityUrl(),
  clientType: 'public',
  jwtPrincipalClaims: ['email', 'preferred_username', 'sub'],
  idp: {
    authorityUrl: '',
  },
  sp: {
    entityId: getServerUrl(),
    acs: getCallbackUrl(),
    callback: getCallbackUrl(),
  },
};

// Provider-specific schema field lists
export const OIDC_SPECIFIC_FIELDS = [
  'callbackUrl',
  'clientId',
  'authority',
  'publicKeyUrls',
];

export const NON_OIDC_SPECIFIC_FIELDS = [
  'ldapConfiguration',
  'samlConfiguration',
  'clientType',
];

// Common UI field configurations to reduce duplication
export const COMMON_UI_FIELDS = {
  clientId: {
    'ui:title': 'Client ID',
  },
  clientSecret: {
    'ui:title': 'Client Secret',
    'ui:widget': 'password',
    'ui:placeholder': 'Enter your client secret',
  },
  oidcClientId: {
    'ui:title': 'OIDC Client ID',
  },
  oidcClientSecret: {
    'ui:title': 'OIDC Client Secret',
    'ui:widget': 'password',
    'ui:placeholder': 'Enter your OIDC client secret',
  },
  oidcScope: {
    'ui:title': 'OIDC Request Scopes',
    'ui:placeholder':
      'Enter scope (e.g. openid, email, profile) and press ENTER',
    'ui:field': 'ArrayField',
  },
  oidcDiscoveryUri: {
    'ui:title': 'OIDC Discovery URI',
  },
  oidcCallbackUrl: {
    'ui:title': OIDC_CALLBACK_URL_TITLE,
    'ui:placeholder': 'e.g. https://myapp.com/callback',
  },
  oidcTenant: {
    'ui:title': 'OIDC Tenant',
    'ui:placeholder': 'e.g. your-tenant-id',
  },
  // Additional common OIDC fields
  oidcConfiguration: { 'ui:title': 'OIDC Configuration' },
  oidcIdpType: { 'ui:title': 'OIDC IDP Type' },
  oidcUseNonce: { 'ui:title': 'OIDC Use Nonce' },
  oidcPreferredJwsAlgorithm: { 'ui:title': 'OIDC Preferred JWS Algorithm' },
  oidcResponseType: { 'ui:title': 'OIDC Response Type' },
  oidcDisablePkce: { 'ui:title': 'OIDC Disable PKCE' },
  oidcMaxClockSkew: { 'ui:title': 'OIDC Max Clock Skew' },
  oidcClientAuthenticationMethod: {
    'ui:title': 'OIDC Client Authentication Method',
  },
  // The browser holds the identity provider's own ID token, so its lifetime is the provider's
  // and sessions always follow the provider: both settings are ignored for OIDC.
  oidcTokenValidity: { 'ui:widget': 'hidden', 'ui:hideError': true },
  // The server reads custom parameters as numbered pairs (customParamKey1, customParamValue1, …),
  // which the form has no editor for, so it showed only an empty heading. Hiding it keeps any
  // saved value on save.
  oidcCustomParameters: { 'ui:widget': 'hidden', 'ui:hideError': true },
  oidcMaxAge: { 'ui:title': 'OIDC Max Age' },
  oidcPrompt: { 'ui:title': 'OIDC Prompt' },
  oidcSessionExpiry: { 'ui:title': 'OIDC Session Expiry' },
  oidcEndSessionWithProvider: { 'ui:widget': 'hidden', 'ui:hideError': true },
  // Common non-OIDC fields
  authority: {
    'ui:title': 'Authority',
  },
  callbackUrl: {
    'ui:title': 'Callback URL',
    'ui:placeholder': 'e.g. https://myapp.com/callback',
  },
  publicKeyUrls: {
    'ui:title': 'Public Key URLs',
  },
};

// Providers whose client authentication method the form fills in (client_secret_post) show it
// read-only, so the OIDC settings are complete. Its help is read when the form schema is built.
const getFixedClientAuthenticationMethodField = () => ({
  ...COMMON_UI_FIELDS.oidcClientAuthenticationMethod,
  'ui:disabled': true,
  get 'ui:help'() {
    return i18next.t('message.sso-client-authentication-method-fixed');
  },
});

// Common hidden fields for all providers
export const COMMON_HIDDEN_FIELDS = {
  responseType: { 'ui:widget': 'hidden', 'ui:hideError': true },
  forceSecureSessionCookie: { 'ui:widget': 'hidden', 'ui:hideError': true },
};

// Authorizer hidden fields
export const AUTHORIZER_HIDDEN_FIELDS = {
  testPrincipals: {
    'ui:widget': 'hidden',
    'ui:hideError': true,
  },
};

// LDAP Configuration UI Schema
export const LDAP_UI_SCHEMA = {
  ldapConfiguration: {
    'ui:title': 'LDAP Configuration',
    host: {
      'ui:title': 'LDAP Host',
      'ui:placeholder': 'e.g. ldap.example.com',
    },
    port: {
      'ui:title': 'LDAP Port',
      'ui:placeholder': 'e.g. 389 or 636',
    },
    dnAdminPrincipal: {
      'ui:title': 'Admin Principal DN',
      'ui:placeholder': 'e.g. cn=admin,dc=example,dc=com',
    },
    dnAdminPassword: {
      'ui:title': 'Admin Password',
      'ui:widget': 'password',
      'ui:placeholder': 'Enter LDAP admin password',
    },
    userBaseDN: {
      'ui:title': 'User Base DN',
      'ui:placeholder': 'e.g. ou=users,dc=example,dc=com',
    },
    groupBaseDN: {
      'ui:title': 'Group Base DN',
      'ui:placeholder': 'e.g. ou=groups,dc=example,dc=com',
    },
    sslEnabled: { 'ui:title': 'Enable SSL' },
    maxPoolSize: { 'ui:title': 'Max Pool Size' },
    isFullDn: { 'ui:title': 'Full DN Required' },
    roleAdminName: { 'ui:title': 'Admin Role Name' },
    allAttributeName: { 'ui:title': 'All Attribute Name' },
    mailAttributeName: { 'ui:title': 'Mail Attribute Name' },
    usernameAttributeName: { 'ui:widget': 'hidden', 'ui:hideError': true },
    groupAttributeName: { 'ui:title': 'Group Attribute Name' },
    groupAttributeValue: { 'ui:title': 'Group Attribute Value' },
    groupMemberAttributeName: { 'ui:title': 'Group Member Attribute Name' },
    recursiveGroupMembership: {
      'ui:title': 'Recursive Group Membership',
      'ui:help':
        'Enable this for Active Directory nested groups. OpenMetadata will use AD transitive membership matching when checking role mappings.',
    },
    authRolesMapping: {
      'ui:title': 'Auth Roles Mapping',
      'ui:widget': 'LdapRoleMappingWidget',
      'ui:help': `Map LDAP groups to ${i18next.t(
        'label.brand-name'
      )} roles. Users in mapped LDAP groups will automatically be assigned the corresponding roles.`,
    },
    authReassignRoles: {
      'ui:title': 'Auth Reassign Roles',
      'ui:field': 'RolesSelectField',
      'ui:placeholder': 'Select roles to reassign to users on every login',
    },
    // Show truststoreConfigType when SSL is enabled
    truststoreConfigType: {
      'ui:title': 'Trust Store Config Type',
    },
    trustStoreConfig: {
      'ui:title': 'Trust Store Configuration',
      customTrustManagerConfig: {
        'ui:title':
          'Custom Trust Store Settings (Use when Trust Store Config Type = CustomTrustStore)',
        trustStoreFilePath: {
          'ui:title': 'Trust Store File Path',
          'ui:placeholder': '/opt/openmetadata/certs/ldap-truststore.jks',
        },
        trustStoreFilePassword: {
          'ui:title': 'Trust Store Password',
          'ui:widget': 'password',
        },
        trustStoreFileFormat: {
          'ui:title': 'Trust Store Format',
          'ui:placeholder': 'JKS',
        },
        verifyHostname: {
          'ui:title': 'Verify Hostname',
        },
        examineValidityDates: {
          'ui:title': 'Check Certificate Validity',
        },
      },
      hostNameConfig: {
        'ui:title':
          'Hostname Settings (Use when Trust Store Config Type = HostName)',
        allowWildCards: {
          'ui:title': 'Allow Wildcards',
        },
        acceptableHostNames: {
          'ui:title': 'Acceptable Host Names',
          'ui:options': {
            addable: true,
          },
        },
      },
      trustAllConfig: {
        'ui:title':
          'Trust All Settings (Use when Trust Store Config Type = TrustAll)',
        examineValidityDates: {
          'ui:title': 'Check Certificate Validity',
        },
      },
      jvmDefaultConfig: {
        'ui:title':
          'JVM Default Settings (Use when Trust Store Config Type = JVMDefault)',
        verifyHostname: {
          'ui:title': 'Verify Hostname',
        },
      },
    },
  },
  // Hide other provider configs for LDAP
  samlConfiguration: { 'ui:widget': 'hidden', 'ui:hideError': true },
  oidcConfiguration: { 'ui:widget': 'hidden', 'ui:hideError': true },
  // Hide universal settings managed in overview tab
  enableSelfSignup: getEnableSelfSignupField(),
  // Hide clientType for LDAP as it defaults to public
  clientType: { 'ui:widget': 'hidden', 'ui:hideError': true },
  // Hide jwtPrincipalClaims for LDAP - default value auto-filled to prevent lockouts
  jwtPrincipalClaims: { 'ui:widget': 'hidden', 'ui:hideError': true },
  // Hide jwtPrincipalClaimsMapping for LDAP - not needed
  jwtPrincipalClaimsMapping: { 'ui:widget': 'hidden', 'ui:hideError': true },
  // Hide jwtTeamClaimMapping for LDAP - uses LDAP group mapping instead
  jwtTeamClaimMapping: { 'ui:widget': 'hidden', 'ui:hideError': true },
  // Hide publicKeyUrls for LDAP - uses internal LocalJwkProvider
  publicKeyUrls: { 'ui:widget': 'hidden', 'ui:hideError': true },
  // Hide tokenValidationAlgorithm for LDAP - global setting, default RS256 works correctly
  tokenValidationAlgorithm: { 'ui:widget': 'hidden', 'ui:hideError': true },
};

// SAML Configuration UI Schema. Titles and help texts are getters so the language is read when
// the form schema is built, not when this module loads (locales are loaded after startup).
export const SAML_UI_SCHEMA = {
  samlConfiguration: {
    get 'ui:title'() {
      return i18next.t('label.entity-configuration', { entity: 'SAML' });
    },
    debugMode: {
      get 'ui:title'() {
        return i18next.t('label.debug-mode');
      },
    },
    idp: {
      get 'ui:title'() {
        return i18next.t('label.identity-provider-idp');
      },
      entityId: {
        get 'ui:title'() {
          return i18next.t('label.provider-entity-id', { provider: 'IdP' });
        },
      },
      ssoLoginUrl: {
        get 'ui:title'() {
          return i18next.t('label.idp-sso-login-url');
        },
      },
      authorityUrl: {
        'ui:widget': 'hidden',
        'ui:hideError': true,
      },
      idpX509Certificate: {
        get 'ui:title'() {
          return i18next.t('label.provider-x509-certificate', {
            provider: 'IdP',
          });
        },
        'ui:widget': 'textarea',
      },
      nameId: {
        get 'ui:title'() {
          return i18next.t('label.name-id-format');
        },
      },
    },
    sp: {
      get 'ui:title'() {
        return i18next.t('label.service-provider-sp');
      },
      entityId: {
        get 'ui:title'() {
          return i18next.t('label.provider-entity-id', { provider: 'SP' });
        },
        get 'ui:help'() {
          return i18next.t('message.saml-sp-entity-id-help');
        },
      },
      acs: {
        get 'ui:title'() {
          return i18next.t('label.assertion-consumer-service-url');
        },
        get 'ui:help'() {
          return i18next.t('message.saml-acs-url-help');
        },
      },
      callback: { 'ui:widget': 'hidden', 'ui:hideError': true },
      spX509Certificate: {
        get 'ui:title'() {
          return i18next.t('label.provider-x509-certificate', {
            provider: 'SP',
          });
        },
        'ui:widget': 'textarea',
      },
      spPrivateKey: {
        get 'ui:title'() {
          return i18next.t('label.sp-private-key');
        },
        'ui:widget': 'textarea',
      },
    },
    security: {
      get 'ui:title'() {
        return i18next.t('label.entity-configuration', {
          entity: i18next.t('label.security'),
        });
      },
      strictMode: {
        get 'ui:title'() {
          return i18next.t('label.strict-mode');
        },
      },
      tokenValidity: {
        get 'ui:title'() {
          return i18next.t('label.token-validity-seconds');
        },
        'ui:options': { inputType: 'number' },
      },
      wantAssertionsSigned: {
        get 'ui:title'() {
          return i18next.t('label.want-assertions-signed');
        },
      },
      wantMessagesSigned: {
        get 'ui:title'() {
          return i18next.t('label.want-messages-signed');
        },
      },
      sendSignedAuthRequest: {
        get 'ui:title'() {
          return i18next.t('label.send-signed-auth-request');
        },
      },
      // Hide unwanted security fields
      validateXml: { 'ui:widget': 'hidden', 'ui:hideError': true },
      sendEncryptedNameId: { 'ui:widget': 'hidden', 'ui:hideError': true },
      signSpMetadata: { 'ui:widget': 'hidden', 'ui:hideError': true },
      wantAssertionEncrypted: {
        get 'ui:title'() {
          return i18next.t('label.require-encrypted-assertions');
        },
      },
      keyStoreFilePath: { 'ui:widget': 'hidden', 'ui:hideError': true },
      keyStoreAlias: { 'ui:widget': 'hidden', 'ui:hideError': true },
      keyStorePassword: { 'ui:widget': 'hidden', 'ui:hideError': true },
    },
  },
  // Hide LDAP/OIDC specific fields for SAML
  ldapConfiguration: { 'ui:widget': 'hidden', 'ui:hideError': true },
  oidcConfiguration: { 'ui:widget': 'hidden', 'ui:hideError': true },
  tokenValidationAlgorithm: { 'ui:widget': 'hidden', 'ui:hideError': true },
  // Hide jwtPrincipalClaims for SAML - default value auto-filled to prevent lockouts
  jwtPrincipalClaims: { 'ui:widget': 'hidden', 'ui:hideError': true },
  // Hide jwtPrincipalClaimsMapping for SAML - not used in SAML flow
  jwtPrincipalClaimsMapping: { 'ui:widget': 'hidden', 'ui:hideError': true },
  // Hide jwtTeamClaimMapping for SAML - not used in SAML flow
  jwtTeamClaimMapping: { 'ui:widget': 'hidden', 'ui:hideError': true },
  enableSelfSignup: getEnableSelfSignupField(),
  // Hide clientType for SAML as it defaults to public
  clientType: { 'ui:widget': 'hidden', 'ui:hideError': true },
  // Hide root level authority and callbackUrl for SAML - will be managed via IDP/SP sections
  authority: { 'ui:widget': 'hidden', 'ui:hideError': true },
  clientId: COMMON_UI_FIELDS.clientId,
  callbackUrl: { 'ui:widget': 'hidden', 'ui:hideError': true },
  // Hide publicKeyUrls for SAML - uses internal LocalJwkProvider
  publicKeyUrls: { 'ui:widget': 'hidden', 'ui:hideError': true },
};

// OIDC Configuration UI Schema
export const OIDC_UI_SCHEMA = {
  oidcConfiguration: {
    ...COMMON_UI_FIELDS.oidcConfiguration,
    type: COMMON_UI_FIELDS.oidcIdpType,
    id: COMMON_UI_FIELDS.oidcClientId,
    secret: COMMON_UI_FIELDS.oidcClientSecret,
    scope: COMMON_UI_FIELDS.oidcScope,
    discoveryUri: COMMON_UI_FIELDS.oidcDiscoveryUri,
    useNonce: COMMON_UI_FIELDS.oidcUseNonce,
    preferredJwsAlgorithm: { 'ui:widget': 'hidden', 'ui:hideError': true },
    responseType: { 'ui:widget': 'hidden', 'ui:hideError': true },
    disablePkce: COMMON_UI_FIELDS.oidcDisablePkce,
    maxClockSkew: COMMON_UI_FIELDS.oidcMaxClockSkew,
    clientAuthenticationMethod: COMMON_UI_FIELDS.oidcClientAuthenticationMethod,
    tokenValidity: COMMON_UI_FIELDS.oidcTokenValidity,
    customParams: COMMON_UI_FIELDS.oidcCustomParameters,
    tenant: COMMON_UI_FIELDS.oidcTenant,
    serverUrl: { 'ui:widget': 'hidden', 'ui:hideError': true },
    callbackUrl: {
      'ui:title': OIDC_CALLBACK_URL_TITLE,
      'ui:readonly': true,
      'ui:help': AUTO_GENERATED_CALLBACK_URL_HELP,
    },
    maxAge: COMMON_UI_FIELDS.oidcMaxAge,
    prompt: COMMON_UI_FIELDS.oidcPrompt,
    sessionExpiry: COMMON_UI_FIELDS.oidcSessionExpiry,
    endSessionWithProvider: COMMON_UI_FIELDS.oidcEndSessionWithProvider,
  },
  // Hide LDAP/SAML specific fields for OIDC
  ldapConfiguration: { 'ui:widget': 'hidden', 'ui:hideError': true },
  samlConfiguration: { 'ui:widget': 'hidden', 'ui:hideError': true },
  tokenValidationAlgorithm: { 'ui:widget': 'hidden', 'ui:hideError': true },
  // Hide publicKeyUrls - auto-populated from OIDC discovery document for confidential clients
  publicKeyUrls: { 'ui:widget': 'hidden', 'ui:hideError': true },
};

// Standard OAuth/OIDC providers (Auth0, AWS Cognito) - clientAuthenticationMethod read-only, tenant hidden
export const STANDARD_OAUTH_UI_SCHEMA = {
  ldapConfiguration: { 'ui:widget': 'hidden', 'ui:hideError': true },
  samlConfiguration: { 'ui:widget': 'hidden', 'ui:hideError': true },
  oidcConfiguration: {
    ...COMMON_UI_FIELDS.oidcConfiguration,
    type: { 'ui:widget': 'hidden', 'ui:hideError': true },
    id: COMMON_UI_FIELDS.oidcClientId,
    secret: COMMON_UI_FIELDS.oidcClientSecret,
    scope: COMMON_UI_FIELDS.oidcScope,
    discoveryUri: COMMON_UI_FIELDS.oidcDiscoveryUri,
    useNonce: COMMON_UI_FIELDS.oidcUseNonce,
    preferredJwsAlgorithm: { 'ui:widget': 'hidden', 'ui:hideError': true },
    responseType: { 'ui:widget': 'hidden', 'ui:hideError': true },
    disablePkce: COMMON_UI_FIELDS.oidcDisablePkce,
    maxClockSkew: COMMON_UI_FIELDS.oidcMaxClockSkew,
    clientAuthenticationMethod: getFixedClientAuthenticationMethodField(),
    tokenValidity: COMMON_UI_FIELDS.oidcTokenValidity,
    customParams: COMMON_UI_FIELDS.oidcCustomParameters,
    tenant: { 'ui:widget': 'hidden', 'ui:hideError': true },
    serverUrl: { 'ui:widget': 'hidden', 'ui:hideError': true },
    callbackUrl: {
      'ui:title': OIDC_CALLBACK_URL_TITLE,
      'ui:readonly': true,
      'ui:help': AUTO_GENERATED_CALLBACK_URL_HELP,
    },
    maxAge: COMMON_UI_FIELDS.oidcMaxAge,
    prompt: COMMON_UI_FIELDS.oidcPrompt,
    sessionExpiry: COMMON_UI_FIELDS.oidcSessionExpiry,
    endSessionWithProvider: COMMON_UI_FIELDS.oidcEndSessionWithProvider,
  },
  tokenValidationAlgorithm: { 'ui:widget': 'hidden', 'ui:hideError': true },
  enableSelfSignup: getEnableSelfSignupField(),
  // Hide publicKeyUrls - auto-populated from OIDC discovery document for confidential clients
  publicKeyUrls: { 'ui:widget': 'hidden', 'ui:hideError': true },
};

// Azure-specific UI schema with required tenant for confidential client
export const AZURE_OAUTH_UI_SCHEMA = {
  ldapConfiguration: { 'ui:widget': 'hidden', 'ui:hideError': true },
  samlConfiguration: { 'ui:widget': 'hidden', 'ui:hideError': true },
  oidcConfiguration: {
    ...COMMON_UI_FIELDS.oidcConfiguration,
    type: { 'ui:widget': 'hidden', 'ui:hideError': true },
    id: COMMON_UI_FIELDS.oidcClientId,
    secret: COMMON_UI_FIELDS.oidcClientSecret,
    scope: COMMON_UI_FIELDS.oidcScope,
    discoveryUri: COMMON_UI_FIELDS.oidcDiscoveryUri,
    useNonce: COMMON_UI_FIELDS.oidcUseNonce,
    preferredJwsAlgorithm: { 'ui:widget': 'hidden', 'ui:hideError': true },
    responseType: { 'ui:widget': 'hidden', 'ui:hideError': true },
    disablePkce: COMMON_UI_FIELDS.oidcDisablePkce,
    maxClockSkew: COMMON_UI_FIELDS.oidcMaxClockSkew,
    clientAuthenticationMethod: getFixedClientAuthenticationMethodField(),
    tokenValidity: COMMON_UI_FIELDS.oidcTokenValidity,
    customParams: COMMON_UI_FIELDS.oidcCustomParameters,
    tenant: COMMON_UI_FIELDS.oidcTenant,
    serverUrl: { 'ui:widget': 'hidden', 'ui:hideError': true },
    callbackUrl: {
      'ui:title': OIDC_CALLBACK_URL_TITLE,
      'ui:readonly': true,
      'ui:help': AUTO_GENERATED_CALLBACK_URL_HELP,
    },
    maxAge: COMMON_UI_FIELDS.oidcMaxAge,
    prompt: COMMON_UI_FIELDS.oidcPrompt,
    sessionExpiry: COMMON_UI_FIELDS.oidcSessionExpiry,
    endSessionWithProvider: COMMON_UI_FIELDS.oidcEndSessionWithProvider,
  },
  tokenValidationAlgorithm: { 'ui:widget': 'hidden', 'ui:hideError': true },
  enableSelfSignup: getEnableSelfSignupField(),
  // Hide publicKeyUrls - auto-populated from OIDC discovery document for confidential clients
  publicKeyUrls: { 'ui:widget': 'hidden', 'ui:hideError': true },
};

// Okta-specific UI schema - keeps clientAuthenticationMethod visible, hides tenant
export const OKTA_OAUTH_UI_SCHEMA = {
  ldapConfiguration: { 'ui:widget': 'hidden', 'ui:hideError': true },
  samlConfiguration: { 'ui:widget': 'hidden', 'ui:hideError': true },
  oidcConfiguration: {
    ...COMMON_UI_FIELDS.oidcConfiguration,
    type: { 'ui:widget': 'hidden', 'ui:hideError': true },
    id: COMMON_UI_FIELDS.oidcClientId,
    secret: COMMON_UI_FIELDS.oidcClientSecret,
    scope: COMMON_UI_FIELDS.oidcScope,
    discoveryUri: COMMON_UI_FIELDS.oidcDiscoveryUri,
    useNonce: COMMON_UI_FIELDS.oidcUseNonce,
    preferredJwsAlgorithm: { 'ui:widget': 'hidden', 'ui:hideError': true },
    responseType: { 'ui:widget': 'hidden', 'ui:hideError': true },
    disablePkce: COMMON_UI_FIELDS.oidcDisablePkce,
    maxClockSkew: COMMON_UI_FIELDS.oidcMaxClockSkew,
    clientAuthenticationMethod: COMMON_UI_FIELDS.oidcClientAuthenticationMethod,
    tokenValidity: COMMON_UI_FIELDS.oidcTokenValidity,
    customParams: COMMON_UI_FIELDS.oidcCustomParameters,
    tenant: { 'ui:widget': 'hidden', 'ui:hideError': true },
    serverUrl: { 'ui:widget': 'hidden', 'ui:hideError': true },
    callbackUrl: {
      'ui:title': OIDC_CALLBACK_URL_TITLE,
      'ui:readonly': true,
      'ui:help': AUTO_GENERATED_CALLBACK_URL_HELP,
    },
    maxAge: COMMON_UI_FIELDS.oidcMaxAge,
    prompt: COMMON_UI_FIELDS.oidcPrompt,
    sessionExpiry: COMMON_UI_FIELDS.oidcSessionExpiry,
    endSessionWithProvider: COMMON_UI_FIELDS.oidcEndSessionWithProvider,
  },
  tokenValidationAlgorithm: { 'ui:widget': 'hidden', 'ui:hideError': true },
  enableSelfSignup: getEnableSelfSignupField(),
  // Hide publicKeyUrls - auto-populated from OIDC discovery document for confidential clients
  publicKeyUrls: { 'ui:widget': 'hidden', 'ui:hideError': true },
};

// Google-specific UI schema
export const GOOGLE_OAUTH_UI_SCHEMA = {
  ldapConfiguration: { 'ui:widget': 'hidden', 'ui:hideError': true },
  samlConfiguration: { 'ui:widget': 'hidden', 'ui:hideError': true },
  oidcConfiguration: {
    ...COMMON_UI_FIELDS.oidcConfiguration,
    type: { 'ui:widget': 'hidden', 'ui:hideError': true },
    id: COMMON_UI_FIELDS.oidcClientId,
    secret: COMMON_UI_FIELDS.oidcClientSecret,
    scope: COMMON_UI_FIELDS.oidcScope,
    discoveryUri: COMMON_UI_FIELDS.oidcDiscoveryUri,
    useNonce: COMMON_UI_FIELDS.oidcUseNonce,
    preferredJwsAlgorithm: { 'ui:widget': 'hidden', 'ui:hideError': true },
    responseType: { 'ui:widget': 'hidden', 'ui:hideError': true },
    disablePkce: COMMON_UI_FIELDS.oidcDisablePkce,
    maxClockSkew: COMMON_UI_FIELDS.oidcMaxClockSkew,
    clientAuthenticationMethod: getFixedClientAuthenticationMethodField(),
    tokenValidity: COMMON_UI_FIELDS.oidcTokenValidity,
    customParams: COMMON_UI_FIELDS.oidcCustomParameters,
    tenant: { 'ui:widget': 'hidden', 'ui:hideError': true },
    serverUrl: { 'ui:widget': 'hidden', 'ui:hideError': true },
    callbackUrl: {
      'ui:title': OIDC_CALLBACK_URL_TITLE,
      'ui:readonly': true,
      'ui:help': AUTO_GENERATED_CALLBACK_URL_HELP,
    },
    maxAge: COMMON_UI_FIELDS.oidcMaxAge,
    prompt: COMMON_UI_FIELDS.oidcPrompt,
    sessionExpiry: {
      'ui:title': 'OIDC Session Expiry',
      'ui:placeholder': `Default: ${OIDC_SSO_DEFAULTS.sessionExpiry}`,
    },
    endSessionWithProvider: COMMON_UI_FIELDS.oidcEndSessionWithProvider,
  },
  // Hide publicKeyUrls - auto-populated from OIDC discovery document for confidential clients
  publicKeyUrls: { 'ui:widget': 'hidden', 'ui:hideError': true },
  tokenValidationAlgorithm: { 'ui:widget': 'hidden', 'ui:hideError': true },
  enableSelfSignup: getEnableSelfSignupField(),
};

// Common field titles
export const COMMON_FIELD_TITLES = {
  provider: {
    'ui:title': 'Provider',
    'ui:options': { 'data-testid': 'sso-provider-field' },
  },
  providerName: {
    'ui:title': 'Provider Name',
    'ui:placeholder': 'e.g. My Company SSO',
  },
  authority: {
    'ui:title': 'Authority',
  },
  clientId: COMMON_UI_FIELDS.clientId,
  callbackUrl: COMMON_UI_FIELDS.callbackUrl,
  publicKeyUrls: COMMON_UI_FIELDS.publicKeyUrls,
  tokenValidationAlgorithm: { 'ui:title': 'Token Validation Algorithm' },
  jwtPrincipalClaims: {
    'ui:title': 'JWT Principal Claims',
    'ui:placeholder': 'Enter value (e.g. email, sub, name) and press ENTER',
    'ui:help':
      '⚠️ CRITICAL: Incorrect claims will lock out ALL users including admins! ' +
      'Order matters - first matching claim is used. ' +
      'These claims must exist in JWT tokens from your provider. ' +
      'Default values work for most configurations.',
  },
  jwtPrincipalClaimsMapping: {
    'ui:title': 'JWT Principal Claims Mapping',
    'ui:placeholder':
      'Enter mappings (e.g. username:preferred_username, email:email). Both username and email are required.',
  },
  jwtTeamClaimMapping: { 'ui:title': 'JWT Team Claim Mapping' },
  enableSelfSignup: getEnableSelfSignupField(),
  enableAutoRedirect: { 'ui:title': 'Enable Auto Redirect' },
  emailClaim: {
    'ui:title': 'Email Claim',
    'ui:placeholder': 'e.g. email',
    'ui:help':
      "JWT/SAML/LDAP attribute containing the user's email. " +
      'When configured, enables email-first identity resolution. ' +
      'Replaces jwtPrincipalClaims for simpler configuration.',
  },
  displayNameClaim: {
    'ui:title': 'Display Name Claim',
    'ui:placeholder': 'e.g. name',
    'ui:help':
      "JWT/SAML/LDAP attribute containing the user's display name. " +
      'Only used when Email Claim is configured.',
  },
  clientType: {
    'ui:title': 'Client Type',
    // Enum labels live in the uiSchema, not the spec schema
    // (ADR:2026-12-22-spec-schemas-omit-enumnames-ui-supplies-enum-labels).
    'ui:enumNames': ['Public', 'Confidential'],
    'ui:widget': 'radio',
    'ui:options': {
      inline: true,
    },
  },
  secret: COMMON_UI_FIELDS.clientSecret,
};

// Authorizer field titles
export const AUTHORIZER_FIELD_TITLES = {
  className: { 'ui:widget': 'hidden', 'ui:hideError': true },
  containerRequestFilter: { 'ui:widget': 'hidden', 'ui:hideError': true },
  adminPrincipals: {
    'ui:title': 'Admin Principals',
    'ui:placeholder': 'Enter a username (e.g. jane.doe) and press ENTER',
    'ui:help':
      'Usernames, not email addresses: usually the part of the email before the @. ' +
      'Each entry must match a username exactly. To grant admin access by email, use Admin Emails.',
  },
  botPrincipals: {
    'ui:title': 'Bot Principals',
    'ui:placeholder':
      'Enter value (e.g. ingestion-bot@example.com) and press ENTER',
  },
  principalDomain: {
    'ui:title': 'Principal Domain',
    // Read when the form schema is built, so it follows the current language
    get 'ui:placeholder'() {
      return getExamplePlaceholder('company.com');
    },
  },
  enforcePrincipalDomain: { 'ui:title': 'Enforce Principal Domain' },
  enableSecureSocketConnection: {
    'ui:title': 'Enable Secure Socket Connection',
  },
  useRolesFromProvider: { 'ui:title': 'Use Roles From Provider' },
  allowedEmailRegistrationDomains: {
    'ui:title': 'Allowed Email Registration Domains',
    'ui:placeholder':
      'Enter domain (e.g. example.com) and press ENTER. Use "all" to allow all domains.',
  },
  adminEmails: {
    'ui:title': 'Admin Emails',
    'ui:placeholder': 'Enter email (e.g. admin@company.com) and press ENTER',
    'ui:help':
      'Preferred over Admin Principals. Uses full email addresses for admin designation.',
  },
  allowedEmailDomains: {
    'ui:title': 'Allowed Email Domains',
    'ui:placeholder': 'Enter domain (e.g. company.com) and press ENTER',
    'ui:help':
      'Restrict authentication to users from these email domains. If empty, all domains are allowed.',
  },
  botDomain: {
    'ui:title': 'Bot Domain',
    'ui:placeholder': 'e.g. openmetadata.org',
    'ui:help':
      'Email domain for system-created bots (e.g. ingestion-bot@{botDomain}).',
  },
};

// Type definitions for UI Schema
interface UISchemaField {
  'ui:title'?: string;
  'ui:widget'?: string;
  'ui:hideError'?: boolean;
  'ui:options'?: Record<string, unknown>;
}

interface UISchemaObject {
  [key: string]: UISchemaField | UISchemaObject;
}

// Provider-specific UI schemas
export const PROVIDER_UI_SCHEMAS: Record<string, UISchemaObject> = {
  ldap: LDAP_UI_SCHEMA,
  saml: SAML_UI_SCHEMA,
  customoidc: OIDC_UI_SCHEMA,
  google: GOOGLE_OAUTH_UI_SCHEMA,
  auth0: STANDARD_OAUTH_UI_SCHEMA,
  azure: AZURE_OAUTH_UI_SCHEMA,
  okta: OKTA_OAUTH_UI_SCHEMA,
  basic: STANDARD_OAUTH_UI_SCHEMA,
  'aws-cognito': STANDARD_OAUTH_UI_SCHEMA,
};

export const BOT_PRINCIPALS_VISIBILITY: Record<string, UISchemaField> = {
  google: { 'ui:widget': 'hidden', 'ui:hideError': true },
  auth0: { 'ui:widget': 'hidden', 'ui:hideError': true },
  basic: { 'ui:widget': 'hidden', 'ui:hideError': true },
  'aws-cognito': { 'ui:widget': 'hidden', 'ui:hideError': true },
  azure: { 'ui:widget': 'hidden', 'ui:hideError': true },
  okta: { 'ui:widget': 'hidden', 'ui:hideError': true },
  ldap: { 'ui:widget': 'hidden', 'ui:hideError': true },
  saml: { 'ui:widget': 'hidden', 'ui:hideError': true },
  'custom-oidc': { 'ui:widget': 'hidden', 'ui:hideError': true },
};

export const USE_ROLES_FROM_PROVIDER_VISIBILITY: Record<string, UISchemaField> =
  {
    ldap: { 'ui:widget': 'hidden', 'ui:hideError': true },
    saml: { 'ui:widget': 'hidden', 'ui:hideError': true },
  };

export const ALLOWED_EMAIL_REGISTRATION_DOMAINS_VISIBILITY: Record<
  string,
  UISchemaField
> = {
  ldap: { 'ui:widget': 'hidden', 'ui:hideError': true },
  saml: { 'ui:widget': 'hidden', 'ui:hideError': true },
  customoidc: { 'ui:widget': 'hidden', 'ui:hideError': true },
  google: { 'ui:widget': 'hidden', 'ui:hideError': true },
  auth0: { 'ui:widget': 'hidden', 'ui:hideError': true },
  azure: { 'ui:widget': 'hidden', 'ui:hideError': true },
  okta: { 'ui:widget': 'hidden', 'ui:hideError': true },
  'aws-cognito': { 'ui:widget': 'hidden', 'ui:hideError': true },
};

// Provider-specific field removal mapping for cleanup. Fields every provider shares, such as
// enableSelfSignup, stay out of these lists: removing one here drops the admin's value on save.
export const PROVIDER_FIELD_MAPPINGS: Record<string, string[]> = {
  ldap: ['samlConfiguration', 'oidcConfiguration'],
  saml: ['ldapConfiguration', 'oidcConfiguration', 'tokenValidationAlgorithm'],
  customoidc: ['ldapConfiguration', 'samlConfiguration'],
  google: ['ldapConfiguration', 'samlConfiguration', 'oidcConfiguration'],
  auth0: ['ldapConfiguration', 'samlConfiguration', 'oidcConfiguration'],
  azure: ['ldapConfiguration', 'samlConfiguration', 'oidcConfiguration'],
  okta: ['ldapConfiguration', 'samlConfiguration', 'oidcConfiguration'],
  basic: ['ldapConfiguration', 'samlConfiguration', 'oidcConfiguration'],
  'aws-cognito': [
    'ldapConfiguration',
    'samlConfiguration',
    'oidcConfiguration',
  ],
};

// Common fields to always remove from authentication configuration
export const COMMON_AUTH_FIELDS_TO_REMOVE = [
  'responseType',
  'forceSecureSessionCookie',
];

// Authorizer values for a configuration that has none
export const DEFAULT_AUTHORIZER_CLASS_NAME =
  'org.openmetadata.service.security.DefaultAuthorizer';
export const DEFAULT_CONTAINER_REQUEST_FILTER =
  'org.openmetadata.service.security.JwtFilter';

// Providers that should NOT include bot principals (deprecated field - no provider should have it)
export const PROVIDERS_WITHOUT_BOT_PRINCIPALS = [
  'google',
  'auth0',
  'basic',
  'aws-cognito',
  'azure',
  'okta',
  'ldap',
  'saml',
  'custom-oidc',
];

// Main SSO UI Schema generator
export const getSSOUISchema = (
  provider: string,
  hasExistingConfig?: boolean
) => {
  const providerSchema = PROVIDER_UI_SCHEMAS[provider] || {};

  // For new configurations (no existing SSO), show enableSelfSignup field
  // For existing SSO configurations, hide it (managed in overview tab)
  const enableSelfSignupSchema = hasExistingConfig
    ? { 'ui:widget': 'hidden', 'ui:hideError': true }
    : getEnableSelfSignupField();

  const examples = SSO_PROVIDER_PLACEHOLDERS[provider];
  const providerOidc = providerSchema.oidcConfiguration as
    | UISchemaObject
    | undefined;
  // Placeholders go on top of the provider's own field settings, so a field it hides stays hidden
  const examplePlaceholders = examples && {
    authority: {
      ...COMMON_FIELD_TITLES.authority,
      ...(providerSchema.authority as UISchemaField | undefined),
      'ui:placeholder': getExamplePlaceholder(examples.authority),
    },
    clientId: {
      ...COMMON_UI_FIELDS.clientId,
      ...(providerSchema.clientId as UISchemaField | undefined),
      'ui:placeholder': getExamplePlaceholder(examples.clientId),
    },
    // Custom OIDC has no provider schema, so the section title comes from here
    oidcConfiguration: {
      ...COMMON_UI_FIELDS.oidcConfiguration,
      ...providerOidc,
      id: {
        ...COMMON_UI_FIELDS.oidcClientId,
        ...(providerOidc?.id as UISchemaField | undefined),
        'ui:placeholder': getExamplePlaceholder(examples.clientId),
      },
      discoveryUri: {
        ...COMMON_UI_FIELDS.oidcDiscoveryUri,
        ...(providerOidc?.discoveryUri as UISchemaField | undefined),
        'ui:placeholder': getExamplePlaceholder(examples.discoveryUri),
      },
    },
  };

  const commonSchema = {
    authenticationConfiguration: {
      'ui:title': ' ', // Hide the title with a space to prevent rendering
      ...COMMON_HIDDEN_FIELDS,
      ...COMMON_FIELD_TITLES,
      ...providerSchema,
      ...examplePlaceholders,
      enableSelfSignup: enableSelfSignupSchema,
    },
    authorizerConfiguration: {
      'ui:title': ' ', // Hide the title with a space to prevent rendering
      ...AUTHORIZER_HIDDEN_FIELDS,
      ...AUTHORIZER_FIELD_TITLES,
      botPrincipals:
        BOT_PRINCIPALS_VISIBILITY[provider] ||
        AUTHORIZER_FIELD_TITLES.botPrincipals,
      useRolesFromProvider:
        USE_ROLES_FROM_PROVIDER_VISIBILITY[provider] ||
        AUTHORIZER_FIELD_TITLES.useRolesFromProvider,
      allowedEmailRegistrationDomains:
        ALLOWED_EMAIL_REGISTRATION_DOMAINS_VISIBILITY[provider] ||
        AUTHORIZER_FIELD_TITLES.allowedEmailRegistrationDomains,
    },
  };

  return commonSchema;
};

export const VALIDATION_STATUS = {
  SUCCESS: 'success',
  FAILED: 'failed',
} as const;

export interface AuthenticationConfiguration {
  provider: string;
  providerName: string;
  authority: string;
  clientId: string;
  callbackUrl: string;
  publicKeyUrls: string[];
  tokenValidationAlgorithm: string;
  jwtPrincipalClaims: string[];
  jwtPrincipalClaimsMapping: string[];
  enableSelfSignup: boolean;
  enableAutoRedirect?: boolean;
  clientType?: ClientType;
  responseType?: string;
  secret?: string;
  ldapConfiguration?: Record<string, unknown>;
  samlConfiguration?: Record<string, unknown>;
  oidcConfiguration?: Record<string, unknown>;
}

export interface AuthorizerConfiguration {
  className: string;
  containerRequestFilter: string;
  adminPrincipals: string[];
  principalDomain: string;
  enforcePrincipalDomain: boolean;
  enableSecureSocketConnection: boolean;
  botPrincipals?: string[];
}

/**
 * How the SSO configuration form groups its fields into cards. Shared by the
 * classic settings page (`SSOGroupedFieldTemplate`) and the profile modal so
 * both lay the form out the same way.
 */
export const SSO_AUTHENTICATION_FIELD_GROUPS = {
  basic: ['provider', 'providerName'],
  client: ['clientType', 'enableSelfSignup', 'clientId', 'callbackUrl'],
  authority: ['authority'],
  security: ['publicKeyUrls', 'tokenValidationAlgorithm'],
  credentials: ['secret', 'clientSecret'],
  // Each provider object is a card of its own.
  providerConfigs: [
    'oidcConfiguration',
    'ldapConfiguration',
    'samlConfiguration',
  ],
  // Every provider honours these: LDAP maps them onto directory attributes (falling back to
  // mailAttributeName/displayName) and SAML reads them as assertion attribute names, so the
  // fields stay configurable for all of them.
  identity: [
    'emailClaim',
    'displayNameClaim',
    'jwtPrincipalClaims',
    'jwtPrincipalClaimsMapping',
    'jwtTeamClaimMapping',
  ],
};

export const SSO_AUTHORIZER_FIELD_GROUPS = {
  admin: ['adminEmails'],
  domain: ['allowedEmailDomains', 'botDomain'],
  connection: [
    'enableSecureSocketConnection',
    'className',
    'containerRequestFilter',
    'useRolesFromProvider',
  ],
  deprecated: [
    'adminPrincipals',
    'principalDomain',
    'enforcePrincipalDomain',
    'allowedDomains',
    'botPrincipals',
  ],
};
