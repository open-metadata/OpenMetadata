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
/**
 * This schema defines the JWT Configuration.
 */
export interface JwtTokenConfiguration {
    /**
     * JWT Issuer
     */
    jwtissuer: string;
    /**
     * Key ID
     */
    keyId: string;
    /**
     * Algorithm-neutral alias for Private Key File Path (PKCS#8 DER; supports RSA and ML-DSA
     * keys). Takes precedence over rsaprivateKeyFilePath when set.
     */
    privateKeyFilePath?: string;
    /**
     * Algorithm-neutral alias for Public Key File Path (X.509 DER; supports RSA and ML-DSA
     * keys). Takes precedence over rsapublicKeyFilePath when set.
     */
    publicKeyFilePath?: string;
    /**
     * Private Key File Path (PKCS#8 DER; supports RSA and ML-DSA keys)
     */
    rsaprivateKeyFilePath?: string;
    /**
     * Public Key File Path (X.509 DER; supports RSA and ML-DSA keys)
     */
    rsapublicKeyFilePath?: string;
}
