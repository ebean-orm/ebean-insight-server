package org.ebean.monitor.usage;

import io.avaje.config.Config;
import io.avaje.jex.http.Context;
import io.avaje.jex.http.HttpFilter;
import io.avaje.oauth2.core.data.AccessToken;

final class UserUsageFilter implements HttpFilter {

  private final UserUsageService usage;
  private final Identity identity;

  UserUsageFilter(UserUsageService usage) {
    this(usage, Identity.from(Config.get("insight.userUsage.identity", "principal")));
  }

  UserUsageFilter(UserUsageService usage, Identity identity) {
    this.usage = usage;
    this.identity = identity;
  }

  @Override
  public void filter(Context context, FilterChain chain) {
    String path = context.path();
    if (!UserUsageService.isTrackedPath(path)) {
      chain.proceed();
      return;
    }
    long started = System.nanoTime();
    try {
      chain.proceed();
    } finally {
      String user = resolveUser(context);
      if (user != null) {
        usage.record(user, context.method(), path, System.nanoTime() - started);
      }
    }
  }

  String resolveUser(Context context) {
    String principal = context.attribute(UserUsageService.PRINCIPAL_ATTRIBUTE);
    if (identity == Identity.EMAIL) {
      AccessToken token = context.attribute(UserUsageService.ACCESS_TOKEN_ATTRIBUTE);
      if (token != null && token.email() != null && !token.email().isBlank()) {
        return token.email();
      }
    }
    return principal;
  }

  enum Identity {
    PRINCIPAL,
    EMAIL;

    static Identity from(String value) {
      return switch (value) {
        case "principal" -> PRINCIPAL;
        case "email" -> EMAIL;
        default -> throw new IllegalArgumentException(
          "insight.userUsage.identity must be 'principal' or 'email', but was: " + value);
      };
    }
  }
}
