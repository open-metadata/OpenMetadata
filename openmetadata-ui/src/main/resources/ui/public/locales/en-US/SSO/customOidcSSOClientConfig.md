
Custom OIDC authentication enables integration with any OpenID Connect compliant identity provider.

$$section
## Client ID $(id="clientId")

- **Definition:** OAuth2 client identifier issued by your OIDC provider.
- **Example:** my-custom-oidc-client-12345
- **Why it matters:** Identifies your application to the OIDC provider.
- **Required:** Yes
$$

$$section
## Client Secret $(id="clientSecret")

- **Definition:** OAuth2 client secret issued by your OIDC provider.
- **Example:** abc123-secret-xyz789
- **Why it matters:** Authenticates your application with the OIDC provider.
- **Required:** Yes
- **Security:** Keep this secret secure and never expose it in client-side code.
$$

$$section
## Authority / Issuer URL $(id="authority")

- **Definition:** Base URL of your OIDC provider's authentication server.
- **Example:** https://auth.yourcompany.com or https://login.microsoftonline.com/tenant-id
- **Why it matters:** OpenMetadata uses this to discover OIDC endpoints and validate tokens.
- **Required:** Yes
- **Note:** Must be publicly accessible and return valid OIDC discovery document at `/.well-known/openid_configuration`
$$

$$section
## Callback URL / Redirect URI $(id="callbackUrl")

- **Definition:** URL where the OIDC provider redirects after authentication.
- **Auto-Generated:** This field is automatically populated as `{your-domain}/callback`.
- **Example:** https://openmetadata.company.com/callback
- **Why it matters:** Must be registered in your OIDC provider configuration.
- **Note:**
  - **This field is read-only** - it cannot be edited
  - **Copy this exact URL** and add it to your OIDC provider's allowed redirect URIs list
  - Format is always: `{your-domain}/callback`

**MCP sign-in**

- Enable the authorization code grant for this client. MCP requests `response_type=code`. Keep the existing browser redirect and its response type (the public web app defaults to `id_token`).
- Add `<om-url>/mcp/callback` to your provider’s allowed redirect URIs. Use the external address where users reach the OpenMetadata MCP server, for example `https://catalog.example.com/mcp/callback`.
$$

$$section
## Scopes $(id="scopes")

- **Definition:** OAuth2 scopes to request from the OIDC provider.
- **Default:** openid profile email
- **Example:** openid profile email groups
- **Why it matters:** Determines what user information OpenMetadata can access.
- **Common scopes:**
  - `openid`: Required for OIDC
  - `profile`: Access to user profile information
  - `email`: Access to user email address
  - `groups`: Access to user group memberships (if supported)
$$

$$section
## End Session With Identity Provider $(id="endSessionWithProvider")

- **Definition:** Ends the OpenMetadata session when the provider stops renewing the user's tokens.
- **Default:** Off
- **Why it matters:** When on, OpenMetadata renews the provider's tokens on the provider's schedule while the user is active, and signs the user out once the provider rejects its refresh token, for example after the token expires or is revoked, or the user is disabled. When off, a session lasts the configured session expiry whatever happens at the provider.
- **Note:**
  - Only applies to confidential clients
  - On providers that revoke refresh tokens with the provider session, such as Keycloak, signing out there or reaching its idle or maximum session lifetime also signs the user out of OpenMetadata.
  - While on, OpenMetadata access tokens never outlive the provider's access tokens, so browsers refresh them more often.
$$

$$section
## Public Key / JWK URI $(id="publicKey")

- **Definition:** Public key or JSON Web Key Set URI for token validation.
- **Example:** https://auth.yourcompany.com/.well-known/jwks.json
- **Why it matters:** Used to verify the signature of JWT tokens.
- **Note:** Usually auto-discovered from the OIDC provider's discovery document.
$$

$$section
## JWT Principal Claims $(id="principals")

> ⚠️ **CRITICAL WARNING**: Incorrect claims will **lock out ALL users including admins**!
> - These claims MUST exist in JWT tokens from your OIDC provider
> - Order matters: first matching claim is used for user identification
> - **Default values (email, preferred_username, sub) work for most standard OIDC providers**
> - Verify with your provider's documentation before changing

- **Definition:** JWT claim names that contain user principal information.
- **Default:** ["email", "preferred_username", "sub"] (recommended)
- **Example:** ["email", "username", "sub"]
- **Why it matters:** Maps JWT claims to OpenMetadata user identities.
$$

$$section
### JWT Principal Claims Mapping $(id="jwtPrincipalClaimsMapping")

- **Definition:** Maps JWT claims to OpenMetadata user attributes. (Overrides JWT Principal Claims if set)
- **Example:** ["email:email", "username:preferred_username"]
- **Why it matters:** Controls how user information from your OIDC provider maps to OpenMetadata user profiles.
- **Note:** Format: "openmetadata_field:jwt_claim"
- **Validation Requirements:**
  - Both `username` and `email` mappings must be present when this field is used
  - Only `username` and `email` keys are allowed; no other keys are permitted
  - If validation fails, errors will be displayed on this specific field
- **Important:** JWT Principal Claims Mapping is **rarely needed** for most OIDC configurations. The default JWT Principal Claims handle user identification correctly. Only configure this if you have specific custom claim requirements.
$$

$$section
## JWT Team Claim Mapping $(id="jwtTeamClaimMapping")

- **Definition:** JWT claim or attribute containing team/department information for automatic team assignment.
- **Example:** "department", "groups", "organization", "team"
- **Why it matters:** Automatically assigns users to existing OpenMetadata teams based on their OIDC provider attributes during login.
- **How it works:**
  - Extracts the value(s) from the specified JWT claim (e.g., if set to "department", reads user's department from the ID token)
  - For array claims (like "groups"), processes all values in the array
  - Matches the extracted value(s) against existing team names in OpenMetadata
  - Assigns the user to all matching teams that are of type "Group"
  - If a team doesn't exist or is not of type "Group", a warning is logged but authentication continues
- **OIDC Provider Configuration:**
  - Ensure the claim/attribute is included in the ID token by your OIDC provider
  - Common attributes: "department", "organization", "groups", "roles"
  - Configure custom claims in your OIDC provider's claim mapping settings
  - For group-based teams, include "groups" scope in the OIDC request
- **Note:** 
  - The team must already exist in OpenMetadata for assignment to work
  - Only teams of type "Group" can be auto-assigned (not "Organization" or "BusinessUnit" teams)
  - Team names are case-sensitive and must match exactly
  - Multiple team assignments are supported for array claims (e.g., "groups")
$$

$$section
## Principal Domain $(id="principalDomain")

- **Definition:** Domain to append to usernames if not present in claims.
- **Example:** company.com
- **Why it matters:** Ensures consistent user identification across systems.
- **Optional:** Only needed if usernames don't include domain information.
$$

$$section
### Allowed Domains $(id="allowedDomains")

- **Definition:** List of email domains that are permitted to access OpenMetadata.
- **Example:** ["company.com", "external-partner.com"]
- **Why it matters:** Provides fine-grained control over which email domains can authenticate via your OIDC provider.
- **Note:**
  - Works in conjunction with `enforcePrincipalDomain`
  - When `enforcePrincipalDomain` is enabled, only users with email addresses from these domains can access OpenMetadata
  - Leave empty or use single `principalDomain` if you only have one domain
  - Useful for multi-domain organizations or when integrating with providers that support multiple domains
$$

$$section
## Admin Principals $(id="adminPrincipals")

- **Definition:** List of user principals who should have admin access.
- **Example:** ["admin", "sysadmin", "john.doe"]
- **Why it matters:** Grants administrative privileges to specific users.
- **Note:**
  - Use usernames (NOT email addresses) - these are derived from the email prefix (part before @)
  - Add each username as its own entry. Entries must match a username exactly, so an entry such as `jane.doe@company.com, john.smith@company.com` gives no one admin access.
  - To check a username, run **Test Login**: its result shows the username under **User**.
- **Security:** Ensure these users are trusted administrators.
$$

$$section
## Enable Self Signup $(id="selfSignup")

- **Definition:** Allow new users to create accounts through OIDC authentication.
- **Default:** false
- **Why it matters:** Controls whether unknown users can automatically create accounts.
- **Security consideration:** Enable only if you trust all users from your OIDC provider.
$$

$$section
## Custom Provider Name $(id="providerName")

- **Definition:** Display name for your custom OIDC provider.
- **Example:** "Company SSO" or "Internal Auth"
- **Why it matters:** Shown to users on login screens and in UI.
- **Optional:** Defaults to "Custom OIDC" if not specified.

## Common OIDC Provider Examples

### Keycloak
```
Authority: https://keycloak.company.com/realms/your-realm
Client ID: openmetadata-client
Scopes: openid profile email groups
```

### Authentik
```
Authority: https://auth.company.com/application/o/openmetadata/
Client ID: your-client-id
Scopes: openid profile email groups
```

### Generic OIDC Provider
```
Authority: https://your-provider.com
Client ID: your-app-client-id
Scopes: openid profile email
```

## Troubleshooting

**Authentication fails:** Verify that your callback URL is registered with your OIDC provider and the client credentials are correct.

**Token validation errors:** Check that the token validation algorithm matches your provider and the public key/JWK URI is accessible.

**User mapping issues:** Review your JWT principal claims configuration to ensure proper user identification.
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
