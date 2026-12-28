# REST API Service
In this section, we provide guides and references to use the OpenAPI(REST) service connector.

You can find further information on the REST connector in the <a href="https://docs.open-metadata.org/connectors/api/rest" target="_blank">docs</a>.

## Connection Details

The OpenAPI schema source is configured under `openAPISchemaConnection`. Provide exactly one of the following options: a schema URL (`openAPISchemaURL`), a local file path (`openAPISchemaFilePath`), or an S3 file (`openAPISchemaS3URL` with `awsCredentials`). For example, in a YAML workflow:

```yaml
source:
  type: rest
  serviceName: petstore_data
  serviceConnection:
    config:
      type: Rest
      # Option 1: Fetch schema from a URL
      openAPISchemaConnection:
        openAPISchemaURL: https://petstore3.swagger.io/api/v3/openapi.json
      # Option 2: Read schema from a local file path
      # openAPISchemaConnection:
      #   openAPISchemaFilePath: /path/to/openapi.json
      # Option 3: Download schema from an S3 file
      # openAPISchemaConnection:
      #   openAPISchemaS3URL: https://<bucket>.s3.<region>.amazonaws.com/path/to/openapi.json
      #   awsCredentials:
      #     awsRegion: <aws-region>
      #     awsAccessKeyId: <aws-access-key-id>
      #     awsSecretAccessKey: <aws-secret-access-key>
      docURL: https://petstore3.swagger.io/
      # token: <jwt_token>
  sourceConfig:
    config:
      type: ApiMetadata
```

$$section
### Open API Schema URL $(id="openAPISchemaURL")

An OpenAPI schema URL typically refers to the URL where the OpenAPI Specification (OAS) document of a web service is hosted. The document defines the service's API, including available endpoints, request/response formats, authentication methods, etc. It is usually in JSON format. for e.g. `https://petstore3.swagger.io/api/v3/openapi.json`
$$

$$section
### Open API Schema File Path $(id="openAPISchemaFilePath")

Path to a local OpenAPI schema file (JSON or YAML) that is accessible from the ingestion environment, for e.g. `/path/to/openapi.json`. Use this instead of a schema URL when the schema is not hosted over HTTP.
$$

$$section
### Open API Schema S3 URL $(id="openAPISchemaS3URL")

S3 URL of the OpenAPI schema file (JSON or YAML), for e.g. `https://<bucket>.s3.<region>.amazonaws.com/path/to/openapi.json`. AWS credentials (`awsCredentials`) are required to download the schema from S3.
$$

$$section
### Documentation URL $(id="docURL")

Optional URL of the API documentation for the schema, for e.g. `https://petstore3.swagger.io/`. This is stored with the service so users can open the API docs from OpenMetadata.
$$

$$section
### Token $(id="token")

An authentication token to connect to an OpenAPI schema URL. It is only required if the API schema is protected or secured.
$$
