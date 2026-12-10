
SAML (Security Assertion Markup Language) SSO enables users to log in using SAML Identity Providers like Active Directory Federation Services (ADFS), Shibboleth, or other enterprise identity providers.

## Setup Workflow

To configure SAML authentication, follow these steps:

1. **Get OpenMetadata Service Provider Details** (from this form):
   - **SP Entity ID** - Defaults to your OpenMetadata URL; change it to match the identifier your IdP expects
   - **Assertion Consumer Service (ACS) URL** - Defaults to your OpenMetadata callback URL; change it to your public callback URL if it differs

2. **Configure Your Identity Provider**:
   - Create a new SAML application/service in your IdP (ADFS, Okta, Azure AD, etc.)
   - Use the SP Entity ID as the Entity ID/Application ID in your IdP
   - Use the ACS URL as the Reply URL/Callback URL/Consumer URL in your IdP
   - Configure user attributes and claims mapping in your IdP

3. **Get Identity Provider Details** (from your IdP):
   - IdP Entity ID
   - SSO Login URL
   - IdP X509 Certificate

4. **Complete OpenMetadata Configuration**:
   - Enter the IdP details in the form below
   - Configure security settings (signing, encryption)
   - Save the configuration

**Important:** The SP Entity ID and ACS URL default to values derived from your OpenMetadata URL but can be edited to match your IdP. Whatever you set in OpenMetadata must match exactly what is registered in your IdP or SAML will fail.

$$section
## Enable Self Signup $(id="enableSelfSignup")

- **Definition:** Allows users to automatically create accounts on first SAML login.
- **Options:** Enabled | Disabled
- **Example:** Enabled
- **Why it matters:** Controls whether new SAML users can join automatically or need manual approval.
- **Note:** Disable for stricter control over user access

## Identity Provider (IdP) Configuration
$$

$$section
### IdP Entity ID $(id="entityId")

- **Definition:** Unique identifier for the Identity Provider.
- **Example:** https://adfs.company.com/adfs/services/trust
- **Why it matters:** SAML messages use this to identify the IdP.
- **Note:** Must match exactly what's configured in your IdP
$$

$$section
### SSO Login URL $(id="ssoLoginUrl")

- **Definition:** URL where users are redirected to authenticate with the IdP.
- **Example:** https://adfs.company.com/adfs/ls/
- **Why it matters:** This is where authentication requests are sent.
- **Note:** Usually provided by your IdP administrator
$$

$$section
### IdP X509 Certificate $(id="idpX509Certificate")

- **Definition:** Public certificate used to verify SAML assertions from the IdP.
- **Example:** -----BEGIN CERTIFICATE-----\nMIIC...certificate content...\n-----END CERTIFICATE-----
- **Why it matters:** Ensures SAML assertions are genuinely from your IdP.
- **Note:**
  - Must be the actual certificate, not just the fingerprint
  - Include the BEGIN/END lines
  - Can be multi-line
$$

$$section
### Name ID Format $(id="nameId")

- **Definition:** Format of the SAML NameID element that identifies users.
- **Default:** urn:oasis:names:tc:SAML:1.1:nameid-format:emailAddress
- **Example:** urn:oasis:names:tc:SAML:1.1:nameid-format:emailAddress
- **Why it matters:** Determines how users are identified in SAML assertions.
- **Note:** Email format is most common and recommended

## Service Provider (SP) Configuration
$$

$$section
### SP Entity ID $(id="entityId")

- **Definition:** Unique identifier for OpenMetadata as a Service Provider.
- **Example:** https://openmetadata.company.com
- **Default:** Defaults to your OpenMetadata deployment URL.
- **Why it matters:** IdP uses this to identify OpenMetadata in SAML exchanges.
- **Note:**
  - Edit this value to match the Entity ID (or Application ID) configured in your SAML Identity Provider when the IdP expects a specific identifier.
  - Must match exactly in your IdP's trusted applications list
$$

$$section
### Assertion Consumer Service (ACS) URL $(id="acs")

- **Definition:** URL where the IdP sends SAML assertions after authentication.
- **Example:** https://openmetadata.company.com/callback
- **Default:** Defaults to your OpenMetadata callback URL.
- **Why it matters:** This is where SAML responses are posted after login.
- **Note:**
  - Edit this value to match the ACS URL (also called Reply URL, Callback URL, or Consumer URL) registered in your SAML Identity Provider, for example to point at a public callback that differs from the OpenMetadata URL.
  - Format defaults to: `{your-domain}/callback`. The URL must end with `/callback` or `/api/v1/saml/acs`.
  - Must be registered exactly in your IdP configuration
$$

$$section
### SP X509 Certificate $(id="spX509Certificate")

- **Definition:** Public certificate for OpenMetadata (Service Provider).
- **Example:** -----BEGIN CERTIFICATE-----\nMIIC...certificate content...\n-----END CERTIFICATE-----
- **Why it matters:** Used by IdP to verify signed SAML requests from OpenMetadata.
- **Note:** Required if signing SAML requests
$$

$$section
### SP Private Key $(id="spPrivateKey")

- **Definition:** Private key for signing and encryption (Service Provider only).
- **Example:** -----BEGIN PRIVATE KEY-----\nMIIE...private key content...\n-----END PRIVATE KEY-----
- **Why it matters:** Used to sign SAML requests and decrypt encrypted assertions.
- **Note:**
  - Keep this secure and encrypted
  - Required if signing or encryption is enabled

## Security Configuration
$$

$$section
### Strict Mode $(id="strictMode")

- **Definition:** Enable strict SAML protocol checks and the Want Messages Signed / Want Assertions Signed policies. Require Encrypted Assertions applies independently of strict mode.
- **Default:** false
- **Example:** true
- **Why it matters:** Enforces signature validation on SAML messages and assertions.
- **Note:** Enable for production environments
$$

$$section
### Token Validity (seconds) $(id="tokenValidity")

- **Definition:** Validity period (in seconds) for JWT tokens created from SAML response.
- **Default:** 3600 (1 hour)
- **Minimum:** 1 second
- **Example:** 7200 (2 hours)
- **Why it matters:** Controls how long users stay logged in after SAML authentication.
- **Note:** This controls the OpenMetadata JWT token lifetime, not the SAML assertion lifetime
$$

$$section
### Send Signed Auth Request $(id="sendSignedAuthRequest")

- **Definition:** Whether to sign authentication requests sent to IdP.
- **Default:** false
- **Example:** true
- **Why it matters:** Ensures authenticity of requests from OpenMetadata.
- **Note:** Requires SP private key configuration
$$

$$section
### Sign SP Metadata $(id="signSpMetadata")

- **Definition:** Whether to sign Service Provider metadata.
- **Default:** false
- **Example:** true
- **Why it matters:** Ensures integrity of metadata exchanged with IdP.
- **Note:** Recommended for production environments
$$

$$section
### Want Assertions Signed $(id="wantAssertionsSigned")

- **Definition:** Require SAML assertions to be digitally signed by IdP.
- **Default:** false
- **Example:** true
- **Why it matters:** Ensures assertions haven't been tampered with.
- **Note:** Highly recommended for security
$$

$$section
### Want Messages Signed $(id="wantMessagesSigned")

- **Definition:** Require SAML messages to be digitally signed by IdP.
- **Default:** false
- **Example:** true
- **Why it matters:** Ensures entire SAML messages are authentic.
- **Note:** Provides additional security beyond assertion signing

## Advanced Configuration
$$

$$section
### Debug Mode $(id="debugMode")

- **Definition:** Enable debug logging for SAML authentication process.
- **Default:** false
- **Example:** true
- **Why it matters:** Helps troubleshoot SAML configuration issues.
- **Note:**
  - Only enable for troubleshooting
  - Disable in production for security and performance

---

## Authorizer Configuration

The following settings control authorization and access control across OpenMetadata. These settings apply globally to all authentication providers.
$$

$$section
### Email Claim (SAML Email Attribute) $(id="emailClaim")

- **Definition:** SAML assertion attribute name containing the user's email address for the email-first identity flow.
- **Default:** "email"
- **Example:** email, http://schemas.xmlsoap.org/ws/2005/05/identity/claims/emailaddress
- **Why it matters:** Enables the simplified email-first identity flow for SAML. When configured, users are identified by their email from this SAML assertion attribute instead of NameID-based resolution.
- **Note:**
  - When set, users are identified by email instead of NameID-based resolution
  - Usernames are auto-generated from the email prefix (e.g., `john.doe@company.com` -> `john.doe`)
  - If two users share the same email prefix across domains, a random suffix is appended (e.g., `john.doe_x7k2`)
  - Falls back to legacy NameID flow if this attribute is not found in the SAML assertion
  - Configure your SAML IdP to include this attribute in the assertion
$$

$$section
### Display Name Claim (SAML Display Name Attribute) $(id="displayNameClaim")

- **Definition:** SAML assertion attribute name containing the user's display name.
- **Default:** "displayName"
- **Example:** displayName, http://schemas.xmlsoap.org/ws/2005/05/identity/claims/name
- **Why it matters:** Used to populate the user's display name in OpenMetadata when using the email-first flow.
- **Note:** Only used when Email Claim is configured. Falls back to the email prefix if the attribute is not found.
$$

$$section
### Admin Emails $(id="adminEmails")

- **Definition:** List of email addresses that should be granted admin privileges.
- **Example:** ["admin@company.com", "security-lead@company.com"]
- **Why it matters:** Preferred replacement for Admin Principals. Uses full email addresses for unambiguous admin designation.
- **Note:**
  - Takes precedence over Admin Principals if both are configured
  - Case-insensitive matching (admin@Company.com matches admin@company.com)
  - If a matching user already exists, they are promoted to admin
  - If no user exists, a new admin account is created with a username derived from the email
$$

$$section
### Allowed Email Domains $(id="allowedEmailDomains")

- **Definition:** List of email domains allowed to authenticate.
- **Example:** ["company.com", "subsidiary.com"]
- **Why it matters:** Restricts which email domains can log in via SAML. If empty, all domains are allowed.
- **Note:**
  - Takes precedence over the legacy Enforce Principal Domain / Allowed Domains settings
  - Users with email addresses outside these domains will be rejected at login
  - Case-insensitive domain matching
$$

$$section
### Bot Domain $(id="botDomain")

- **Definition:** Email domain used for system-created bot accounts.
- **Default:** "openmetadata.org"
- **Example:** openmetadata.org
- **Why it matters:** Separates bot email domain from user email domain. Bots get emails like `ingestion-bot@{botDomain}`.
- **Note:** Replaces the use of Principal Domain for bot email construction.
$$

$$section
### Admin Principals $(id="adminPrincipals")

- **Definition:** List of user principals who will have admin access to OpenMetadata.
- **Example:** ["john.doe", "jane.admin", "admin"]
- **Why it matters:** These users will have full administrative privileges in OpenMetadata.
- **Note:**
  - Use usernames (NOT full email addresses)
  - At least one admin principal is required
  - For SAML, username is derived from NameID (if email format, uses part before @)
  - Add each username as its own entry. Entries must match a username exactly, so an entry such as `jane.doe@company.com, john.smith@company.com` gives no one admin access.
  - To check a username, run **Test Login**: its result shows the username under **User**.
$$

$$section
### Principal Domain $(id="principalDomain")

- **Definition:** Default domain for user principals.
- **Example:** company.com
- **Why it matters:** Used to construct full user principals when only username is provided.
- **Note:** Typically your organization's domain
$$

$$section
### Enforce Principal Domain $(id="enforcePrincipalDomain")

- **Definition:** Whether to enforce that all users belong to the principal domain.
- **Default:** false
- **Example:** true
- **Why it matters:** Adds an extra layer of security by restricting access to users from specific domains.
- **Note:** When enabled, only users from the configured principal domain can access OpenMetadata
$$

$$section
### Allowed Domains $(id="allowedDomains")

- **Definition:** List of email domains that are permitted to access OpenMetadata.
- **Example:** ["company.com", "partner.com"]
- **Why it matters:** Provides fine-grained control over which email domains can authenticate via SAML.
- **Note:**
  - Works in conjunction with `enforcePrincipalDomain`
  - When `enforcePrincipalDomain` is enabled, only users with email addresses from these domains can access OpenMetadata
  - Leave empty or use single `principalDomain` if you only have one domain
  - Use this field for multi-domain organizations
$$