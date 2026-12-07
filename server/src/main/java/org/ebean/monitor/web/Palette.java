package org.ebean.monitor.web;

import java.util.List;

/**
 * Fixed categorical color palette shared by every dashboard chart (Chart.js
 * and server-rendered) so a given series/hash renders the same color
 * wherever it appears - e.g. the same hash swatch color on the
 * {@code /ux/metric-detail} hash-breakdown table and its matching rows in
 * the recently-captured-plans table.
 */
final class Palette {

  static final String[] COLORS = {
    "#4e79a7", "#f28e2b", "#e15759", "#76b7b2",
    "#59a14f", "#edc949", "#af7aa1", "#9c755f",
    "#2f4b7c", "#00a6ca", "#7b2cbf", "#d45087",
    "#006d2c", "#8c8c00", "#ff9da7"
  };

  /** Neutral grey used for the synthetic "Other" series / unranked rows. */
  static final String OTHER_COLOR = "#b0b0b0";

  private static final List<String> HTTP_1XX = List.of("#607d8b", "#78909c", "#90a4ae", "#b0bec5");
  private static final List<String> HTTP_2XX = List.of(
    "#2e7d32", "#388e3c", "#43a047", "#4caf50", "#66bb6a", "#81c784", "#a5d6a7");
  private static final List<String> HTTP_3XX = List.of(
    "#1565c0", "#1976d2", "#1e88e5", "#42a5f5", "#64b5f6", "#90caf9", "#bbdefb");
  private static final List<String> HTTP_4XX = List.of(
    "#fdd835", "#f9a825", "#fbc02d", "#ffb300", "#ffa000", "#fb8c00", "#ef6c00");
  private static final List<String> HTTP_5XX = List.of(
    "#c62828", "#d32f2f", "#e53935", "#f44336", "#ef5350", "#e57373", "#ef9a9a");
  private static final List<String> HTTP_4XX_ROUTE_SHADES = List.of(
    "#fdd835", "#fff176", "#e6b800", "#ffca28", "#c49000", "#f0a500", "#9c7a00");
  private static final List<String> HTTP_5XX_ROUTE_SHADES = List.of(
    "#c62828", "#f44336", "#8e0000", "#ef5350", "#b71c1c", "#ff7961", "#d50000");

  private Palette() {
  }

  static String colorFor(int index) {
    return COLORS[index % COLORS.length];
  }

  static String httpErrorRouteColor(String group, int index) {
    if (group.length() < 3 || !Character.isDigit(group.charAt(0))
      || !Character.isDigit(group.charAt(1)) || !Character.isDigit(group.charAt(2))) {
      return OTHER_COLOR;
    }
    final List<String> shades = switch (group.charAt(0)) {
      case '4' -> HTTP_4XX_ROUTE_SHADES;
      case '5' -> HTTP_5XX_ROUTE_SHADES;
      default -> List.of();
    };
    return shades.isEmpty()
      ? OTHER_COLOR
      : shades.get(index % shades.size());
  }

  static String httpStatusColor(String status) {
    if ("Other".equals(status)) {
      return OTHER_COLOR;
    }
    if (status.length() == 3 && status.charAt(1) == 'x' && status.charAt(2) == 'x') {
      final List<String> colors = switch (status.charAt(0)) {
        case '1' -> HTTP_1XX;
        case '2' -> HTTP_2XX;
        case '3' -> HTTP_3XX;
        case '4' -> HTTP_4XX;
        case '5' -> HTTP_5XX;
        default -> List.of();
      };
      return colors.isEmpty() ? OTHER_COLOR : colors.get(0);
    }
    final String code = status.length() > 3 && status.charAt(3) == ' '
      ? status.substring(0, 3) : status;
    if (code.length() != 3 || !Character.isDigit(code.charAt(0))
      || !Character.isDigit(code.charAt(1)) || !Character.isDigit(code.charAt(2))) {
      return OTHER_COLOR;
    }
    final int statusCode = Integer.parseInt(code);
    final List<String> colors = switch (statusCode / 100) {
      case 1 -> HTTP_1XX;
      case 2 -> HTTP_2XX;
      case 3 -> HTTP_3XX;
      case 4 -> HTTP_4XX;
      case 5 -> HTTP_5XX;
      default -> List.of();
    };
    return colors.isEmpty() ? OTHER_COLOR : colors.get((statusCode % 100) % colors.size());
  }
}
