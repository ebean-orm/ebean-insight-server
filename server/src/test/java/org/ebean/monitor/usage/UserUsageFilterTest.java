package org.ebean.monitor.usage;

import io.avaje.jex.http.Context;
import io.avaje.oauth2.core.data.AccessToken;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UserUsageFilterTest {

  @Test
  void principalIdentityUsesPrincipalEvenWhenTokenHasEmail() {
    var filter = new UserUsageFilter(
      new UserUsageService(null, false, 60, 10), UserUsageFilter.Identity.PRINCIPAL);

    assertThat(filter.resolveUser(context("subject-1", accessToken("person@example.com"))))
      .isEqualTo("subject-1");
  }

  @Test
  void emailIdentityUsesAccessTokenEmail() {
    var filter = new UserUsageFilter(
      new UserUsageService(null, false, 60, 10), UserUsageFilter.Identity.EMAIL);

    assertThat(filter.resolveUser(context("subject-1", accessToken("person@example.com"))))
      .isEqualTo("person@example.com");
  }

  @Test
  void emailIdentityFallsBackToPrincipalWhenEmailIsMissingOrBlank() {
    var filter = new UserUsageFilter(
      new UserUsageService(null, false, 60, 10), UserUsageFilter.Identity.EMAIL);

    assertThat(filter.resolveUser(context("subject-1", accessToken(null))))
      .isEqualTo("subject-1");
    assertThat(filter.resolveUser(context("api-key", null)))
      .isEqualTo("api-key");
  }

  @Test
  void identityConfigRejectsUnsupportedValues() {
    assertThat(UserUsageFilter.Identity.from("email")).isEqualTo(UserUsageFilter.Identity.EMAIL);
    assertThat(UserUsageFilter.Identity.from("principal")).isEqualTo(UserUsageFilter.Identity.PRINCIPAL);
    assertThatThrownBy(() -> UserUsageFilter.Identity.from("upn"))
      .isInstanceOf(IllegalArgumentException.class)
      .hasMessageContaining("insight.userUsage.identity");
  }

  private static AccessToken accessToken(String email) {
    return new AccessToken("subject-1", "access", "insight/read", 0L,
      "issuer", 0L, 0L, 1, "jti-1", "client-1",
      email, null, null, 0L, List.of());
  }

  private static Context context(String principal, AccessToken token) {
    Map<String, Object> attributes = Map.of(
      UserUsageService.PRINCIPAL_ATTRIBUTE, principal);
    if (token != null) {
      attributes = Map.of(
        UserUsageService.PRINCIPAL_ATTRIBUTE, principal,
        UserUsageService.ACCESS_TOKEN_ATTRIBUTE, token);
    }
    Map<String, Object> contextAttributes = attributes;
    InvocationHandler handler = (proxy, method, args) -> switch (method.getName()) {
      case "attribute" -> contextAttributes.get(args[0]);
      case "toString" -> "FakeContext";
      case "hashCode" -> System.identityHashCode(proxy);
      case "equals" -> proxy == args[0];
      default -> throw new UnsupportedOperationException("Unexpected Context call: " + method.getName());
    };
    return (Context) Proxy.newProxyInstance(
      Context.class.getClassLoader(), new Class<?>[]{Context.class}, handler);
  }
}
