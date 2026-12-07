# Part 11 — Beyond text: images

[Guide home](README.md) · Previous: [Part 10, running agents in production](part10-production.md) · Next:
[Part 12, RAG in depth](part12-rag-in-depth.md)

Every other sample in this guide is text in, text out. A vision model also takes an image with the prompt, which
opens up screenshots, scanned forms and charts as input. The patterns don't change: the model's reply is still
untrusted output to parse, validate and check. What changes is how you check it, because a model can misread an
image as confidently as it misremembers a fact.

```mermaid
flowchart LR
    T["true values<br/>(the code knows them)"] --> D["draw a PNG chart"]
    D --> V(("vision model"))
    P["'read the values,<br/>reply as JSON'"] --> V
    V --> J["parse JSON,<br/>repair if invalid (as in 10)"]
    J --> C{"compare with<br/>the true values"}
    T --> C
    C --> R["error per value,<br/>mean error"]
```

The one idea to take away: **measure with data you control.** The sample draws its own image, so it knows the right
answer and can score every value the model reads. Without that, you can only say a reading *looks* plausible.

---

## 45. Vision — `chat.VisionAgent`

**The idea.** Every other sample is text in, text out. A *vision* model also takes images: a screenshot, a scanned
form, a chart. That opens up new tasks and a new way to be wrong, because the model can misread what it sees as
confidently as it misremembers a fact. So a vision sample should measure, not just ask. This one draws its own
chart, so it knows the true numbers and can score every value the model reads.

**How the sample does it.**
- `drawChart` draws a bar chart of four quarters of sales with `java.awt.image.BufferedImage` in headless mode,
  labels each bar with its value and quarter, and encodes it as PNG bytes. Generating the image keeps binary files
  out of the repository, and the code knows the truth: Q1 120, Q2 145, Q3 98, Q4 170.
- A model that takes text *and* an image can't be a `Function<String, String>`, so the sample defines a small
  `VisionLlm` interface: `String ask(String prompt, byte[] png)`. There is a placeholder, and an Ollama
  implementation that sends one LangChain4j `UserMessage` holding `TextContent` and `ImageContent` (base64,
  `image/png`). `main` picks one with `LLM_BACKEND`, through `LlmProvider.resolveBackend`.
- The model is asked for the four values as JSON, which is parsed strictly as in chapter 10: invalid JSON goes back
  with the error for a repair, up to `MAX_ATTEMPTS` (3), and a missing or non-numeric quarter is reported by name,
  not ignored.
- Each value is compared with the truth, and the error is printed per quarter and as a mean absolute error,
  formatted with `Locale.ROOT`. A second question, "which quarter grew most?", is checked against the answer
  computed from the true values. The reply is judged by the one quarter label it names, so `Q4.` or `**Q4**`
  count as Q4, and a reply that names none or several is reported as unclear rather than guessed at.
- The placeholder reads Q3 as 89 instead of 98, so the comparison has something to show.
- `OllamaConfig.visionModel()` reads `OLLAMA_VISION_MODEL` (default `gemma3`, which accepts images in its 4B and
  larger sizes; `llava` also works).

**The flow, step by step.**
1. `drawChart` draws four labelled bars (Q1 120, Q2 145, Q3 98, Q4 170) with `BufferedImage` in headless mode and
   encodes them as PNG bytes.
2. The prompt "Read the value of each bar. Reply with JSON only ..." and the PNG go to the vision model. With Ollama,
   they travel in one `UserMessage` holding `TextContent` and a base64 `ImageContent`.
3. The reply is parsed strictly: every quarter must be present and numeric. Invalid JSON goes back with the error for
   a repair, up to 3 attempts.
4. Each value is compared with the truth. The placeholder reads Q3 as 89, so the table shows `-9.0 <- misread` and a
   mean absolute error of 2.25.
5. A second question, "which quarter grew most?", is checked against the answer computed from the true values. It
   is still Q4, so this misread didn't change the derived answer, though another one could have.

**Going deeper.**
- *Reading a chart is two skills.* First the model has to find the text (OCR); then it has to connect each label to
  the right bar. Models are usually better at the first than the second, so labelled charts are read far more
  accurately than unlabelled ones. Remove the value labels and compare.
- *Measure with data you control.* Generated test images with known answers are the vision version of a golden
  dataset (chapter 29). Without the truth you can only say the model's answer *looks* plausible.
- *Errors propagate.* A small misread changes a derived answer only sometimes: with Q3 read as 89, Q4 still grows
  most. Check derived answers separately, because some misreads matter and others don't.
- *Images cost tokens.* A vision model turns an image into many tokens. Resize images to what the task needs.

**What to look for.**
- `Q3  98  89.0  -9.0  <- misread` and `Mean absolute error: 2.25`.
- `Largest growth: model says Q4, truth is Q4 (correct)`.

**Try this.**
- With `LLM_BACKEND=ollama` and a vision model, run it and compare its errors with the placeholder's.
- Remove the value labels from the bars in `drawChart` and run again: how much worse does a real model get?
- Change the values so the misread flips the growth answer.

**In production.**
- Build a set of images with known answers for each image task, and score models on it before you switch.
- Validate the extracted values with code (ranges, totals that must add up), and send uncertain cases to a person.
- Treat text inside images as untrusted input: an image can carry a prompt injection just like an email
  (chapter 35).

---

## Check yourself

- Why does the sample draw its own image instead of loading a chart from a file?
- A misread value changed nothing here, but could change the growth answer with other numbers. What does that tell
  you about checking derived answers separately?
- An image can contain text. How does that connect to [Part 8, safety](part8-safety.md)?

**Next:** [Part 12, RAG in depth](part12-rag-in-depth.md): the retrieval pipeline taken apart, stage by stage.
