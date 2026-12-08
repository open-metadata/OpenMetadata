package org.openmetadata.service.security.auth.validator;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.Key;
import java.security.KeyStoreSpi;
import java.security.NoSuchAlgorithmException;
import java.security.Provider;
import java.security.Security;
import java.security.cert.Certificate;
import java.util.Date;
import java.util.Enumeration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

/**
 * On a BC FIPS JVM, Google's bundled google.p12 trust store cannot be loaded, so a Google
 * confidential client could not be validated or saved. A provider whose key stores fail to load,
 * ahead of every other provider, stands in for that JVM here.
 */
@Isolated("registers a JCA provider for the whole JVM")
class GoogleAuthValidatorKeyStoreTest {

  @Test
  void generateAuthorizationUrl_doesNotNeedAKeyStore() throws Exception {
    Provider provider = new FailingKeyStoreProvider();
    Security.insertProviderAt(provider, 1);
    try {
      String url =
          new GoogleAuthValidator()
              .generateAuthorizationUrl(
                  "123456789012-abc.apps.googleusercontent.com",
                  "secret",
                  "http://localhost:8585/callback",
                  "online",
                  "consent",
                  "openid email profile");

      assertTrue(url.startsWith("https://accounts.google.com/o/oauth2/auth?"), url);
      assertTrue(url.contains("client_id=123456789012-abc.apps.googleusercontent.com"), url);
      assertTrue(url.contains("prompt=consent"), url);
    } finally {
      Security.removeProvider(provider.getName());
    }
  }

  private static final class FailingKeyStoreProvider extends Provider {
    FailingKeyStoreProvider() {
      super("FailingKeyStores", "1.0", "Key stores that fail to load");
      for (String type : new String[] {"PKCS12", "JKS"}) {
        putService(
            new Service(this, "KeyStore", type, FailingKeyStore.class.getName(), null, null) {
              @Override
              public Object newInstance(Object parameter) {
                return new FailingKeyStore();
              }
            });
      }
    }
  }

  /** Fails like BC FIPS does on google.p12; nothing past load is reached. */
  private static final class FailingKeyStore extends KeyStoreSpi {
    @Override
    public void engineLoad(InputStream stream, char[] password) throws IOException {
      throw new IOException(
          "keystore password was incorrect",
          new NoSuchAlgorithmException("Null or empty transformation"));
    }

    @Override
    public Key engineGetKey(String alias, char[] password) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Certificate[] engineGetCertificateChain(String alias) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Certificate engineGetCertificate(String alias) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Date engineGetCreationDate(String alias) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void engineSetKeyEntry(String alias, Key key, char[] password, Certificate[] chain) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void engineSetKeyEntry(String alias, byte[] key, Certificate[] chain) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void engineSetCertificateEntry(String alias, Certificate cert) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void engineDeleteEntry(String alias) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Enumeration<String> engineAliases() {
      throw new UnsupportedOperationException();
    }

    @Override
    public boolean engineContainsAlias(String alias) {
      throw new UnsupportedOperationException();
    }

    @Override
    public int engineSize() {
      throw new UnsupportedOperationException();
    }

    @Override
    public boolean engineIsKeyEntry(String alias) {
      throw new UnsupportedOperationException();
    }

    @Override
    public boolean engineIsCertificateEntry(String alias) {
      throw new UnsupportedOperationException();
    }

    @Override
    public String engineGetCertificateAlias(Certificate cert) {
      throw new UnsupportedOperationException();
    }

    @Override
    public void engineStore(OutputStream stream, char[] password) {
      throw new UnsupportedOperationException();
    }
  }
}
