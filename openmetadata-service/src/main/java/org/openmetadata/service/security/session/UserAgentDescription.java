package org.openmetadata.service.security.session;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.openmetadata.schema.auth.SessionDeviceType;

/**
 * Browser, operating system and device type read from a User-Agent, to show a session to its user
 * (ADR:2026-12-01-session-location-comes-from-proxy-geo-headers-and-the-ip-is-never-read).
 */
public record UserAgentDescription(String browser, String os, SessionDeviceType deviceType) {
  static final String IOS = "iOS";
  static final String ANDROID = "Android";
  private static final Set<String> MOBILE_OPERATING_SYSTEMS = Set.of(IOS, ANDROID);

  private record Rule(Pattern pattern, String name) {
    Rule(String regex, String name) {
      this(Pattern.compile(regex), name);
    }
  }

  // Order matters: Edge and Opera also send "Chrome/", Chrome also sends "Safari/", and iPadOS can
  // send "Mac OS X".
  private static final List<Rule> BROWSERS =
      List.of(
          new Rule("Edg(e|A|iOS)?/", "Edge"),
          new Rule("OPR/|Opera", "Opera"),
          new Rule("SamsungBrowser/", "Samsung Internet"),
          new Rule("Firefox/|FxiOS/", "Firefox"),
          new Rule("Chrome/|CriOS/", "Chrome"),
          new Rule("Safari/", "Safari"));

  private static final List<Rule> OPERATING_SYSTEMS =
      List.of(
          new Rule("iPhone|iPad|iPod", IOS),
          new Rule("Android", ANDROID),
          new Rule("Windows", "Windows"),
          new Rule("CrOS", "ChromeOS"),
          new Rule("Mac OS X|Macintosh", "macOS"),
          new Rule("Linux", "Linux"));

  /**
   * Laptops and desktops send the same User-Agent, so any device not on a mobile OS, including an
   * unrecognised one, is a desktop.
   */
  public static UserAgentDescription of(String userAgent) {
    String os = firstMatch(userAgent, OPERATING_SYSTEMS);
    boolean isMobile = os != null && MOBILE_OPERATING_SYSTEMS.contains(os);
    return new UserAgentDescription(
        firstMatch(userAgent, BROWSERS),
        os,
        isMobile ? SessionDeviceType.MOBILE : SessionDeviceType.DESKTOP);
  }

  private static String firstMatch(String userAgent, List<Rule> rules) {
    return nullOrEmpty(userAgent)
        ? null
        : rules.stream()
            .filter(rule -> rule.pattern().matcher(userAgent).find())
            .map(Rule::name)
            .findFirst()
            .orElse(null);
  }
}
