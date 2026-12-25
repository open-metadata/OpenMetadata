# PowerBI

In this section, we provide guides and references to use the PowerBI connector.

## Requirements

To access the PowerBI APIs and import dashboards, charts, and datasets from PowerBI into OpenMetadata, a **PowerBI Pro** license is necessary.

### Last successful semantic model refresh

When data model ingestion is enabled, the Power BI cloud connector checks up to 60 recent refresh history entries per semantic model. It records the latest valid completion time with status `Completed` in `lifeCycle.updated.timestamp` as UTC epoch milliseconds. The model shows this timestamp under **Updated at source**. It records a completed refresh of the source data separately from the configured refresh schedule, the time OpenMetadata updated the catalog entry, and any profiling run.

Newer failed or running attempts leave the last successful refresh intact. Unavailable or unsupported history leaves any previously recorded timestamp in place and other metadata ingestion continues. The connector does not request history for a DirectQuery semantic model, which Power BI never refreshes. If Power BI rate-limits a history request, the connector skips the remaining history reads for that run. A newly ingested model without an available successful completion has no source update timestamp. Power BI excludes OneDrive refresh history from this endpoint.

When the ingestion identity has no access to a semantic model's refresh history, through missing permission or workspace membership, the connector logs it at info level and adds no warning to the ingestion summary. Other refresh history problems, such as rate limiting or an unavailable API, appear as warnings in the ingestion log and summary. The log names every affected semantic model.

The ingestion identity needs **Write** permission on each semantic model to read its refresh history. For delegated access, Microsoft also lists the `Dataset.Read.All` or `Dataset.ReadWrite.All` scope. Admin API access for discovery is separate from semantic model access: with **Use PowerBI Admin APIs** enabled, the connector also lists workspaces the identity is not a member of, and Power BI answers 404 for the refresh history of every model there. After the first 404 in such a workspace, the connector skips the rest of its models and logs that the identity needs workspace membership. See [Get Refresh History In Group](https://learn.microsoft.com/en-us/rest/api/power-bi/datasets/get-refresh-history-in-group).

## PowerBI Account Setup and Permissions

### Step 1: Create an Azure AD app and configure the PowerBI Admin console

Please follow the steps mentioned <a href="https://docs.microsoft.com/en-us/power-bi/developer/embedded/embed-service-principal" target="_blank">here</a> for setting up the Azure AD application service principle and configure PowerBI admin settings.

Login to <a href="https://app.powerbi.com/" target="_blank">Power BI</a> as Admin and from the `Tenant` settings allow the following permissions:
- Allow service principles to use Power BI APIs,
- Allow service principals to use read-only Power BI admin APIs,
- Enhance admin APIs responses with detailed metadata,
- Service principals can call Fabric public APIs (optional). Needed only for the table lineage of Dataflow Gen2 items created with CI/CD (Git integration, deployment pipelines and Public API scenarios): their definition is read through the Fabric API, which also needs the service principal to have the **Contributor** role on the workspaces that hold them. Without it, these dataflows and their lineage to semantic models are still ingested.

### Step 2: Provide necessary API permissions to the app

Go to the `Azure Ad app registrations` page, select your app and add the dashboard permissions to the app for PowerBI service and grant admin consent for the same:

The required permissions are:
- `Dashboard.Read.All`

Optional Permissions: (Without granting these permissions, the dataset information cannot be retrieved and the lineage and datamodels processing will be skipped)
- `Dataset.Read.All`

$$note
Make sure that in the API permissions section, **Tenant**-related permissions are not being given to the app
Please refer <a href="https://stackoverflow.com/questions/71001110/power-bi-rest-api-requests-not-authorizing-as-expected" target="_blank">here</a> for detailed explanation
$$

### Step 3: Create New PowerBI workspace

The service principal only works with <a href="https://docs.microsoft.com/en-us/power-bi/collaborate-share/service-create-the-new-workspaces" target="_blank">new workspaces</a> (<a href="https://community.powerbi.com/t5/Service/Error-while-executing-Get-dataset-call-quot-API-is-not/m-p/912360#M85711" target="_blank">reference</a>).

You can find further information on the PowerBi connector in the <a href="https://docs.open-metadata.org/connectors/dashboard/powerbi" target="_blank">docs</a>.

## Connection Details

$$section
### Client ID $(id="clientId")

To get the Client ID (also known as application ID), follow these steps:

1. Log into <a href="https://ms.portal.azure.com/#allservices" target="_blank">Microsoft Azure</a>.
2. Search for `App registrations` and select the `App registrations link`.
3. Select the `Azure AD` app you're using for embedding your Power BI content.
4. From the `Overview` section, copy the `Application (client) ID`.
$$

$$section
### Client Secret $(id="clientSecret")

To get the client secret, follow these steps:

1. Log into <a href="https://ms.portal.azure.com/#allservices" target="_blank">Microsoft Azure</a>.
2. Search for `App registrations` and select the `App registrations link`.
3. Select the `Azure AD` app you're using for embedding your Power BI content.
4. Under `Manage`, select `Certificates & secrets`.
5. Under `Client secrets`, select `New client secret`.
6. In the `Add a client secret` pop-up window, provide a description for your application secret. Choose when the application should expire, and select `Add`.
7. From the `Client secrets` section, copy the string in the `Value` column of the newly created application secret.
$$

$$section
### Tenant ID $(id="tenantId")

To get the tenant ID, follow these steps:

1. Log into <a href="https://ms.portal.azure.com/#allservices" target="_blank">Microsoft Azure</a>.
2. Search for `App registrations` and select the `App registrations link`.
3. Select the `Azure AD` app you're using for Power BI.
4. From the `Overview` section, copy the `Directory (tenant) ID`.
$$

$$section
### API URL $(id="apiURL")

API URL to call powerbi REST Apis to extract metadata.

If you don't specify a URL for the REST Apis, we'll use the default value of `https://api.powerbi.com`.
$$

$$section
### Authority URI $(id="authorityURI")

To identify a token authority, you can provide a URL that points to the authority in question.

If you don't specify a URL for the token authority, we'll use the default value of `https://login.microsoftonline.com/`.
$$

$$section
### Host Port $(id="hostPort")

To connect with your Power BI instance, you'll need to provide the host URL. If you're using an on-premise installation of Power BI, this will be the domain name associated with your instance.

If you don't specify a host URL, we'll use the default value of `https://app.powerbi.com` to connect with your Power BI instance.
$$

$$section
### Scope $(id="scope")

To let OM use the Power BI APIs using your Azure AD app, you'll need to add the following scopes:
- `https://analysis.windows.net/powerbi/api/.default`

Instructions for adding these scopes to your app can be found by following this link: https://analysis.windows.net/powerbi/api/.default.
$$

$$section
### Pagination Entity Per Page $(id="pagination_entity_per_page")

The pagination limit for Power BI APIs can be set using this parameter. The limit determines the number of records to be displayed per page.

By default, the pagination limit is set to 100 records, which is also the maximum value allowed.
$$

$$section
### Use Admin APIs $(id="useAdminApis")

Option for using the PowerBI admin APIs:
- `Enabled` (Use PowerBI Admin APIs)
Using the admin APIs will fetch the dashboard and chart metadata from all the workspaces available in the PowerBI instance.
There are no limitations on the Datasets that are retrieved for creating lineage information.

- `Disabled` (Use Non-Admin PowerBI APIs)
Using the non-admin APIs will only fetch the dashboard and chart metadata from the workspaces that have the security group of the service principal assigned to them.
Also lineage information can only be generated if the dataset is a <a href="https://learn.microsoft.com/en-us/rest/api/power-bi/push-datasets" target="_blank">Push Dataset</a>.
For more information please visit the PowerBI official documentation <a href="https://learn.microsoft.com/en-us/rest/api/power-bi/push-datasets/datasets-get-tables#limitations" target="_blank">here</a>.

$$

$$section
### Include Hidden Fields $(id="includeHiddenFields")

Option for ingesting the tables, columns and measures that are marked as hidden in Power BI:
- `Enabled` (default)
Hidden tables, columns and measures are ingested into the Dashboard Data Model. Hidden measures keep the `MEASURE_HIDDEN` data type.

- `Disabled`
Hidden tables, columns and measures are skipped. Hidden fields that were already ingested are removed on the next ingestion, together with their tags and descriptions. Metrics already created for measures of hidden tables are not removed.
$$

$$section
### PowerBI .pbit Files Source $(id="pbitFilesSource")

Optional file source (`local`, `s3`, `azure`, or `gcs`) used to extract table and column lineage from Power BI `.pbit` templates and PBIP/TMDL semantic model folders (`*.SemanticModel/definition/*.tmdl`, `.platform`, and sibling `*.Report/definition.pbir`). Both `.pbit` archives and TMDL directories can coexist under the same path or bucket prefix.
$$
