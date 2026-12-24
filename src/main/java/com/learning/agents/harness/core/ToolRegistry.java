package com.learning.agents.harness.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The tools a run may call, by name, in the order they were added. Built once and then only read,
 * so one registry can be shared by runs on several threads.
 */
public final class ToolRegistry {

  /** The most tools a registry holds, so the prompt's tool list stays bounded. */
  public static final int MAX_TOOLS = 32;

  private final Map<String, Tool> tools;

  private ToolRegistry(Map<String, Tool> tools) {
    this.tools = tools;
  }

  /**
   * Builds a registry.
   *
   * @throws IllegalArgumentException on a duplicate name or more than {@value #MAX_TOOLS} tools
   */
  public static ToolRegistry of(List<Tool> tools) {
    if (tools.size() > MAX_TOOLS) {
      throw new IllegalArgumentException("more than " + MAX_TOOLS + " tools");
    }
    var map = new LinkedHashMap<String, Tool>();
    for (Tool tool : tools) {
      if (map.putIfAbsent(tool.name(), tool) != null) {
        throw new IllegalArgumentException("duplicate tool " + tool.name());
      }
    }
    return new ToolRegistry(java.util.Collections.unmodifiableMap(map));
  }

  /** Returns the tool with this exact name, if any. */
  public Optional<Tool> find(String name) {
    return Optional.ofNullable(tools.get(name));
  }

  /** Returns the tool names in registration order. */
  public List<String> names() {
    return new ArrayList<>(tools.keySet());
  }

  /** Returns each tool's one-line signature, in registration order. */
  public List<String> signatures() {
    return tools.values().stream().map(Tool::signature).toList();
  }
}
