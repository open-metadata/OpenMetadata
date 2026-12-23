package org.openmetadata.service.security;

import com.auth0.jwk.Jwk;
import com.auth0.jwk.JwkProvider;
import com.auth0.jwk.SigningKeyNotFoundException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.openmetadata.service.security.jwt.JWKSKey;
import org.openmetadata.service.security.jwt.JWTTokenGenerator;
import org.openmetadata.service.security.jwt.JwtSigningKey;

public class LocalJwkProvider implements JwkProvider {
  private final Jwk self;

  LocalJwkProvider() {
    var jwtGen = JWTTokenGenerator.getInstance();
    var key = jwtGen.getJWKSResponse().getJwsKeys().getFirst();
    self = Jwk.fromValues(jwkValues(key));
  }

  private static Map<String, Object> jwkValues(JWKSKey key) {
    Map<String, Object> values = new LinkedHashMap<>();
    putIfPresent(values, "kid", key.getKid());
    putIfPresent(values, "kty", key.getKty());
    putIfPresent(values, "alg", key.getAlg());
    putIfPresent(values, "n", key.getN());
    putIfPresent(values, "e", key.getE());
    putIfPresent(values, JwtSigningKey.AKP_PUBLIC_KEY_PARAM, key.getPub());
    return values;
  }

  private static void putIfPresent(Map<String, Object> values, String name, String value) {
    if (value != null) {
      values.put(name, value);
    }
  }

  boolean hasKey(String kid) {
    return self.getId().equals(kid);
  }

  @Override
  public Jwk get(String kid) throws com.auth0.jwk.JwkException {
    // Only return the key if the kid matches
    if (hasKey(kid)) {
      return self;
    }
    throw new SigningKeyNotFoundException("No key found with kid: " + kid, null);
  }
}
