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

import static java.util.Arrays.asList;
import static java.util.Collections.singletonList;
import static org.eclipse.che.commons.lang.UrlTargetValidator.ALLOWED_SOURCES_URLS;
import static org.eclipse.che.commons.lang.UrlTargetValidator.URL_DESTINATION_CHECK;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.List;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

/** Tests of {@link UrlTargetValidator}. */
public class UrlTargetValidatorTest {

  @AfterMethod
  public void restoreCheck() throws Exception {
    UrlTargetValidator.setCheckEnabled(null);
    setAllowedSourcesUrls(null);
  }

  /**
   * Forces the resolved value of {@value UrlTargetValidator#ALLOWED_SOURCES_URLS}, or restores it
   * with {@code null} so that the environment is read again. The field is written directly rather
   * than through a setter, so that the class carries nothing that only the tests need; the tests
   * cannot set an environment variable.
   */
  private static void setAllowedSourcesUrls(List<String> urls) throws Exception {
    Field field = UrlTargetValidator.class.getDeclaredField("allowedSourcesUrls");
    field.setAccessible(true);
    field.set(null, urls == null ? null : Collections.unmodifiableList(urls));
  }

  @DataProvider
  public Object[][] disallowedUrls() {
    return new Object[][] {
      // schemes that are not a web request at all
      {"file:///etc/passwd"},
      {"ftp://example.com/file"},
      {"jar:file:///tmp/evil.jar!/payload"},
      {"gopher://example.com/"},
      {"no-scheme-at-all"},
      // the host itself
      {"http://127.0.0.1/"},
      {"http://[::1]/"},
      {"http://0/"},
      {"http://[::ffff:127.0.0.1]/"},
      // cloud metadata, reachable on the link-local range
      {"http://169.254.169.254/latest/meta-data/"},
      {"http://[fe80::1]/"},
      {"http://[0:0:0:0:0:ffff:a9fe:a9fe]/"},
      // IPv6 unique local addresses, which the site-local check never covered
      {"http://[fc00::1]/"},
      {"http://[fd12:3456:789a::1]/"},
      // ranges that are neither the public internet nor a private network
      {"http://100.64.1.1/"},
      {"http://192.0.0.1/"},
      {"http://198.18.0.1/"},
      {"http://240.0.0.1/"},
      {"http://255.255.255.255/"},
      // the whole 0.0.0.0/8 block, not just the 0.0.0.0 that isAnyLocalAddress matches
      {"http://0.0.0.0/"},
      {"http://0.1.2.3/"},
      {"http://0.255.255.255/"},
      // the documentation ranges of RFC 5737, which are not routable on the public internet
      {"http://192.0.2.1/"},
      {"http://198.51.100.1/"},
      {"http://203.0.113.1/"},
      // no host to check
      {"http:///path"},
    };
  }

  @Test(dataProvider = "disallowedUrls")
  public void shouldRejectUrl(String url) {
    assertFalse(UrlTargetValidator.isAllowed(url), url + " should not be reachable");
  }

  @DataProvider
  public Object[][] allowedUrls() {
    return new Object[][] {
      {"https://93.184.216.34/devfile.yaml"},
      {"http://8.8.8.8/"},
      {"https://[2001:4860:4860::8888]/"},
      // neighbours of the reserved /24 blocks, which stay routable
      {"http://192.0.1.1/"},
      {"http://192.0.3.1/"},
      {"http://198.51.101.1/"},
      {"http://203.0.114.1/"},
      // the IPv4 private ranges of RFC 1918, reachable so that an SCM server published only on an
      // internal address can be used. This is what lets a user supplied URL address the cluster
      // network, the Kubernetes API and neighbouring pods included.
      {"http://10.0.0.1/"},
      {"http://172.16.0.1/"},
      {"http://192.168.1.1/"},
    };
  }

  @Test(dataProvider = "allowedUrls")
  public void shouldAllowUrl(String url) {
    assertTrue(UrlTargetValidator.isAllowed(url), url + " should be reachable");
  }

  @Test(dataProvider = "disallowedUrls")
  public void shouldAllowAnyUrlWhenCheckIsTurnedOff(String url) throws Exception {
    UrlTargetValidator.setCheckEnabled(false);

    UrlTargetValidator.validate(url);
    assertTrue(UrlTargetValidator.isAllowed(url), url + " should be reachable with the check off");
  }

  @DataProvider
  public Object[][] envValues() {
    return new Object[][] {
      {"true", true},
      {"TRUE", true},
      {" yes ", true},
      {"1", true},
      {"on", true},
      {"false", false},
      {"FALSE", false},
      {" no ", false},
      {"0", false},
      {"off", false},
      // an unset, empty or unrecognised value leaves the check on
      {"maybe", true},
      {"disabled", true},
      {"", true},
      {null, true},
    };
  }

  @Test(dataProvider = "envValues")
  public void shouldReadTheCheckEnvValue(String value, boolean expected) {
    assertEquals(
        UrlTargetValidator.isCheckEnabledBy(value),
        expected,
        "for " + URL_DESTINATION_CHECK + "=" + value);
  }

  /**
   * The variable is not set in the environment the tests run in, so resolving it from there is the
   * unset case, and it has to leave the check on.
   */
  @Test
  public void shouldKeepCheckingWhenTheEnvVariableIsNotSet() {
    assertNull(
        System.getenv(URL_DESTINATION_CHECK),
        URL_DESTINATION_CHECK + " must not be set for this test to mean anything");
    UrlTargetValidator.setCheckEnabled(null);

    assertTrue(UrlTargetValidator.isCheckEnabled());
    assertFalse(UrlTargetValidator.isAllowed("http://169.254.169.254/latest/meta-data/"));
  }

  @Test
  public void shouldKeepCheckingWhenTurningOffIsNotRequested() {
    UrlTargetValidator.setCheckEnabled(true);

    assertFalse(UrlTargetValidator.isAllowed("http://169.254.169.254/latest/meta-data/"));
  }

  @DataProvider
  public Object[][] allowedSourcesValues() {
    return new Object[][] {
      {null, Collections.emptyList()},
      {"", Collections.emptyList()},
      {"   ", Collections.emptyList()},
      {",, ,", Collections.emptyList()},
      {"https://scm.internal", singletonList("https://scm.internal")},
      {
        " https://scm.internal , http://10.0.0.1:8080/raw ,",
        asList("https://scm.internal", "http://10.0.0.1:8080/raw")
      },
    };
  }

  @Test(dataProvider = "allowedSourcesValues")
  public void shouldParseTheAllowedSourcesEnvValue(String value, List<String> expected) {
    assertEquals(
        UrlTargetValidator.parseAllowedSourcesUrls(value),
        expected,
        "for " + ALLOWED_SOURCES_URLS + "=" + value);
  }

  @DataProvider
  public Object[][] urlsCoveredByAllowedSources() {
    return new Object[][] {
      // the host itself, however it is written
      {"https://scm.internal", "https://scm.internal"},
      {"https://scm.internal", "https://scm.internal/"},
      {"https://scm.internal", "https://SCM.Internal/"},
      {"https://SCM.Internal", "https://scm.internal/"},
      {"https://scm.internal/", "https://scm.internal"},
      {"http://169.254.169.254:80/", "http://169.254.169.254"},
      // anything on that host
      {"https://scm.internal", "https://scm.internal/group/repo/devfile.yaml"},
      {"https://scm.internal", "https://scm.internal/raw?ref=main#L1"},
      // the port of the entry and of the URL are both left out
      {"https://scm.internal", "https://scm.internal:443/"},
      {"https://scm.internal", "https://scm.internal:8443/repo"},
      {"https://scm.internal:8443", "https://scm.internal/repo"},
      {"scm.internal:8443", "https://scm.internal/repo"},
      // so is the path of the entry
      {"https://scm.internal/group", "https://scm.internal/other/repo"},
      {"https://scm.internal/group/", "https://scm.internal"},
      // and so is the scheme
      {"https://scm.internal", "http://scm.internal/repo"},
      {"scm.internal", "https://scm.internal/group/repo"},
      {"scm.internal", "http://scm.internal/group/repo"},
      {"scm.internal/group", "http://scm.internal/group/repo"},
    };
  }

  @Test(dataProvider = "urlsCoveredByAllowedSources")
  public void shouldAllowAnAllowedSourceWhateverItResolvesTo(String entry, String url)
      throws Exception {
    setAllowedSourcesUrls(singletonList(entry));

    assertTrue(UrlTargetValidator.isAllowedSource(url), url + " should be covered by " + entry);
    UrlTargetValidator.validate(url);
    assertTrue(UrlTargetValidator.isAllowed(url), url + " should be reachable");
  }

  @DataProvider
  public Object[][] urlsNotCoveredByAllowedSources() {
    return new Object[][] {
      // a host that merely starts or ends with the entry is another host
      {"https://scm.internal", "https://scm.internal.example.com/repo"},
      {"https://scm.internal", "https://evil-scm.internal/repo"},
      // a subdomain of the entry is another host too
      {"scm.internal", "https://git.scm.internal/repo"},
      {"git.scm.internal", "https://scm.internal/repo"},
      // the credentials and the path of the URL are not read as its host
      {"scm.internal", "https://scm.internal@evil.example.com/repo"},
      {"scm.internal", "https://evil.example.com/scm.internal"},
      // only an entry may be written as a bare host: a URL under check that carries no scheme is
      // not given one, so that it cannot be matched on a host it does not name
      {"169.254.169.254", "169.254.169.254/latest/meta-data/"},
      {"scm.internal", "mailto:someone@scm.internal"},
      // a URL that is not an absolute URL with a host matches nothing
      {"scm.internal", "file:///etc/passwd"},
      {"scm.internal", "/group/repo"},
      {"scm.internal", null},
    };
  }

  @Test(dataProvider = "urlsNotCoveredByAllowedSources")
  public void shouldRejectAUrlOutsideTheAllowedSources(String entry, String url) throws Exception {
    setAllowedSourcesUrls(singletonList(entry));

    assertFalse(
        UrlTargetValidator.isAllowedSource(url), url + " should not be covered by " + entry);
    assertFalse(UrlTargetValidator.isAllowed(url), url + " should not be reachable");
  }

  @Test(dataProvider = "disallowedUrls")
  public void shouldKeepCheckingWhenNoSourceIsNamed(String url) throws Exception {
    setAllowedSourcesUrls(Collections.emptyList());

    assertFalse(UrlTargetValidator.isAllowedSource(url), url + " should not be an allowed source");
    assertFalse(UrlTargetValidator.isAllowed(url), url + " should not be reachable");
  }

  /**
   * While no source is named, the address checks are what decides, so the URLs they accept stay
   * reachable.
   */
  @Test(dataProvider = "allowedUrls")
  public void shouldStillAllowACheckedUrlWhenNoSourceIsNamed(String url) throws Exception {
    setAllowedSourcesUrls(Collections.emptyList());

    assertFalse(UrlTargetValidator.isAllowedSource(url), url + " should not be an allowed source");
    assertTrue(UrlTargetValidator.isAllowed(url), url + " should be reachable");
  }

  /**
   * Naming a source turns the list into the only way through: a URL it does not cover is refused
   * even when the address checks would have let it pass.
   */
  @Test
  public void shouldRejectTheOtherUrlsOnceASourceIsNamed() throws Exception {
    setAllowedSourcesUrls(singletonList("http://169.254.169.254"));

    assertTrue(UrlTargetValidator.isAllowed("http://169.254.169.254/latest/meta-data/"));
    assertFalse(UrlTargetValidator.isAllowed("http://169.254.169.253/latest/meta-data/"));
    assertFalse(UrlTargetValidator.isAllowed("http://127.0.0.1/"));
    // a public host the address checks accept, left out of the list and therefore refused
    assertFalse(UrlTargetValidator.isAllowed("https://93.184.216.34/devfile.yaml"));
    assertFalse(UrlTargetValidator.isAllowed("http://8.8.8.8/"));
  }

  /** Turning the check off is still what lifts it, whatever sources are named. */
  @Test
  public void shouldAllowAUrlOutsideTheAllowedSourcesWhenTheCheckIsTurnedOff() throws Exception {
    setAllowedSourcesUrls(singletonList("https://scm.internal"));
    UrlTargetValidator.setCheckEnabled(false);

    UrlTargetValidator.validate("https://other.example.com/repo");
    assertTrue(UrlTargetValidator.isAllowed("https://other.example.com/repo"));
  }

  /**
   * The variable is not set in the environment the tests run in, so resolving it from there is the
   * unset case, and it has to leave every URL checked.
   */
  @Test
  public void shouldAllowNoSourceWhenTheEnvVariableIsNotSet() throws Exception {
    assertNull(
        System.getenv(ALLOWED_SOURCES_URLS),
        ALLOWED_SOURCES_URLS + " must not be set for this test to mean anything");
    setAllowedSourcesUrls(null);

    assertFalse(UrlTargetValidator.isAllowedSource("http://169.254.169.254/latest/meta-data/"));
    assertFalse(UrlTargetValidator.isAllowed("http://169.254.169.254/latest/meta-data/"));
  }
}
