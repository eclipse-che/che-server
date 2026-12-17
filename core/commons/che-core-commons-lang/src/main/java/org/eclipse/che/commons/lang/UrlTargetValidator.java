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
 * <p>Instead of turning the check off altogether, a deployment can name the hosts it may be pointed
 * at in the {@value #ALLOWED_SOURCES_URLS} environment variable. While that list is set it is the
 * only thing that decides: a URL on one of those hosts is accepted whatever it resolves to, and a
 * URL on any other host is rejected without its address being looked at. The address checks
 * described above apply while the list is empty. See {@link #isAllowedSource(String)}.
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
   * Name of the environment variable holding the sources the server may be pointed at, a comma
   * separated list of hosts. While it names at least one host, a URL on one of those hosts is the
   * only kind of URL accepted, and every other URL is rejected; while it is unset or empty, a URL
   * is judged by the address its host resolves to instead.
   *
   * <p>Only the host is compared: an entry may be written as a bare host, {@code gitlab.internal},
   * or as a URL, {@code https://gitlab.internal:8443/group}, and either way it covers that host on
   * any scheme, port and path.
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
   * whether its host is one of the hosts named there.
   *
   * <p>Only the host is compared, lowercased on both sides; the scheme, the port and the path are
   * left out, so that the way an entry happens to be written does not decide whether it matches.
   * The host has to be the same host: an entry of {@code example.com} does not cover {@code
   * git.example.com}, and the check is what stands between a user supplied URL and the cluster
   * network, so a subdomain it was not meant to name must not slip through it.
   *
   * <p>An empty list covers nothing, so this is false for every URL; it does not mean the URL is
   * refused, as {@link #validate(String)} falls back to the address checks while no source is
   * named.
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
    Optional<String> target = urlHost(url);
    if (target.isEmpty()) {
      return false;
    }
    for (String entry : allowed) {
      if (entryHost(entry).filter(target.get()::equals).isPresent()) {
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
            "{} names the only sources the server may be pointed at, every other URL is"
                + " rejected: {}",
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
   * Reads the host out of the URL under check, empty unless it is written as an absolute URL with a
   * host. A value carrying no scheme is <em>not</em> read as a bare host the way an {@value
   * #ALLOWED_SOURCES_URLS} entry is: reading one would invent a host for a value that does not name
   * one, and {@code 169.254.169.254/latest} would then be matched against the entries as if the
   * user had written a URL, exempting it from a check it was never compared under.
   */
  private static Optional<String> urlHost(String url) {
    String trimmed = url.trim();
    return trimmed.contains("://") ? parseHost(trimmed) : Optional.empty();
  }

  /**
   * Reads the host out of an {@value #ALLOWED_SOURCES_URLS} entry, which may be written as a bare
   * host rather than as a URL. Such an entry is read under a scheme it does not carry, as without
   * one {@code gitlab.internal:8443} would be parsed as a scheme and {@code gitlab.internal} as a
   * path.
   */
  private static Optional<String> entryHost(String entry) {
    String trimmed = entry.trim();
    return parseHost(trimmed.contains("://") ? trimmed : "https://" + trimmed);
  }

  /** Reads the host out of an absolute URL, lowercased, empty if it has none. */
  private static Optional<String> parseHost(String url) {
    final URI uri;
    try {
      uri = new URI(url);
    } catch (URISyntaxException e) {
      return Optional.empty();
    }
    String host = uri.getHost();
    return isNullOrEmpty(host) ? Optional.empty() : Optional.of(host.toLowerCase(Locale.ROOT));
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
   * Throws if the given URL may not be requested by the server. Does nothing when the check is
   * {@link #isCheckEnabled() turned off}.
   *
   * <p>What makes a URL allowed depends on whether {@value #ALLOWED_SOURCES_URLS} names any source.
   * While it does, that list decides on its own: a URL on one of those hosts is accepted whatever
   * it resolves to, and every other URL is refused here, without its host being resolved. While no
   * source is named, the URL is judged by its scheme and by the address its host resolves to.
   *
   * @param url the URL about to be requested
   * @throws IOException if the URL is malformed or its target is not allowed
   */
  public static void validate(String url) throws IOException {
    if (!isCheckEnabled()) {
      return;
    }

    if (!allowedSourcesUrls().isEmpty()) {
      // the deployment has named the sources it has to reach, so they are the only ones it reaches:
      // a URL anywhere else is refused whatever it resolves to, rather than merely being checked
      if (!isAllowedSource(url)) {
        throw new IOException(
            "URL is not one of the sources named in " + ALLOWED_SOURCES_URLS + ": " + url);
      }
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
