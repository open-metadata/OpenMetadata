# Purview

In this section, we provide guides and references to use the Microsoft Purview connector.

The connector migrates curated metadata from Microsoft Purview onto assets that already exist in OpenMetadata: descriptions, owners and experts, classifications, glossaries, domains, data products, lineage drawn in Purview, data quality rules and custom attributes. It never creates tables, users or teams, so run the native connectors for your sources and provision users with SSO or SCIM first.

## Requirements

- A Microsoft Entra ID app registration with a client secret or a certificate.
- The **Data Reader** role on the root collection of the Purview Data Map.
- A Unified Catalog reader role, to migrate domains, data products, Unified Catalog terms, critical data elements and data quality rules. Turn off **Enable Unified Catalog** if the account has none.

## Connection Details

$$section
### Purview Account Name $(id="accountName")

The Purview account name, as in `https://<accountName>.purview.azure.com`.
$$

$$section
### Entra Tenant ID $(id="tenantId")

The Microsoft Entra ID tenant of the app registration.
$$

$$section
### Entra Application Client ID $(id="clientId")

The application (client) ID of the app registration.
$$

$$section
### Entra Service Principal Credential $(id="authType")

A client secret, or a PEM certificate and its private key (with the passphrase when the key is encrypted).
$$

$$section
### Authority URI $(id="authorityUri")

The Microsoft Entra ID sign-in authority. Defaults to `https://login.microsoftonline.com/`; change it only for a sovereign cloud.
$$

$$section
### Data Map Endpoint $(id="dataMapEndpoint")

Overrides the Data Map address, which is `https://<accountName>.purview.azure.com` by default. Set it when the account is reached through a private endpoint or a sovereign cloud.
$$

$$section
### Unified Catalog Endpoint $(id="unifiedCatalogEndpoint")

The Unified Catalog API address. Defaults to `https://api.purview-service.microsoft.com`.
$$

$$section
### Enable Classic Catalog $(id="enableClassicCatalog")

Read the Purview Data Map: classic glossaries, curation on assets, and lineage.
$$

$$section
### Enable Unified Catalog $(id="enableUnifiedCatalog")

Read the Unified Catalog: domains, data products, terms, critical data elements and data quality rules. Turn it off when the account has no Unified Catalog, or the app registration has no Unified Catalog reader role.
$$

$$section
### Dry Run $(id="dryRun")

On by default. The run reads Purview, matches assets and reports what it would write, without writing anything. Turn it off to migrate.
$$

$$section
### Overwrite Metadata $(id="overwriteMetadata")

Replace descriptions, display names and certifications already set in OpenMetadata. Owners, tags and other lists are always merged.
$$

$$section
### Include Legacy Descriptions $(id="includeLegacyDescriptions")

Use a classic asset's `description` when it has no user description. Off by default, because Purview scans can fill `description` from the source. Has no effect when **Include Descriptions** is off.
$$

$$section
### Include Descriptions $(id="includeDescriptions")

Migrate descriptions onto existing assets and their columns.
$$

$$section
### Include Owners $(id="includeOwners")

Migrate Purview owners and experts, matched to existing users and teams.
$$

$$section
### Include Tags $(id="includeTags")

Migrate Purview classifications and labels as tags.
$$

$$section
### Include Glossaries $(id="includeGlossaries")

Migrate Purview glossaries and terms. When off, term assignments on assets are skipped too.
$$

$$section
### Include Lineage $(id="includeLineage")

Migrate lineage that exists only in Purview, between existing assets. An edge OpenMetadata already has keeps its details and gains Purview's column lineage.
$$

$$section
### Include Custom Properties $(id="includeCustomProperties")

Migrate Purview custom attributes as custom properties.
$$

$$section
### Classification Name $(id="classificationName")

The OpenMetadata classification that Purview classifications and labels are created under. Defaults to `Purview`.
$$

$$section
### Target Services $(id="targetServices")

The OpenMetadata services holding the assets Purview describes. Each Purview asset is matched to the listed service whose connection names the same source: its host, Snowflake account, Data Factory name or storage account. Leave empty to consider every service. Set **Purview Server** on a row when Purview names the source differently, for example through a private endpoint, and on every Databricks or Unity Catalog service, set to its metastore id: those assets match only a pinned service. An asset that fits no listed service, or several, is reported and not written.
$$

$$section
### Advanced Asset Mappings $(id="assetMappings")

Regular-expression rules for Purview asset types the connector does not match on its own, or to replace how a built-in type matches. A rule for a type decides alone for that type.
$$

$$section
### Identity Limit $(id="identityLimit")

The most OpenMetadata users and teams read to match Purview contacts. Defaults to 100,000. When there are more, no contact is matched for the run, since owners from a partial list could be wrong; everything else still migrates.
$$

$$section
### Page Size $(id="pageSize")

How many items each Purview request returns, from 1 to 1,000. Defaults to 100.
$$

$$section
### Request Timeout (Seconds) $(id="requestTimeoutSeconds")

How long to wait for each Purview request, from 1 to 300 seconds. Defaults to 60.
$$

$$section
### Max Retries $(id="maxRetries")

How many times a throttled or failed Purview request (HTTP 429 or 5xx) is retried, from 0 to 10. Defaults to 5. A `Retry-After` header from Purview is honored.
$$
