# OpenMetadata supports RFC 9964 ML-DSA and RSA JWT signing keys and optional user PAT rotation

- **Status:** Accepted
- **Revisions:** v1 2026-12-05 (initial)
- **Deciders:** Sriharsha Chintalapani
- **Guard:** `MlDsaJwtSigningTest`, `PersonalAccessTokenRegeneratorTest`, `SystemRepositorySigningKeyStatusTest`, `OpenMetadataOperationsJwksTest`, `BotTokenRegeneratorTest`, `OAuthHttpStatelessServerTransportProviderTest`, `OpsRegenerateBotTokensIT`
- **Related:** ADR:2026-11-12-openmetadata-signs-its-own-tokens-with-rs256, ADR:2026-11-06-rotating-the-jwt-signing-key-is-a-hard-cut, ADR:2026-11-19-the-shipped-default-fernet-key-is-reported-not-refused, docs/jwt-signing-key-rotation.md

## Context

OpenMetadata previously loaded only RSA signing keys and signed its own tokens strictly with RS256.
Accelerated post-quantum cryptography timelines (CNSA 2.0, NIST FIPS 204, and IETF RFC 9964 for
ML-DSA in JOSE/JWS/JWK) require an opt-in post-quantum signing path for all OpenMetadata deployments
without breaking existing RSA installations or downstream distributions (`openmetadata-collate`).

Separately, `openmetadata-ops.sh regenerate-bot-tokens` rotated only bot JWTs, leaving user-level
Personal Access Tokens (PATs) signed under the retired key, and servers gave no startup or Health
Check diagnostic when running the repo's shipped default `conf/private_key.der` or an RSA key
shorter than 3072 bits.

## Decision

- `JWTTokenGenerator` detects the key algorithm from the configured PKCS#8 DER private key and
  X.509 SPKI DER public key:
  - RSA keys continue signing with `RS256` and verifying `RS256`, `RS384`, and `RS512`
    (preserving ADR:2026-11-12-openmetadata-signs-its-own-tokens-with-rs256).
  - ML-DSA keys (`ML-DSA-44`, `ML-DSA-65`, `ML-DSA-87`, backed by Bouncy Castle) sign and verify
    strictly with the matching RFC 9964 algorithm identifier and publish an RFC 9964 `kty: "AKP"`
    JWK (`alg`, `pub`, `kid`, `use`) on `/api/v1/system/config/jwks`.
- `jwtTokenConfiguration` adds optional algorithm-neutral `privateKeyFilePath` and
  `publicKeyFilePath` fields while keeping `rsaprivateKeyFilePath` and `rsapublicKeyFilePath`
  accepted for both RSA and ML-DSA keys so existing Helm, Docker Compose, and Collate configs
  continue working unchanged.
- `OAuthHttpStatelessServerTransportProvider` advertises the active signing algorithm from
  `JWTTokenGenerator.getSigningAlgorithm()` in OpenID discovery.
- `conf/openmetadata.yaml` raises default `SERVER_MAX_REQUEST_HEADER_SIZE` and
  `SERVER_INPUT_BUFFER_SIZE` from `8KiB` to `16KiB` so 5-6.8 KB ML-DSA bearer headers plus browser
  headers read in one buffer and do not trigger HTTP 431.
- Following ADR:2026-11-19-the-shipped-default-fernet-key-is-reported-not-refused, running the
  shipped default JWT signing key logs an error on startup and fails the `Signing Key` step of
  `/api/v1/system/status` without refusing startup. Own RSA keys shorter than 3072 bits log a
  startup warning and report an informational pass on `/api/v1/system/status`.
- `openmetadata-ops.sh regenerate-bot-tokens` adds `--include-user-tokens` (default `false`) to
  re-sign all active, unexpired user Personal Access Tokens in `user_tokens` under the configured
  signing key, preserving each token's name, owner, and original expiry while skipping expired
  tokens and honoring `--skip-current`.
- PAT rotation pages `user_tokens` by token UUID in keyset batches of 200 (`PAGE_SIZE = 200`); each
  replacement gets a fresh row UUID so `CredentialVerifier`'s key-id fingerprint detects the
  rotation within `maxStaleness`, and replacement ids issued in the same run are tracked in
  `newlyIssuedTokenIds` and skipped if they sort ahead of the current keyset cursor.

## Consequences

Every OpenMetadata deployment can adopt post-quantum ML-DSA-65/87 JWT signing on Java 21 with zero
new dependencies, zero database migrations, and full backwards compatibility for RSA deployments and
`openmetadata-collate`. External verifiers reading `/api/v1/system/config/jwks` must support RFC
9964 `kty: "AKP"` before a deployment switches from RSA to ML-DSA. Single-key hard-cut rotation from
ADR:2026-11-06-rotating-the-jwt-signing-key-is-a-hard-cut remains the rotation model.
