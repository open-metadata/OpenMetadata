
Google Single Sign-On (SSO) enables users to log in with their Google Workspace accounts using OAuth 2.0 and OpenID Connect (OIDC).

## Authentication Configuration

$$section
### Provider Name $(id="providerName")

- **Definition:** A human-readable name for this Google SSO configuration instance.
- **Example:** Google SSO, Company Google SSO, Google Workspace
- **Why it matters:** Helps identify this specific SSO configuration in logs and user interfaces.
- **Note:** This is a display name and doesn't affect authentication functionality.
$$

$$section
### Client Type $(id="clientType")

- **Definition:** Defines whether the application is public (no client secret) or confidential (requires client secret).
- **Options:** Public | Confidential
- **Example:** Confidential
- **Why it matters:** Determines security level and authentication flow. Confidential clients can securely store secrets.
- **Note:**
  - Choose **Public** for SPAs and mobile apps
  - Choose **Confidential** for backend services and web applications
  - Google typically uses **Confidential** client type
  - It cannot be changed after the configuration is saved, so the edit form shows it read-only
$$

$$section
### Client ID $(id="clientId")

- **Definition:** OAuth 2.0 client ID assigned to your application in Google Cloud Console.
- **Example:** 123456789012-abcdefghijklmnopqrstuvwxyz123456.apps.googleusercontent.com
- **Why it matters:** Google uses this to identify your application during authentication.
- **Note:** Found in Google Cloud Console → APIs & Services → Credentials → OAuth 2.0 Client IDs
$$

$$section
### Callback URL $(id="callbackUrl")

- **Definition:** Redirect URI where Google sends authentication responses.
- **Example:** https://yourapp.company.com/callback
- **Why it matters:** Must match exactly what's configured in Google Cloud Console, or authentication will fail.
- **Note:**
  - Must be registered in Google Cloud Console → Credentials → OAuth 2.0 Client → Authorized redirect URIs
  - Always use HTTPS in production
  - The web callback defaults to `{your-domain}/callback`. Register the exact URL shown in this field.

**MCP sign-in**

- Enable the authorization code grant for this client. MCP requests `response_type=code`. Keep the existing browser redirect and its response type (the public web app defaults to `id_token`).
- Add `<om-url>/mcp/callback` to the Google OAuth client’s authorized redirect URIs. Use the external address where users reach the OpenMetadata MCP server, for example `https://catalog.example.com/mcp/callback`.
- For a Google client that requires a secret to redeem the code, configure **Confidential** in OpenMetadata and supply the secret on the server.
$$

$$section
### Enable Self Signup $(id="selfSignup")

- **Definition:** Allows users to automatically create accounts on first login.
- **Options:** Enabled | Disabled
- **Example:** Enabled
- **Why it matters:** Controls whether new users can join automatically or need manual approval.
- **Note:**
  - Disable for stricter control over user access.
  - After the configuration is saved, change it with the **Enable Self Signup** switch on the **Overview** tab.
$$

$$section
### Authority $(id="authority")

- **Definition:** Google's authorization server endpoint for OAuth 2.0 authentication.
- **Default:** https://accounts.google.com
- **Example:** https://accounts.google.com
- **Why it matters:** Specifies the Google authorization server that will handle authentication requests.
- **Note:** This is Google's standard OAuth 2.0 authorization endpoint and typically doesn't need to be changed
$$

$$section
### Public Key URLs $(id="publicKey")

- **Definition:** List of URLs where Google publishes its public keys for token verification.
- **Example:** ["https://www.googleapis.com/oauth2/v3/certs"]
- **Why it matters:** Used to verify JWT token signatures from Google.
- **Note:** Usually auto-discovered from the discovery URI, rarely needs manual configuration
$$

## OIDC Configuration (Confidential Client Only)

These fields are only shown when Client Type is set to **Confidential**. OIDC Use Nonce, OIDC Disable PKCE, OIDC Max Clock Skew and OIDC Max Age are under **Advanced Config** in this card.

$$section
### OIDC Client ID $(id="id")

- **Definition:** OAuth 2.0 client ID for OIDC authentication with Google.
- **Example:** 123456789012-abcdefghijklmnopqrstuvwxyz123456.apps.googleusercontent.com
- **Why it matters:** Identifies your application to Google in OIDC flows.
- **Note:** Same as the Client ID in Google Cloud Console
$$

$$section
### OIDC Client Secret $(id="clientSecret")

- **Definition:** Secret key for confidential client authentication with Google.
- **Example:** GOCSPX-abcdefghijklmnopqrstuvwxyz123456
- **Why it matters:** Required for confidential clients to securely authenticate with Google.
- **Note:**
  - Generate in Google Cloud Console → APIs & Services → Credentials
  - Store securely and rotate regularly
  - Only shown for Confidential client type
$$

$$section
### OIDC Request Scopes $(id="scopes")

- **Definition:** Permissions requested from Google during authentication.
- **Default:** openid email profile
- **Example:** openid email profile https://www.googleapis.com/auth/userinfo.email
- **Why it matters:** Determines what user information OpenMetadata can access.
- **Note:**
  - `openid` is required for OIDC
  - `email` and `profile` provide basic user information
  - Additional scopes can be added based on requirements
$$

$$section
### OIDC Discovery URI $(id="discoveryUri")

- **Definition:** Google's OpenID Connect metadata endpoint.
- **Example:** https://accounts.google.com/.well-known/openid-configuration
- **Why it matters:** Allows OpenMetadata to automatically discover Google's OIDC endpoints.
- **Note:** Google's standard discovery endpoint, rarely needs to be changed
$$

$$section
### OIDC Custom Parameters $(id="customParams")

- **Definition:** Additional parameters to send in OIDC requests.
- **Example:** {"hd": "company.com", "prompt": "select_account"}
- **Why it matters:** Allows customization of Google authentication behavior.
- **Note:**
  - `hd`: Hosted domain (restrict to specific Google Workspace domain)
  - `prompt`: Controls authentication prompts
  - `login_hint`: Pre-fill email address
$$

$$section
### OIDC Prompt $(id="prompt")

- **Definition:** Controls Google's authentication prompts.
- **Options:** none | login | consent | select_account
- **Example:** select_account
- **Why it matters:** Affects user experience during authentication.
- **Note:**
  - Leave empty (recommended): OpenMetadata sends `none` by itself when it re-authenticates a user in the background, so a value set here only changes interactive sign-ins.
  - `login`: Always prompt for credentials
  - `consent`: Prompt for permissions
  - `select_account`: Show account picker
  - `none`: Silent authentication (may fail if user isn't logged in)
$$

$$section
### OIDC Session Expiry $(id="sessionExpiry")

- **Definition:** How long (in seconds) user sessions remain valid.
- **Default:** 604800 (7 days)
- **Example:** 604800
- **Why it matters:** Controls how often users need to re-authenticate.
- **Note:** Only applies to confidential clients
$$

$$section
### OIDC Use Nonce $(id="useNonce")

- **Definition:** Security feature to prevent replay attacks in OIDC flows.
- **Default:** false
- **Example:** false
- **Why it matters:** Enhances security by ensuring each authentication request is unique.
- **Note:** Can be enabled for additional security if your provider supports it
$$

$$section
### OIDC Disable PKCE $(id="disablePkce")

- **Definition:** Whether to disable Proof Key for Code Exchange (security extension).
- **Default:** false
- **Example:** false
- **Why it matters:** PKCE adds security to the authorization code flow.
- **Note:** Should typically be left enabled (false) for security
$$

$$section
### OIDC Max Clock Skew $(id="maxClockSkew")

- **Definition:** Maximum allowed time difference between systems when validating tokens.
- **Example:** 0 (seconds)
- **Why it matters:** Prevents token validation failures due to minor time differences.
- **Note:** Usually 0 is fine unless you have significant clock skew issues
$$

$$section
### OIDC Max Age $(id="maxAge")

- **Definition:** Maximum authentication age (in seconds) before re-authentication is required.
- **Example:** 3600
- **Why it matters:** Controls how often users must re-authenticate.
- **Note:**
  - Leave empty (recommended) so users who are still signed in at Google get straight back in.
  - `0` is treated as empty: it would make Google ask for credentials on every sign-in, including the silent re-authentication OpenMetadata performs when its own session ends. To force a fresh login every time, set **OIDC Prompt** to `login` instead.
$$

## Identity Configuration

$$section
### JWT Principal Claims $(id="principals")

> ⚠️ **CRITICAL WARNING**: Incorrect claims will **lock out ALL users including admins**!
> - These claims MUST exist in JWT tokens from Google
> - Order matters: first matching claim is used for user identification
> - **Default values (email, preferred_username, sub) work for most Google configurations**
> - Only change if you have custom claim requirements

- **Definition:** JWT claims used to identify the user principal.
- **Default:** ["email", "preferred_username", "sub"] (recommended)
- **Example:** ["email", "sub", "preferred_username"]
- **Why it matters:** Determines which claim from the JWT token identifies the user.
- **Note:** Common claims: email (recommended), sub, preferred_username
$$

$$section
### JWT Principal Claims Mapping $(id="jwtPrincipalClaimsMapping")

- **Definition:** Maps JWT claims to OpenMetadata user attributes.
- **Example:** ["email:email", "username:name"]
- **Why it matters:** Controls how user information from Google maps to OpenMetadata user profiles.
- **Note:** Format: "openmetadata_field:jwt_claim"
- **Validation Requirements:**
  - Both `username` and `email` mappings must be present when this field is used
  - Only `username` and `email` keys are allowed; no other keys are permitted
  - If validation fails, errors will be displayed on this specific field
- **Important:** JWT Principal Claims Mapping is **rarely needed** for most Google SSO configurations. The default JWT Principal Claims (`email`, `preferred_username`, `sub`) handle user identification correctly. Only configure this if you have specific custom claim requirements.
$$

$$section
### Email Claim $(id="emailClaim")

- **Definition:** Name of the JWT claim containing the user's email address.
- **Default:** "email"
- **Example:** email
- **Why it matters:** Enables the simplified email-first identity flow. When configured, replaces the complex `jwtPrincipalClaims` resolution with a straightforward email-based lookup.
- **Note:**
  - When set, users are identified by email instead of username-based claim resolution
  - Usernames are auto-generated from the email prefix (e.g., `john.doe@company.com` -> `john.doe`)
  - If two users share the same email prefix across domains, a random suffix is appended (e.g., `john.doe_x7k2`)
  - Falls back to legacy `jwtPrincipalClaims` flow if this claim is not found in the token
$$

$$section
### Display Name Claim $(id="displayNameClaim")

- **Definition:** Name of the JWT claim containing the user's display name.
- **Default:** "name"
- **Example:** name, given_name, displayName
- **Why it matters:** Used to populate the user's display name in OpenMetadata when using the email-first flow.
- **Note:** Only used when Email Claim is configured. Falls back to the email prefix if not found.
$$

$$section
### JWT Team Claim Mapping $(id="jwtTeamClaimMapping")

- **Definition:** JWT claim or attribute containing team/department information for automatic team assignment.
- **Example:** "department", "groups", or "organizationalUnit"
- **Why it matters:** Automatically assigns users to existing OpenMetadata teams based on their Google Workspace attributes during login.
- **How it works:**
  - Extracts the value(s) from the specified JWT claim (e.g., if set to "department", reads user's department from Google)
  - For array claims (like "groups"), processes all values in the array
  - Matches the extracted value(s) against existing team names in OpenMetadata
  - Assigns the user to all matching teams that are of type "Group"
  - If a team doesn't exist or is not of type "Group", a warning is logged but authentication continues
- **Google Workspace Configuration:**
  - Common custom attributes can be configured in Google Admin Console
  - For group-based teams, use "groups" claim (requires appropriate OAuth scopes)
  - Custom schema attributes can be mapped to JWT claims
- **Note:**
  - The team must already exist in OpenMetadata for assignment to work
  - Only teams of type "Group" can be auto-assigned (not "Organization" or "BusinessUnit" teams)
  - Team names are case-sensitive and must match exactly
  - Multiple team assignments are supported for array claims (e.g., "groups")
$$

## Sign-in and Session Settings

$$section
### Additional Trusted Redirect URIs $(id="additionalTrustedRedirectUris")

- **Definition:** Extra redirect URIs the sign-in may return to, beyond the callback URL and OpenMetadata's own callbacks.
- **Example:** ["https://<extension-id>.chromiumapp.org/callback"]
- **Why it matters:** Lets other clients, such as a browser extension, complete the sign-in.
- **Note:** Each entry must match the requested redirect URI exactly (scheme, host, port, path and query).
$$

$$section
### Max Active Sessions Per User $(id="maxActiveSessionsPerUser")

- **Definition:** Maximum number of active sessions a user can have.
- **Default:** 5
- **Why it matters:** When a user goes over the limit, OpenMetadata revokes their least recently used sessions.
$$

$$section
### Enable Auto Redirect $(id="enableAutoRedirect")

- **Definition:** Sends users from the OpenMetadata sign-in page straight to the identity provider.
- **Default:** false
$$

## Authorizer Configuration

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
- **Why it matters:** Restricts which email domains can log in. If empty, all domains are allowed.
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
### Enable Secure Socket Connection $(id="enableSecureSocketConnection")

- **Deprecated — has no effect.** Socket handshakes are always authenticated under every configuration; this setting is retained only for backward compatibility.
- **Default:** false
$$

$$section
### Use Roles From Provider $(id="useRolesFromProvider")

- **Definition:** Takes each user's OpenMetadata roles from the `roles` claim of the identity provider's token at sign-in.
- **Default:** false
- **Why it matters:** Lets the identity provider manage roles in one place.
- **Note:**
  - The roles in the claim replace the user's roles, and a token without the claim removes them
  - A provider role named `Admin` makes the user an admin; users listed in Admin Emails or Admin Principals stay admins without it
$$

## Legacy Configuration (Deprecated)

These settings are marked **Deprecated** in the form. Prefer the settings above.

$$section
### Admin Principals $(id="adminPrincipals")

- **Definition:** List of usernames that get admin access. Prefer **Admin Emails**, which takes full email addresses.
- **Example:** ["jane.doe", "john.smith"]
- **Why it matters:** These users will have full administrative privileges in OpenMetadata.
- **Note:**
  - Enter usernames, not email addresses. A username is usually the part of the email before the @ (`jane.doe@company.com` signs in as `jane.doe`).
  - Add each username as its own entry. Entries must match a username exactly, so an entry such as `jane.doe@company.com, john.smith@company.com` gives no one admin access.
  - To check a username, run **Test Login**: its result shows the username under **User**.
$$

$$section
### Principal Domain $(id="principalDomain")

- **Definition:** Default domain for user principals.
- **Example:** company.com
- **Why it matters:** Used to construct full user principals when only username is provided.
- **Note:** Typically your organization's Google Workspace domain
$$

$$section
### Allowed Domains $(id="allowedDomains")

- **Definition:** List of email domains that are permitted to access OpenMetadata.
- **Example:** ["company.com", "contractor-company.com"]
- **Why it matters:** Provides fine-grained control over which email domains can authenticate via Google SSO.
- **Note:**
  - Works in conjunction with `enforcePrincipalDomain`
  - When `enforcePrincipalDomain` is enabled, only users with email addresses from these domains can access OpenMetadata
  - Leave empty or use single `principalDomain` if you only have one Google Workspace domain
  - Useful when you have multiple Google Workspace domains or want to allow specific external domains
$$

$$section
### Enforce Principal Domain $(id="enforcePrincipalDomain")

- **Definition:** Whether to enforce that all users belong to the principal domain.
- **Default:** false
- **Example:** true
- **Why it matters:** Adds an extra layer of security by restricting access to users from specific domains.
- **Note:** Useful when combined with Google Workspace `hd` parameter
$$

## Default Role for New Users

$$section
### Default OAuth Role $(id="defaultOAuthRole")

- **Definition:** Role given to users who create their account through self signup.
- **Why it matters:** Without it, those users start with no roles.
$$

## Google Workspace Specific Configuration

### Domain Restriction

To restrict access to users from a specific Google Workspace domain, add the `hd` (hosted domain) parameter to your OIDC Custom Parameters:

```json
{
  "hd": "company.com"
}
```

### Required API Scopes

Ensure the following Google APIs are enabled in your Google Cloud Console:

- Google+ API (for profile information)
- Gmail API (if email access is needed)
- Admin SDK API (if admin functions are required)

### Service Account (Optional)

For advanced integrations, you may need to create a service account in Google Cloud Console with appropriate permissions for accessing Google Workspace data.
