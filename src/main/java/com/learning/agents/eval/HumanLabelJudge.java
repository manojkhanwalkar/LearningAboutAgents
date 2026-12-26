package com.learning.agents.eval;

import com.learning.agents.eval.LabDataset.LabCase;
import com.learning.agents.eval.LabDataset.Labels;
import java.util.Locale;

/**
 * A "judge" that looks up a person's label in the dataset, so a human can be swapped in wherever a
 * {@link Judge} is expected (and the two annotators can be compared like any other judge). The
 * output is matched to a version by its exact text; an output that is not one of the case's three
 * is invalid.
 */
public final class HumanLabelJudge implements Judge {

  /** Whose label to return. */
  public enum Annotator {
    /** The first annotator. */
    ANNOTATOR1,
    /** The second annotator. */
    ANNOTATOR2,
    /** The adjudicated label. */
    ADJUDICATED
  }

  private final Annotator annotator;

  /** Creates a judge that returns the label of {@code annotator}. */
  public HumanLabelJudge(Annotator annotator) {
    this.annotator = annotator;
  }

  @Override
  public String name() {
    return "human " + annotator.name().toLowerCase(Locale.ROOT);
  }

  @Override
  public Verdict judge(LabCase c, String output) {
    for (String version : LabDataset.VERSIONS) {
      if (c.output(version).equals(output)) {
        Labels labels = c.labels(version);
        int score =
            switch (annotator) {
              case ANNOTATOR1 -> labels.annotator1();
              case ANNOTATOR2 -> labels.annotator2();
              case ADJUDICATED -> labels.adjudicated();
            };
        return Verdict.of(score, "label of " + name(), Verdict.Confidence.UNKNOWN);
      }
    }
    return Verdict.invalid("output is not one of the case's outputs");
  }
}
