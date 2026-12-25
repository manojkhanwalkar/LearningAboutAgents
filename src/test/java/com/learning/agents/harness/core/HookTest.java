package com.learning.agents.harness.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.learning.agents.harness.core.Hook.Allow;
import com.learning.agents.harness.core.Hook.Block;
import com.learning.agents.harness.core.Hook.Point;
import com.learning.agents.harness.core.Hook.Policy;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HookTest {

  private static final Duration OK = Duration.ofMillis(100);

  @Test
  void hookNeedsGoodNameAndTimeoutInRange() {
    Hook.Handler allow = e -> new Allow();
    assertThrows(
        IllegalArgumentException.class,
        () -> new Hook("Bad Name", Point.STOP, Policy.FAIL_OPEN, OK, allow));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Hook("ok", Point.STOP, Policy.FAIL_OPEN, Duration.ZERO, allow));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Hook("ok", Point.STOP, Policy.FAIL_OPEN, Duration.ofMillis(-1), allow));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Hook("ok", Point.STOP, Policy.FAIL_OPEN, null, allow));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new Hook(
                "ok",
                Point.STOP,
                Policy.FAIL_OPEN,
                HookedLoop.MAX_HOOK_TIMEOUT.plusMillis(1),
                allow));
    assertEquals(
        "ok",
        new Hook("ok", Point.STOP, Policy.FAIL_OPEN, HookedLoop.MAX_HOOK_TIMEOUT, allow).name());
  }

  @Test
  void blockNeedsConditionId() {
    assertThrows(IllegalArgumentException.class, () -> new Block("Not An Id", "x"));
    assertThrows(IllegalArgumentException.class, () -> new Block(null, "x"));
    assertEquals("tests-not-run", new Block("tests-not-run", "x").condition());
  }

  @Test
  void typedFactoriesPickThePointAndPassTheEvent() throws Exception {
    var before = Hook.beforeTool("b", Policy.FAIL_OPEN, OK, e -> new Hook.Deny(e.tool()));
    var after = Hook.afterTool("a", Policy.FAIL_OPEN, OK, e -> new Hook.AddContext(e.result()));
    var stop = Hook.stop("s", Policy.FAIL_OPEN, OK, e -> new Block("c", e.answer()));

    assertEquals(Point.BEFORE_TOOL, before.point());
    assertEquals(Point.AFTER_TOOL, after.point());
    assertEquals(Point.STOP, stop.point());
    assertInstanceOf(Hook.Deny.class, before.handler().handle(new Hook.BeforeTool("t", Map.of())));
    assertInstanceOf(
        Hook.AddContext.class,
        after.handler().handle(new Hook.AfterTool("t", Map.of(), "r", false)));
    assertEquals("c", ((Block) stop.handler().handle(new Hook.Stop("x"))).condition());
  }
}
