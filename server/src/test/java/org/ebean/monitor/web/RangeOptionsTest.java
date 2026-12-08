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
}
