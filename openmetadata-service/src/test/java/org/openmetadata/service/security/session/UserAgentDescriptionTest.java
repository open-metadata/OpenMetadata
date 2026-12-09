package org.openmetadata.service.security.session;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openmetadata.schema.auth.SessionDeviceType;

class UserAgentDescriptionTest {

  @ParameterizedTest(name = "{1} on {2} ({3})")
  @CsvSource(
      delimiter = '|',
      nullValues = "null",
      value = {
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36|Chrome|macOS|DESKTOP",
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0|Edge|Windows|DESKTOP",
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 OPR/115.0.0.0|Opera|Windows|DESKTOP",
        "Mozilla/5.0 (X11; Ubuntu; Linux x86_64; rv:133.0) Gecko/20100101 Firefox/133.0|Firefox|Linux|DESKTOP",
        "Mozilla/5.0 (X11; CrOS x86_64 14541.0.0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36|Chrome|ChromeOS|DESKTOP",
        "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1|Safari|iOS|MOBILE",
        "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) CriOS/131.0.6778.73 Mobile/15E148 Safari/604.1|Chrome|iOS|MOBILE",
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36|Chrome|Android|MOBILE",
        "Mozilla/5.0 (iPad; CPU OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1|Safari|iOS|MOBILE",
        // iPadOS 13+ in its default desktop mode sends a Mac User-Agent; it is indistinguishable.
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15|Safari|macOS|DESKTOP",
        "Mozilla/5.0 (Linux; Android 14; SM-S918B) AppleWebKit/537.36 (KHTML, like Gecko) SamsungBrowser/25.0 Chrome/121.0.0.0 Mobile Safari/537.36|Samsung Internet|Android|MOBILE",
      })
  void readsBrowserOsAndDeviceType(
      String userAgent, String browser, String os, SessionDeviceType deviceType) {
    UserAgentDescription description = UserAgentDescription.of(userAgent);

    assertEquals(browser, description.browser());
    assertEquals(os, description.os());
    assertEquals(deviceType, description.deviceType());
  }

  @ParameterizedTest(name = "unrecognised: {0}")
  @CsvSource(
      nullValues = "null",
      value = {"curl/8.7.1", "''", "null"})
  void anUnrecognisedClientIsAnUnnamedDesktop(String userAgent) {
    UserAgentDescription description = UserAgentDescription.of(userAgent);

    assertEquals(null, description.browser());
    assertEquals(null, description.os());
    assertEquals(SessionDeviceType.DESKTOP, description.deviceType());
  }
}
