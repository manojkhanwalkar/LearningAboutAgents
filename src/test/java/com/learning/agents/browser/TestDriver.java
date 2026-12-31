package com.learning.agents.browser;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/** A driver that wraps another and lets a test change what the agent sees or what fails. */
final class TestDriver implements BrowserDriver {
  final BrowserDriver inner;
  UnaryOperator<List<PageElement>> elementsHook = e -> e;
  Function<String, String> urlHook = u -> u;
  Function<Long, Optional<DownloadedFile>> downloadHook;
  Runnable onType = () -> {};
  Runnable onNavigate = () -> {};
  boolean ignoreNavigate;
  boolean throwOnType;
  boolean ignoreSelect;
  final List<String> selected = new ArrayList<>();
  final List<String> typed = new ArrayList<>();
  long generationBump;

  TestDriver(BrowserDriver inner) {
    this.inner = inner;
  }

  @Override
  public String url() {
    return urlHook.apply(inner.url());
  }

  @Override
  public String title() {
    return inner.title();
  }

  @Override
  public long generation() {
    return inner.generation() + generationBump;
  }

  @Override
  public List<PageElement> elements() {
    return elementsHook.apply(inner.elements());
  }

  @Override
  public void click(String id) {
    inner.click(id);
  }

  @Override
  public void type(String id, String text) {
    if (throwOnType) {
      throw new BrowserException("could not type " + text);
    }
    typed.add(text);
    inner.type(id, text);
  }

  @Override
  public void select(String id, String option) {
    selected.add(option);
    if (!ignoreSelect) {
      inner.select(id, option);
    }
  }

  @Override
  public void navigate(String url) {
    onNavigate.run();
    if (!ignoreNavigate) {
      inner.navigate(url);
    }
  }

  @Override
  public String text(String id) {
    return inner.text(id);
  }

  @Override
  public Optional<DownloadedFile> takeDownload(long maxBytes) {
    return downloadHook == null ? inner.takeDownload(maxBytes) : downloadHook.apply(maxBytes);
  }

  @Override
  public void close() {
    inner.close();
  }
}
