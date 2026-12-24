package com.learning.agents.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.learning.agents.harness.FaultyTool.Fault;
import com.learning.agents.harness.core.Tool;
import com.learning.agents.harness.core.ToolTimeoutException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class FaultyToolTest {

  private final AtomicInteger realRuns = new AtomicInteger();

  private Tool real() {
    return new Tool(
        "t",
        "d",
        List.of(),
        Tool.Tier.WRITE,
        args -> {
          realRuns.incrementAndGet();
          return "real";
        },
        true);
  }

  @Test
  void theScheduleIsFollowedInOrderThenTheRealToolRuns() throws Exception {
    var faulty = new FaultyTool(real(), List.of(Fault.FAIL, Fault.TIMEOUT, Fault.OK));
    var handler = faulty.tool().handler();

    assertThrows(IllegalStateException.class, () -> handler.run(Map.of()));
    assertThrows(ToolTimeoutException.class, () -> handler.run(Map.of()));
    assertEquals("real", handler.run(Map.of()));
    assertEquals("real", handler.run(Map.of()));
    assertEquals(4, faulty.calls());
    assertEquals(2, realRuns.get());
  }

  @Test
  void failureDoesNotRunTheRealToolAndTheMessageNamesTheCall() {
    var faulty = new FaultyTool(real(), List.of(Fault.FAIL));

    var e = assertThrows(IllegalStateException.class, () -> faulty.tool().handler().run(Map.of()));
    assertEquals("injected failure 1", e.getMessage());
    assertEquals(0, realRuns.get());
  }

  @Test
  void theWrapperKeepsTheToolsShapeAndFlags() {
    var inner = real();
    var tool = new FaultyTool(inner, List.of()).tool();

    assertEquals(inner.name(), tool.name());
    assertEquals(inner.tier(), tool.tier());
    assertTrue(tool.idempotent());
    assertEquals(inner.signature(), tool.signature());
  }

  @Test
  void twoWrappersKeepSeparateCounts() throws Exception {
    var a = new FaultyTool(real(), List.of(Fault.FAIL));
    var b = new FaultyTool(real(), List.of(Fault.FAIL));

    assertThrows(IllegalStateException.class, () -> a.tool().handler().run(Map.of()));
    assertThrows(IllegalStateException.class, () -> b.tool().handler().run(Map.of()));
    assertEquals(1, a.calls());
  }
}
