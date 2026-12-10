package org.ebean.monitor.web;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RangeOptionsTest {

  @Test
  void defaultsToFourHoursWhenRangeIsNotSpecified() {
    var range = RangeOptions.resolve(null);

    assertThat(range.key()).isEqualTo("4h");
    assertThat(range.minutes()).isEqualTo(240);
  }

  @Test
  void preservesExplicitRangeSelection() {
    assertThat(RangeOptions.resolve("30m").minutes()).isEqualTo(30);
  }

  @Test
  void resolvesLongerRanges() {
    assertThat(RangeOptions.resolve("14d"))
      .isEqualTo(new RangeOptions.RangeOption("14d", "14d", 14 * 24 * 60));
    assertThat(RangeOptions.resolve("21d"))
      .isEqualTo(new RangeOptions.RangeOption("21d", "21d", 21 * 24 * 60));
    assertThat(RangeOptions.resolve("30d"))
      .isEqualTo(new RangeOptions.RangeOption("30d", "30d", 30 * 24 * 60));
    assertThat(RangeOptions.resolve("60d"))
      .isEqualTo(new RangeOptions.RangeOption("60d", "60d", 60 * 24 * 60));
    assertThat(RangeOptions.resolve("90d"))
      .isEqualTo(new RangeOptions.RangeOption("90d", "90d", 90 * 24 * 60));
  }
}
