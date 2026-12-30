# AGENTS.md

Guidance for AI coding agents (Claude Code, Codex, Copilot, Cursor, etc.) working in this repository.

## Project overview

A learning sandbox for building LLM agents in Java with:

- **[LangChain4j](https://github.com/langchain4j/langchain4j)**: model abstraction, AI Services, tools, and chat memory.
- **[LangGraph4j](https://github.com/langgraph4j/langgraph4j)**: stateful, graph-based agent workflows (the Java port of LangGraph).
- **[Ollama](https://ollama.com)**: the only model provider. All models run locally, and no cloud API keys are used.

## Tech stack

| Item | Version |
|---|---|
| Java | 26 (`maven.compiler.release` in `pom.xml`) |
| Build | Maven, via the wrapper (`./mvnw`) |
| LangChain4j | managed by `langchain4j-bom` |
| LangGraph4j | managed by `langgraph4j-bom` |
| Tests | JUnit Jupiter |

Library versions are defined once as properties in `pom.xml`. Add LangChain4j and LangGraph4j modules **without** a `<version>`, because the BOMs manage them.

## Commands

```bash
./mvnw compile                         # compile
./mvnw test                            # unit tests (no Ollama needed)
./mvnw verify                          # tests + JaCoCo coverage + spotless:check + Checkstyle (google_checks)
./mvnw spotless:apply                  # format with google-java-format before committing
./mvnw -Peval verify                   # the CI eval gate (example 96); needs LLM_BACKEND=ollama for real-model tiers
./mvnw exec:java                       # run the default example (HelloOllama)
./mvnw exec:java -Dexec.mainClass=com.learning.agents.tools.ToolCallingAgent
./mvnw exec:java -Dexec.mainClass=com.learning.agents.graph.WriterReviewerGraph
./mvnw exec:java -Dexec.args="your prompt here"
```

## CI

Pull requests compile everything and run Spotless, Checkstyle and Error Prone, but run only the test classes that
reach a class they change: every test that mentions a changed class, directly or through the classes that mention it
(`.github/scripts/select_tests.py`, tested by `.github/scripts/test_select_tests.py`). Documentation-only changes run
no tests. A change to `pom.xml`, `.mvn`, the workflow, a shared resource (`corpus`, `skills`, logging config) or any
non-Java file outside the `harness` and `traces` resources runs the full suite. The 95% JaCoCo gate needs the whole
suite, so it runs on every push to `main`, not on a pull request: run `./mvnw verify` before you open a pull request
that adds or removes code, and read the coverage line in the run summary after a merge.

Dependabot minor and patch groups merge on their own once the required checks pass
(`.github/workflows/dependabot-automerge.yml`, which needs the repository setting "Allow auto-merge"); a group with a
major update gets the `needs-full-review` label and a full review.

## Ollama configuration

Read from environment variables in `com.learning.agents.OllamaConfig`:

| Variable | Default |
|---|---|
| `OLLAMA_BASE_URL` | `http://localhost:11434` |
| `OLLAMA_MODEL` | `llama3.1` |
| `LLM_BACKEND` | `placeholder`, read by `com.learning.agents.llm.LlmProvider`; `ollama` switches the agent-pattern samples to a real model |
| `OLLAMA_EMBEDDING_MODEL` | `nomic-embed-text`, used by `OllamaConfig.embeddingModel()` |
| `OLLAMA_VISION_MODEL` | `gemma3`, used by `OllamaConfig.visionModel()` (a model that accepts images) |
| `THINKING_MODEL` | `OLLAMA_MODEL`, used by `OllamaConfig.thinkingModel()` (a model with a native thinking mode, for `ThinkingBudget`) |

Two samples read their own variables: `CASCADE_SMALL_MODEL`, `CASCADE_LARGE_MODEL` and `CASCADE_FALLBACK_MODEL`
(`ops.ModelCascade`, default `OLLAMA_MODEL`; `eval.JudgeBiasProbe` reuses the small and large model as two model families) `AGENT_MEMORY_FILE` (`memory.LongTermMemoryAgent`) `AGENT_EPISODES_FILE` (`memory.EpisodicMemoryAgent`, default
`target/episodes.json`) `REDTEAM_FILE` (`ops.RedTeamHarness`, default `target/redteam-regressions.txt`) and `DISTILL_DIR`, `DISTILL_TEACHER_MODEL`, `DISTILL_STUDENT_MODEL` (`ops.DistillationDataset`, default `target/distill`, models default `OLLAMA_MODEL`), `REVIEW_QUEUE_FILE` (`human.ReviewQueue`, default `target/review-queue.json`) `ESCALATION_FILE` (`human.EscalationAgent`, default `target/escalations.json`), `AGENT_SESSIONS_DIR` (`service.AgentHttpService --serve`, default `target/sessions`), `PORTABILITY_MODELS` (`local.ModelPortability`, comma-separated model names, default `OLLAMA_MODEL`) and `AGENT_API_KEYS` (the names of the environment variables that hold its API keys); see `README.md`.

`tools.ToolCallingAgent` needs a model that supports native **tool calling** (e.g. `llama3.1`, `qwen3`, `mistral`).
The other samples, including all graphs, use plain-text prompts and work with any instruction-following model (e.g. `gemma3`).
Check that the server is up with `curl localhost:11434/api/tags`.

## Layout

```
src/main/java/com/learning/agents/
  OllamaConfig.java          # the single place that builds Ollama models
  llm/                       # LlmProvider, ScriptedLlm, HashingEmbeddingModel, ConceptEmbeddingModel, PromptText (escaping, truncation), TextLists (list parsing),
                             # Replies (labelled-reply parsing), StrictJson and JsonSpec (strict JSON-subset parser and schema validator), StreamingLlm and OllamaStreamingLlm (token streaming)
  chat/                      # prompt -> reply patterns: memory, structured output (and schema-constrained output), guardrails, voting, indirect injection
  tools/                     # LangChain4j AI Services + @Tool examples, tool retrieval, code execution, tool permissions;
                             # tools/mcp/ MCP client + demo server
  graph/                     # LangGraph4j StateGraph workflows
  rag/                       # retrieval-augmented generation (keyword, embedding, corrective, hybrid and multi-hop RAG)
  rag/agentic/               # agentic RAG: retrieval as a tool (the model chooses searches under a budget)
  context/                   # context engineering: compaction of a long run's working context, skills
  memory/                    # long-term memory that persists across sessions
  reasoning/                 # plan-and-execute, Reflexion, Tree of Thoughts
  langgraph/                 # LangGraph4j features: parallel branches, subgraphs, time travel, streaming, durable resume
  multiagent/                # handoffs (swarm), debate, sub-agents as tools; multiagent/a2a/ agent-to-agent (A2A) client and server
  multiagent/swarm/          # decentralized coordination: blackboard, contract net, work queue, Delphi, and swarm guards
  harness/                   # harness engineering (Part 16): MinimalHarness, the agent loop from scratch
  harness/eval/              # evaluating harnesses: AgentEnvironment (gym-style environments with seeded tasks and end-state graders),
                             # HarnessBench (the same model under several harness configurations, with Wilson intervals),
                             # TraceDebugger (step through a recorded run, find the first bad step, fork and diff)
  harness/core/              # framework-free harness core: Message, Tool, ToolRegistry, AgentLoop, AgentEvent, StopReason,
                             # ToolCallReply (the reply protocol's TOOL line, public for other packages),
                             # and the sample workspace (SampleWorkspace, WorkspaceTests); no LangChain4j or LangGraph4j
  ops/                       # evaluation (answers and trajectories), model cascade and retries, observability and budgets,
                             # semantic cache, record and replay
  fakes/                     # local fake SaaS services on JDK HttpServer, port 0: OAuth server (device flow), billing,
                             # ticketing (signed webhooks), CRM, calendar, task tracker, warehouse; scopes, rate limits,
                             # cursors, idempotency keys; one seeded company (Company); the code host (CodeHostService, example 73: a bare Git repository
                             # behind a JGit receive-pack that enforces branch protection, pull requests, review threads, CI statuses)
  integrations/              # tools that call real services over HTTP: OAuth consent and secrets, resilient clients,
                             # webhooks, schedules and polling (from example 64)
  workflow/                  # long-running business processes: hybrid workflow, sagas with compensation (from example 67)
  ingest/                    # document ingestion: PDF, email, Markdown and HTML extractors, OCR flag, duplicates;
                             # incremental indexing with a manifest and consistency check (from example 69)
  human/                     # people in the loop: review queues, escalation and handoff, feedback turned into eval cases (from example 75)
  capstone/                  # capstone workflows that combine earlier examples (from example 61): support ticket resolver,
                             # invoice processing (62), meeting notes to tasks (63)
  browser/                   # browser agents (Part 21): BrowserDriver (Playwright and in-memory fake), FakeSite and FakeSiteServer (the local test site),
                             # SnapshotBuilder (numbered references), Origin (allowlist), ReportCsv, WebNavigatorAgent (example 71),
                             # SelfHealingWebAgent with RecordedStep, Recording and RecordingStore (example 72)
  coding/                    # coding agents (Part 21): GitRepo (JGit clone of one local bare remote, hooks and filters refused),
                             # GitTools (the tools with their rules), CommitChecks, CodingSeed, CodeHostClient, HostTransport,
                             # GitWorkflowAgent (example 73), CiPipeline, CiLog and CiRig (the CI job, its log reader and the scenario),
                             # CiFeedbackAgent (example 74)
  service/                   # agents as a service (Part 22): TokenBucket (shared rate limit), SessionStore (memory and file),
                             # AgentHttpService (HTTP, server-sent events, limits, API keys; example 78), TenantContext (a ScopedValue
                             # every store, cache and tool requires), MultiTenantAgent with its per-tenant stores, cache, quota and tools
                             # (example 79), ConfigRollout (example 80) with AgentConfig, ConfigRegistry, Rollout, RolloutMetrics and TwoProportionTest
  monitoring/                # production monitoring (Part 22): OnlineEvaluator (example 81), sampled judges, daily windows, drift alerts;
                             # IncidentDrill (example 82), kill switch, blast-radius query, reviewed remediation, postmortem draft
  privacy/                   # privacy and compliance (Part 23): PiiRedaction (rule and local-model detectors, example 83) with PiiVault
                             # (placeholders per conversation, access-checked restore) and PiiEvaluation (30 labelled sentences),
                             # RetentionAndDeletion (example 84) with DataStore, StandInStore, SessionDataStore and VaultDataStore
  local/                     # local models (Part 23): ContextWindowLimits (num_ctx cut-off, truncation detector, ContextGuard),
                             # with a scripted fake local model as its placeholder (example 85); ModelPortability (example 86):
                             # one suite across PORTABILITY_MODELS, ModelAdapter per family from resources/local/model-adapters.json
  eval/                      # evaluation in depth (Part 24): LabDataset (strict loader of the 60-case lab dataset), Stats (Wilson, seeded
                             # bootstrap, Cohen's kappa, Krippendorff's alpha, paired tests, ConfusionMatrix), Judge (LlmJudge, HumanLabelJudge,
                             # CodeCheckJudge, PairJudge), JudgeCalibration (87), JudgeBiasProbe (88), UserSimulator and ConversationEval
                             # (89, 90), TestSetDesign, SyntheticCases and ContaminationCheck (91 to 93), EvalStatistics (94),
                             # NondeterminismLab (95), CiEvalGate (96), AnnotationWorkflow (97, console labelling, adjudication, export),
                             # PairwiseArena (98, both-order games, Bradley-Terry, Elo, adaptive pairing), EvalProgram (99, ship or hold
                             # release report); every eval example reads the same dataset
src/test/java/...            # tests mirror main packages
docs/                        # the concepts guide: README.md (index and chapter map), how-the-samples-are-built.md,
                             # core-ideas.md, part1-…part24-*.md (chapters by theme), glossary.md
src/main/resources/harness/workspace/  # the sample workspace for the harness examples: 3 sources, a task list and a test file;
                             # each run copies it to a temporary directory
src/main/resources/corpus/   # the shared retrieval corpus: 30 Fernhill Software docs (frontmatter + ## sections),
                             # index.txt and queries.json (labelled questions), loaded by rag.Corpus
src/main/resources/eval/     # the evaluation lab dataset: lab-cases.json, 60 support cases with the outputs of three agent versions
                             # and two annotators' and an adjudicated label on a 0-2 rubric, loaded by eval.LabDataset; the CI gate's
                             # baseline and smoke cassette (ci-baseline.json, smoke-cassette.json) and the annotation guidelines
                             # (Markdown, eval.AnnotationWorkflow)
.claude/skills/              # Claude Code skills (e.g. new-agent-example scaffolds a new sample)
```

## Conventions

- Java follows the [Google Java Style Guide](https://google.github.io/styleguide/javaguide.html):
  google-java-format (Spotless) formats, Checkstyle's `google_checks.xml` and Error Prone (in the compiler) check,
  and `./mvnw verify` fails on any violation. Run `./mvnw spotless:apply` before committing; never format by hand.
  A suppression needs a reason in a comment. Error Prone's JDK flags live in `.mvn/jvm.config`.
- Eval suites that need a real model run under the `-Peval` profile, never in `./mvnw test`.
- Create models through `OllamaConfig`. Do not hard-code URLs or model names in examples.
- Samples that embed text take a LangChain4j `EmbeddingModel` and get it through
  `LlmProvider.resolveEmbeddings(new HashingEmbeddingModel())`; samples on the shared corpus use
  `LlmProvider.resolveEmbeddings(Corpus.embeddingModel())` (a `ConceptEmbeddingModel`). Embedding-store scores are `(cosine + 1) / 2`, so 0.5 means unrelated.
- New samples take their LLM as a `Function<String, String>`, provide a `static ScriptedLlm placeholder()` with canned
  replies, and get it in `main` through `LlmProvider.resolve(placeholder())`, so they run without Ollama by default.
  A placeholder that must vary between calls (e.g. `SelfConsistencyAgent`'s noisy voter) may return a plain thread-safe `Function`.
- Invoke graphs with `graph.invoke(GraphInput.args(map), RunnableConfig.builder().build())` (and `stream(GraphInput, config)`);
  every `Map`-taking `invoke`/`stream` overload is deprecated for removal.
- Parallel branches run one after another unless the fan-out node has an executor
  (`RunnableConfig.builder().addParallelNodeExecutor(node, executor)`).
- Add subgraphs uncompiled, `addNode(id, stateGraph)`, which inlines them. A compiled subgraph's whole final state
  is merged back into the parent, so lists the parent filled before it would be appended twice.
- To fork from a checkpoint, copy it (`Checkpoint.copyOf(...).updateState(...)`, then `saver.put(threadConfig, copy)`):
  `updateState` with a checkpoint id rewrites that checkpoint in place.
- Checkpoint history (`getStateHistory`) needs `CompileConfig.builder().releaseThread(false)`.
- Treat MCP servers as untrusted: pin the description of each allowed tool (never show the server's), fence and
  escape results, cap result size. `DefaultMcpClient.executeTool` throws `McpApplicationErrorException` when a tool
  reports an error; catch it and give the error to the model. `langchain4j-mcp` is a beta artifact; on JDK 26 it
  warns about reflective final-field mutation, which a future JDK may turn into an error.
- Retry only recoverable errors (timeouts, LangChain4j `RetriableException`) with full-jitter backoff, and keep one retry
  layer: build models with `OllamaConfig.chatModel(name, 0)` when your code retries.
- Harness examples (`harness/`) build on `harness.core` and share its reply protocol, stop reasons and event stream; events hold
  names and sizes only, and the JShell used by the sample workspace is not a security sandbox.
- Coding samples (`coding/`) use Eclipse JGit on local folders only: one bare repository is the remote, pushes go through
  the fake host's receive-pack (the host enforces branch protection, not the client), and no hook, filter driver or
  command from a repository ever runs (`GitRepo` refuses hook files, command settings, filters, links and submodules).
  Edits go through `SandboxedWorkspace`; commit and pull request text is checked by `CommitChecks` against the real
  test result.
- Browser samples (`browser/`) put their logic above `BrowserDriver` and test it on `FakeBrowserDriver`; only
  `PlaywrightDriver` touches Playwright, never downloads a browser (it always sets `PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1`
  for the driver) and its test is skipped with a message when no Chromium is installed. Page text is untrusted:
  `PageText.clean` flattens, caps and escapes it, only the exact `Origin` may be visited, and secrets go in through
  `Secrets` (`type_secret`), never through the prompt.
- Never log or record prompt or reply text in observability code; sizes, timings and token counts only.
- Parse labelled replies (`ANSWER:`, `FINAL:`, `HANDOFF:`) with `llm.Replies`, not a `(?m)^\W*LABEL:` regex, which is
  quadratic on long replies.
- Format numbers that leave the program (protocol output, tool results, tested strings) with `Locale.ROOT`.
- Every reported rate states its sample size (`0.83 (50/60)`); an undefined one (zero denominator, kappa when expected agreement
  is 1) is `NaN` and prints as `n/a`, never as a number (`eval.Stats.rate`, `Stats.number`).
- Values kept in graph state must be `Serializable` (records of strings and numbers are fine): LangGraph4j copies
  state between nodes with Java serialization and fails at run time on anything else.
- Accumulating graph-state keys whose entries can legitimately repeat (worker results, agent scratchpads) use
  `Channels.appenderWithDuplicate`; plain `Channels.appender` silently drops a value already in the list.
- Each example is a self-contained class with a `main` method that accepts an optional prompt via `args`.
- Graph nodes take their LLM as a `Function<String, String>` (or similar) so they can be unit-tested with a fake. **Unit tests must not require a running Ollama server.**
- Put graph state in a dedicated `AgentState` subclass with constant keys and typed accessors.
- Use Java records, text blocks, `var`, and other modern language features where they improve clarity.
- Practical examples (`integrations/`, `workflow/` and later packages of the workflows spec) talk to `fakes/` over real
  HTTP; tests start the fakes on port 0 (`FakeServices.start(new ManualClock())`) and never use the network. Tokens and
  secrets stay in the tool layer, never in prompts, traces or graph state.
- Logging goes through SLF4J (`slf4j-simple`, configured in `src/main/resources/simplelogger.properties`).

## Fast loop and parallel agents

The scripts are not in this repo. Copy `templates/fast-loop/` from the
[claude-skills](https://github.com/manojkhanwalkar/claude-skills/tree/master/templates/fast-loop) repo into a scratch
folder (below, `<fast-loop>`); they need one earlier Maven build in the worktree so a surefire report exists.

- Iterate and run mutation checks without Maven: `<fast-loop>/fast-test.sh <worktree> <TestClass>...` compiles only the
  files that differ from `HEAD` with `javac` and runs the named JUnit classes in seconds;
  `<fast-loop>/fast-mutate.py <worktree> <mutants.json> <TestClass>...` applies each mutant and prints
  `KILLED by <test>` or `SURVIVED`. Commit the code first so the baseline includes it.
- A coder runs 8 mutation checks on the riskiest rules; a mutant counts as killed only by a named assertion failure.
  Independent reviewers run the rest.
- Maven is for the gates only: `./mvnw spotless:apply`, `./mvnw checkstyle:check` (with Error Prone in the compile), the
  touched tests, and one full `./mvnw verify` per example or batch. CI still runs the full suite and the 95% coverage
  gate on every pull request.
- Run independent work in parallel, one git worktree per agent (about 3 agents), and start every Maven call with
  `<fast-loop>/mvnslot.sh` so at most two builds run at once (a third can be killed for memory).

## Orchestration (keep the lead's context small)

Subagents are files in `.claude/agents/`: `task-builder` (Sonnet), `task-reviewer` (Opus, report only) and
`task-fixer` (Sonnet). Each holds its own prompt, tools and model and reads the repository's files instead of a long
brief. The lead (the main session) is a thin orchestrator: it gives each pull request or task to one fresh task agent,
reads a summary of 12 lines or fewer, then checks the claim itself (`gh pr view`, the CI runs, `git worktree list`).
The task agent does not build or review: it starts a builder, a reviewer and, for findings, a fixer, checks their
facts, and merges only when `scripts/wait-ci.sh` exits 0 on the current head and no Critical, High or Medium finding
is open; then it syncs and cleans up. It also arranges what the review leaves out: `pr-walkthrough` before the review
of a 250+ line pull request, `documenter` on touched code after the fixes (run by the builder or fixer), and a delta
review by a fresh reviewer when a fix adds logic. The reviewer gets only the PR number and posts its own findings
table; no finding is dropped or downgraded by the task agent. Helpers go one level deep, and at most 3 agents run at a
time, one worktree each. State lives in pull requests and project memory, so a fresh session can resume.

Measure, do not relay: `scripts/pr-facts.sh <pr> <pr worktree>` gives changed lines, test count and CI state,
`scripts/ci-local.sh` runs what CI runs, and `scripts/wait-ci.sh <pr> --head <sha>` waits for CI in one call. Shared
lessons are in `docs/agent-lessons.md`, read once per agent.

## Before finishing a change

1. `./mvnw test` passes.
2. New examples are listed in `README.md` and get a chapter in the matching `docs/part*.md` file and the chapter
   map in `docs/README.md`.
3. Never commit secrets, `target/`, or IDE workspace files (see `.gitignore`).
