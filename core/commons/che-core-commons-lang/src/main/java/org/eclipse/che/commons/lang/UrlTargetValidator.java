/*
 * Copyright (c) 2012-2026 Red Hat, Inc.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *   Red Hat, Inc. - initial API and implementation
 */
package org.eclipse.che.commons.lang;

import static com.google.common.base.Strings.isNullOrEmpty;

import com.google.common.annotations.VisibleForTesting;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Checks that a URL derived from user input points at a target the server is allowed to reach.
 *
 * <p>Several endpoints take a URL from the user and make the server fetch it. Without a check on
 * the destination, such a URL can be aimed at a service that is only reachable from inside the
 * cluster - the cloud metadata endpoint, a port bound on the host itself - turning the server into
 * a proxy for the caller (SSRF).
 *
 * <p>Private networks are deliberately left reachable, so that an SCM server published only on an
 * internal address can be used. The cluster network is therefore not behind this check: the
 * Kubernetes API and neighbouring pods on {@code 10/8}, {@code 172.16/12} or {@code 192.168/16} can
 * be addressed by a URL that a user supplies. See {@link #isAllowedAddress(InetAddress)}.
 *
 * <p>The check can be turned off with the {@value #URL_DESTINATION_CHECK} environment variable, for
 * deployments whose SCM server is only reachable on an internal address and would therefore be
 * rejected. The same variable is read by the callers that restrict which URLs a devfile may refer
 * to and which hosts the user's credentials are sent to, so that one switch restores the behaviour
 * these deployments had before the checks existed. See {@link #isCheckEnabled()}.
 *
 * <p>Instead of turning the check off altogether, a deployment can name the sources it has to reach
 * in the {@value #ALLOWED_SOURCES_URLS} environment variable. A URL covered by that list is
 * accepted whatever it resolves to, while every other URL is still checked. See {@link
 * #isAllowedSource(String)}.
 */
public final class UrlTargetValidator {

  private static final Logger LOG = LoggerFactory.getLogger(UrlTargetValidator.class);

  /**
   * Name of the environment variable that switches the destination check on and off. Set it to
   * {@code true} (also accepted: {@code 1}, {@code yes} and {@code on}) to check every destination,
   * or to {@code false} ({@code 0}, {@code no}, {@code off}) to let the server request any host.
   * The check is on when the variable is unset.
   */
  public static final String URL_DESTINATION_CHECK = "URL_DESTINATION_CHECK";

  /**
   * Name of the environment variable holding the sources the destination check is not applied to, a
   * comma separated list of URLs. A URL is covered by an entry when it is that entry or lies under
   * it, so {@code https://gitlab.internal:8443/group} covers the files of every repository in that
   * group but nothing outside it. An entry given as a bare host covers that host on either scheme.
   */
  public static final String ALLOWED_SOURCES_URLS = "CHE_ALLOWED__SOURCES__URLS";

  /** Resolved value of {@link #URL_DESTINATION_CHECK}, {@code null} until it is first read. */
  private static volatile Boolean checkEnabled;

  /** Resolved value of {@link #ALLOWED_SOURCES_URLS}, {@code null} until it is first read. */
  private static volatile List<String> allowedSourcesUrls;

  private UrlTargetValidator() {}

  /**
   * Tells whether the destination check is on, that is not turned off by the {@value
   * #URL_DESTINATION_CHECK} environment variable. When it is off, every URL is accepted.
   *
   * <p>The variable is read once and remembered, as the environment cannot change while the server
   * runs.
   *
   * @return true if the check is enabled
   */
  public static boolean isCheckEnabled() {
    Boolean enabled = checkEnabled;
    if (enabled == null) {
      enabled = isCheckEnabledBy(System.getenv(URL_DESTINATION_CHECK));
      checkEnabled = enabled;
      if (!enabled) {
        LOG.warn(
            "{} is off: URLs supplied by users are fetched without checking their destination,"
                + " so the server can be made to request hosts only reachable from inside the"
                + " cluster (SSRF).",
            URL_DESTINATION_CHECK);
      }
    }
    return enabled;
  }

  /**
   * Tells whether the given URL is covered by the {@value #ALLOWED_SOURCES_URLS} list, that is
   * whether it is one of its entries or lies under one of them.
   *
   * <p>Both sides are compared as {@code scheme://host[:port]/path}, with the scheme and the host
   * lowercased, a default port dropped and a trailing slash removed, so that the way a URL happens
   * to be written does not decide whether it matches. The path has to match on a segment boundary:
   * an entry of {@code https://example.com/org} covers {@code https://example.com/org/repo} but not
   * {@code https://example.com/organisation}.
   *
   * @param url the URL about to be requested, may be null
   * @return true if the URL is an allowed source
   */
  @VisibleForTesting
  static boolean isAllowedSource(String url) {
    List<String> allowed = allowedSourcesUrls();
    if (allowed.isEmpty() || isNullOrEmpty(url)) {
      return false;
    }
    Optional<String> normalizedUrl = normalize(url);
    if (normalizedUrl.isEmpty()) {
      return false;
    }
    String target = normalizedUrl.get();
    // the scheme an entry written as a bare host is read on, so that such an entry covers the URL
    // whichever of http and https it uses
    String scheme = target.substring(0, target.indexOf("://"));
    for (String entry : allowed) {
      Optional<String> prefix = normalize(entry.contains("://") ? entry : scheme + "://" + entry);
      if (prefix.isPresent()
          && (target.equals(prefix.get()) || target.startsWith(prefix.get() + "/"))) {
        return true;
      }
    }
    return false;
  }

  /**
   * Reads {@value #ALLOWED_SOURCES_URLS} once and remembers it, as {@link #isCheckEnabled()} does
   * with its own variable.
   */
  private static List<String> allowedSourcesUrls() {
    List<String> allowed = allowedSourcesUrls;
    if (allowed == null) {
      allowed = parseAllowedSourcesUrls(System.getenv(ALLOWED_SOURCES_URLS));
      allowedSourcesUrls = allowed;
      if (!allowed.isEmpty()) {
        LOG.info(
            "{} names the sources the destination check is not applied to: {}",
            ALLOWED_SOURCES_URLS,
            allowed);
      }
    }
    return allowed;
  }

  /**
   * Parses the comma separated value of {@value #ALLOWED_SOURCES_URLS} into the list of sources the
   * destination check is not applied to. Blank entries are dropped, so that a trailing comma or a
   * value spread over several lines does not allow anything.
   */
  @VisibleForTesting
  static List<String> parseAllowedSourcesUrls(String value) {
    if (isNullOrEmpty(value)) {
      return Collections.emptyList();
    }
    List<String> urls = new ArrayList<>();
    for (String entry : value.split(",")) {
      String trimmed = entry.trim();
      if (!trimmed.isEmpty()) {
        urls.add(trimmed);
      }
    }
    return Collections.unmodifiableList(urls);
  }

  /**
   * Rewrites a URL into the form the {@value #ALLOWED_SOURCES_URLS} entries are compared in, empty
   * if it is not an absolute URL with a host. The query and the fragment are left out: they are not
   * what a URL addresses, and an entry carrying one would never match.
   */
  private static Optional<String> normalize(String url) {
    final URI uri;
    try {
      uri = new URI(url.trim());
    } catch (URISyntaxException e) {
      return Optional.empty();
    }
    String scheme = uri.getScheme();
    String host = uri.getHost();
    if (isNullOrEmpty(scheme) || isNullOrEmpty(host)) {
      return Optional.empty();
    }
    scheme = scheme.toLowerCase(Locale.ROOT);
    StringBuilder normalized =
        new StringBuilder(scheme).append("://").append(host.toLowerCase(Locale.ROOT));
    int port = uri.getPort();
    if (port != -1 && port != defaultPort(scheme)) {
      normalized.append(':').append(port);
    }
    String path = uri.getPath();
    if (!isNullOrEmpty(path)) {
      int end = path.length();
      while (end > 0 && path.charAt(end - 1) == '/') {
        end--;
      }
      normalized.append(path, 0, end);
    }
    return Optional.of(normalized.toString());
  }

  private static int defaultPort(String scheme) {
    switch (scheme) {
      case "http":
        return 80;
      case "https":
        return 443;
      default:
        return -1;
    }
  }

  /**
   * Tells whether the given value of {@value #URL_DESTINATION_CHECK} turns the destination check
   * on. An unset or empty variable leaves it on, as does a value that is not recognised: a
   * deployment has to explicitly ask for the check to be turned off, and a typo in that request
   * must not be what turns it off.
   */
  @VisibleForTesting
  static boolean isCheckEnabledBy(String value) {
    if (isNullOrEmpty(value)) {
      return true;
    }
    switch (value.trim().toLowerCase(Locale.ROOT)) {
      case "true":
      case "1":
      case "yes":
      case "on":
        return true;
      case "false":
      case "0":
      case "no":
      case "off":
        return false;
      default:
        return true;
    }
  }

  /**
   * Forces the resolved value of {@value #URL_DESTINATION_CHECK}, or restores it with {@code null}
   * so that the environment is read again. Only meant for tests, which cannot set an environment
   * variable, of the checks in other modules that this switch also turns off.
   */
  @VisibleForTesting
  public static void setCheckEnabled(Boolean enabled) {
    checkEnabled = enabled;
  }

  /**
   * Throws if the given URL may not be requested by the server, either because of its scheme or
   * because its host resolves to an address the server may not be pointed at. Does nothing when the
   * check is {@link #isCheckEnabled() turned off} or when the URL is one of the {@value
   * #ALLOWED_SOURCES_URLS} sources.
   *
   * @param url the URL about to be requested
   * @throws IOException if the URL is malformed or its target is not allowed
   */
  public static void validate(String url) throws IOException {
    if (!isCheckEnabled() || isAllowedSource(url)) {
      return;
    }

    // the scheme is read off the raw string: an opaque URL such as jar:file:/x!/y is rejected here
    // rather than reported as a parsing failure
    int schemeEnd = url == null ? -1 : url.indexOf(':');
    String scheme = schemeEnd > 0 ? url.substring(0, schemeEnd) : null;
    if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
      throw new IOException(
          "Only http and https URLs are allowed, got: " + scheme + " in URL " + url);
    }

    final URI uri;
    try {
      uri = new URI(url);
    } catch (URISyntaxException e) {
      throw new IOException("Invalid URL " + url, e);
    }

    String host = uri.getHost();
    if (isNullOrEmpty(host)) {
      throw new IOException("URL host is missing in " + url);
    }

    final InetAddress[] addresses;
    try {
      // all records are checked, so that a host publishing both a public and an internal address
      // cannot pass the check and then be connected to on the internal one
      addresses = InetAddress.getAllByName(host);
    } catch (UnknownHostException e) {
      throw new IOException("Unable to resolve URL host " + host + " in " + url, e);
    }

    for (InetAddress address : addresses) {
      if (!isAllowedAddress(address)) {
        throw new IOException("URL host is not allowed: " + host);
      }
    }
  }

  /**
   * Same check as {@link #validate(String)}, in a form usable where a URL is probed on a best
   * effort basis and a disallowed target simply means "not a match".
   *
   * @param url the URL about to be requested
   * @return true if the server may request the URL
   */
  public static boolean isAllowed(String url) {
    try {
      validate(url);
      return true;
    } catch (IOException e) {
      return false;
    }
  }

  /**
   * Tells whether the server may be pointed at an address, that is whether it falls outside the
   * ranges reserved for the host itself, for a single link, or for protocol machinery.
   *
   * <p>Addresses on private networks are <em>not</em> excluded: the IPv4 ranges of RFC 1918 ({@code
   * 10/8}, {@code 172.16/12}, {@code 192.168/16}) and the deprecated IPv6 site-local {@code
   * fec0::/10} are accepted, so that a deployment reaches an SCM server published only on an
   * internal address. A URL supplied by a user therefore reaches hosts on the cluster network, and
   * the destination check does not stand in the way of that.
   */
  private static boolean isAllowedAddress(InetAddress address) {
    if (address.isAnyLocalAddress()
        || address.isLoopbackAddress()
        || address.isLinkLocalAddress()
        || address.isMulticastAddress()) {
      return false;
    }

    byte[] bytes = address.getAddress();
    if (bytes.length == 4) {
      int first = bytes[0] & 0xFF;
      int second = bytes[1] & 0xFF;
      int third = bytes[2] & 0xFF;
      // 0.0.0.0/8 "this network" (RFC 791), of which isAnyLocalAddress only covers 0.0.0.0 itself
      if (first == 0) {
        return false;
      }
      // 100.64.0.0/10 shared address space (RFC 6598), used by several CNI plugins
      if (first == 100 && second >= 64 && second <= 127) {
        return false;
      }
      // 192.0.0.0/24 IETF protocol assignments (RFC 6890)
      // and 192.0.2.0/24 TEST-NET-1 (RFC 5737)
      if (first == 192 && second == 0 && (third == 0 || third == 2)) {
        return false;
      }
      // 198.18.0.0/15 benchmarking (RFC 2544)
      if (first == 198 && (second == 18 || second == 19)) {
        return false;
      }
      // 198.51.100.0/24 TEST-NET-2 (RFC 5737)
      if (first == 198 && second == 51 && third == 100) {
        return false;
      }
      // 203.0.113.0/24 TEST-NET-3 (RFC 5737)
      if (first == 203 && second == 0 && third == 113) {
        return false;
      }
      // 240.0.0.0/4 reserved, including the 255.255.255.255 broadcast address
      if (first >= 240) {
        return false;
      }
    } else if (bytes.length == 16) {
      // fc00::/7 unique local addresses (RFC 4193), which isSiteLocalAddress does not cover
      if ((bytes[0] & 0xFE) == 0xFC) {
        return false;
      }
    }
    return true;
  }
}
