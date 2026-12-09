# AWS role assumption passes the configured external ID

- **Status:** Accepted
- **Revisions:** v1 2026-12-09 (initial)
- **Deciders:** OpenMetadata maintainers
- **Guard:** `AwsCredentialsUtilTest`

## Context

Bedrock completions and embeddings use the same `llmConfiguration.bedrock.awsConfig`.
A cross-account IAM role can require an external ID in its trust policy.

## Decision

`AWSBaseConfig.assumeRoleExternalId` is optional and requires a nonblank `assumeRoleArn`.
The shared AWS credentials provider passes a nonblank ID to regional STS and uses the SDK's cache
for the assumed session. If STS denies the request, credential resolution fails.

Each Bedrock client owns its credentials provider. Closing the provider releases the SDK session
cache and its STS client. Bedrock uses `collate-bedrock` as its fallback role session name.

## Consequences

One target role covers both Bedrock clients in a server. The AWS SDK's source credentials
authenticate to STS, and the assumed credentials sign the Bedrock calls.
