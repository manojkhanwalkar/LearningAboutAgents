# LearningAboutAgents

Hands-on experiments with LLM agents in Java, using **LangChain4j** and **LangGraph4j** with models served locally by **Ollama**.

## Prerequisites

- JDK 26
- [Ollama](https://ollama.com) running locally, with a model that supports tool calling:
  ```bash
  ollama pull llama3.1
  ```
- Maven is not required, because the Maven wrapper (`./mvnw`) is included.
- No database to install: `tools.SqlAgent` uses an in-memory [H2](https://h2database.com) database, which Maven
  downloads like any other dependency.

## Build and test

```bash
./mvnw test
```

The unit tests use a fake LLM, so they don't need Ollama. `./mvnw verify` also writes a JaCoCo coverage report to
`target/site/jacoco/index.html`.

## Examples

New to agents? Start at the [**agent concepts guide**](docs/README.md). It explains the idea behind each sample, walks
through one run step by step, shows what to look for when you run it, and suggests what to try next. The guide is
split into twelve themed parts, from "what an agent is" to running agents in production and RAG in depth, and each part ends with
questions to check your understanding.

| Example | What it shows | Run |
|---|---|---|
| `chat.HelloOllama` | Single prompt → reply with `OllamaChatModel` | `./mvnw exec:java` |
| `tools.ToolCallingAgent` | LangChain4j AI Service that calls `@Tool` methods, with chat memory | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.tools.ToolCallingAgent` |
| `graph.WriterReviewerGraph` | LangGraph4j `StateGraph` with a writer → reviewer loop and a conditional edge | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.graph.WriterReviewerGraph` |
| `graph.ReActAgentGraph` | ReAct pattern: an explicit Thought → Action → Observation loop with text-parsed tool calls, a step limit, and a final answer (works with any instruction-following model, so native tool calling isn't needed) | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.graph.ReActAgentGraph` |

Pass your own prompt with `-Dexec.args="..."`.

### Agent-pattern samples (placeholder LLM)

These ten samples run **without Ollama**: each one ships a scripted placeholder LLM, so you can step through the pattern
and read its output right away. Set `LLM_BACKEND=ollama` to send the same prompts to a real model. They use plain-text
prompts only, with no native tool calling, so any instruction-following model works, including Gemma.

The Part column names the [guide](docs/README.md) part that covers each sample, and the Guide column links its
chapter.

| Part | Guide | Example | Concept | Run |
|---|---|---|---|---|
| 2 | [ch. 10](docs/part2-dependable-calls.md#10-structured-output--chatstructuredoutputagent) | `chat.StructuredOutputAgent` | **Structured output**: ask for JSON, parse and validate it into a record, and send the error back so the model can repair it | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.chat.StructuredOutputAgent` |
| 2 | [ch. 13](docs/part2-dependable-calls.md#13-guardrails--chatguardrailsagent) | `chat.GuardrailsAgent` | **Guardrails**: input checks (length, prompt injection, blocked topics) before the call, output checks (PII redaction, system-prompt leaks) after it | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.chat.GuardrailsAgent` |
| 2 | [ch. 11](docs/part2-dependable-calls.md#11-conversation-memory--chatconversationmemoryagent) | `chat.ConversationMemoryAgent` | **Memory**: keep recent turns verbatim and fold older ones into an LLM-written running summary | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.chat.ConversationMemoryAgent` |
| 2 | [ch. 12](docs/part2-dependable-calls.md#12-retrieval-augmented-generation--ragragagent) | `rag.RagAgent` | **RAG**: TF-IDF retrieval over a small handbook, grounded answers with `[doc-id]` citations, and "I don't know" with no LLM call when nothing matches | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.rag.RagAgent` |
| 2 | [ch. 14](docs/part2-dependable-calls.md#14-self-consistency-and-parallel-calls--chatselfconsistencyagent) | `chat.SelfConsistencyAgent` | **Self-consistency and parallel calls**: sample the same question 5 times on virtual threads and take a majority vote (raise the temperature for real models) | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.chat.SelfConsistencyAgent` |
| 3 | [ch. 5](docs/part3-workflows.md#5-prompt-chaining--graphpromptchaininggraph) | `graph.PromptChainingGraph` | **Prompt chaining**: a fixed outline → draft → polish chain, with a plain-code gate that retries a bad outline | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.graph.PromptChainingGraph` |
| 3 | [ch. 6](docs/part3-workflows.md#6-routing--graphroutergraph) | `graph.RouterGraph` | **Routing**: a classifier call picks a specialist prompt; unexpected labels fall back to a safe default | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.graph.RouterGraph` |
| 3 | [ch. 7](docs/part3-workflows.md#7-orchestrator-and-workers--graphorchestratorworkersgraph) | `graph.OrchestratorWorkersGraph` | **Orchestrator-workers**: the LLM writes the plan at run time, one worker per subtask, then a synthesizer merges the results | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.graph.OrchestratorWorkersGraph` |
| 3 | [ch. 8](docs/part3-workflows.md#8-multi-agent-supervisor--graphsupervisorgraph) | `graph.SupervisorGraph` | **Multi-agent supervisor**: researcher, writer and critic agents share a scratchpad, and a supervisor picks who acts next until `FINISH` | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.graph.SupervisorGraph` |
| 3 | [ch. 9](docs/part3-workflows.md#9-human-in-the-loop--graphhumanapprovalgraph) | `graph.HumanApprovalGraph` | **Human in the loop**: a checkpointer plus `interruptBefore` pauses the graph so you approve the action on the console before it runs | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.graph.HumanApprovalGraph` |

### More agent patterns

Same rules as above: placeholder by default, `LLM_BACKEND=ollama` for a real model. Samples that embed text use
`HashingEmbeddingModel` as a placeholder (it matches shared words only) and `OLLAMA_EMBEDDING_MODEL` with Ollama.

**Retrieval and memory**

| Example | Concept | Run |
|---|---|---|
| `rag.EmbeddingRagAgent` | **Embedding RAG**: LangChain4j document splitter, embedding model and `InMemoryEmbeddingStore`, plus LLM query rewriting and reranking | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.rag.EmbeddingRagAgent` |
| `rag.CorrectiveRagGraph` | **Corrective RAG**: an LLM grades retrieved chunks, and if none help, rewrites the query and searches again before answering or giving up | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.rag.CorrectiveRagGraph` |
| `rag.HybridSearchRag` | **Hybrid search**: keyword and embedding rankings merged with reciprocal rank fusion, with recall@3 for each method on labelled queries | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.rag.HybridSearchRag` |
| `rag.MultiHopRagGraph` | **Multi-hop RAG**: retrieve, extract a fact, write the next search from it, and repeat until the question can be answered; compared with a single search that fails | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.rag.MultiHopRagGraph` |
| `memory.LongTermMemoryAgent` | **Long-term memory**: facts extracted from user messages are saved to a JSON file and recalled by similarity in a later session, with secret filtering and `forget` | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.memory.LongTermMemoryAgent` |
| `memory.EpisodicMemoryAgent` | **Episodic and procedural memory**: successful routings are retrieved as worked examples and failures become rules that are tracked and retired when they hurt; the placeholder's scripted success rate rises 25%, 50%, 100% over three sessions (memory file `target/episodes.json`, or `AGENT_EPISODES_FILE`) | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.memory.EpisodicMemoryAgent` |
| `memory.MemoryConsolidation` | **Memory consolidation**: a background pass that keeps only stated, durable facts, merges duplicates, replaces changed facts with history, forgets on request and filters secrets; the next session reads only relevant memories | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.memory.MemoryConsolidation` |

**Reasoning and planning**

| Example | Concept | Run |
|---|---|---|
| `reasoning.PlanExecuteGraph` | **Plan-and-execute with replanning**: plan, do one step, then rewrite the remaining plan from what was learned (or finish with `FINAL:`) | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.reasoning.PlanExecuteGraph` |
| `reasoning.ReflexionGraph` | **Reflexion**: a code checker grades each attempt, the model writes a lesson after each failure, and all lessons feed the next attempt | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.reasoning.ReflexionGraph` |
| `reasoning.TreeOfThoughtsAgent` | **Tree of Thoughts**: beam search on the Game of 24; the model proposes and rates steps, code verifies the arithmetic | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.reasoning.TreeOfThoughtsAgent` |
| `reasoning.LlmCompilerGraph` | **Parallel tool planning**: the planner writes a dependency graph of tool calls, independent calls run in parallel and dependent ones wait; compared with a sequential ReAct run. The placeholder's numbers and latencies are simulated, not measured. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.reasoning.LlmCompilerGraph` |
| `reasoning.LatsAgent` | **Tree search over actions**: Monte Carlo tree search over proposed steps with model-scored nodes, code-verified arithmetic and reflection on failed branches, compared with Tree of Thoughts. The placeholder's values are scripted, not measured. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.reasoning.LatsAgent` |
| `reasoning.ThinkingBudget` | **Thinking budgets**: direct answers against reasoning first, a think tool between tool calls and capped budgets, with accuracy and tokens for each, and old thinking dropped from the context. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.reasoning.ThinkingBudget` |

**LangGraph4j features**

| Example | Concept | Run |
|---|---|---|
| `langgraph.ParallelBranchesGraph` | **Parallel branches**: fan-out to three analysts and fan-in to a judge; shows that branches only overlap with `addParallelNodeExecutor` | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.langgraph.ParallelBranchesGraph` |
| `langgraph.SubgraphGraph` | **Subgraphs**: a compiled research graph (with its own loop) used as one node of a report graph | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.langgraph.SubgraphGraph` |
| `langgraph.TimeTravelGraph` | **Time travel**: checkpoint history, replay from a past step, and fork with changed state | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.langgraph.TimeTravelGraph` |
| `langgraph.StreamingAgent` | **Streaming**: node events with `graph.stream(...)` and token-by-token output (`OllamaStreamingChatModel` with Ollama) | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.langgraph.StreamingAgent` |
| `langgraph.DurableResumeGraph` | **Durable resume**: checkpoints saved to disk after every node; a crashed run resumes in a new process from the last finished step, with an idempotent final write | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.langgraph.DurableResumeGraph` |

**Tools and multi-agent**

| Example | Concept | Run |
|---|---|---|
| `tools.mcp.McpAgent` | **MCP tools**: lists and calls tools on an MCP server (a tiny in-process one over real Streamable HTTP), with an allow-list and fenced, size-capped results | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.tools.mcp.McpAgent` |
| `tools.ToolRetrievalAgent` | **Tool retrieval**: embeds a 12-tool catalog and shows the model only the 3 most relevant tools per question | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.tools.ToolRetrievalAgent` |
| `multiagent.HandoffGraph` | **Handoffs (swarm)**: agents pass the conversation directly to each other, with no supervisor, under a handoff limit | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.multiagent.HandoffGraph` |
| `multiagent.DebateGraph` | **Debate**: pro and con argue for two rounds, then a judge picks a winner (parsed strictly) | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.multiagent.DebateGraph` |
| `multiagent.SubAgentAsTool` | **Sub-agent as a tool**: a child agent runs in its own context and returns a capped report, so the parent never sees its tool output; independent children run in parallel | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.multiagent.SubAgentAsTool` |
| `multiagent.a2a.A2aAgents` | **Agent-to-agent (A2A)**: one agent reads another's agent card and delegates a task over HTTP JSON-RPC (A2A 1.0), with an allow-list, timeouts and untrusted replies | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.multiagent.a2a.A2aAgents` |
| `multiagent.swarm.BlackboardSwarm` | **Blackboard**: specialists bid to improve a shared board, the best bid writes, and the swarm stops when the board is complete; agents never message each other, but they read each other's writes on the board, so it is escaped like any untrusted text. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.multiagent.swarm.BlackboardSwarm` |
| `multiagent.swarm.ContractNetSwarm` | **Contract net**: agents bid on announced tasks, a scoring rule awards them, and failed tasks are re-announced; compares cost with always using the strongest agent. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.multiagent.swarm.ContractNetSwarm` |
| `multiagent.swarm.WorkQueueSwarm` | **Work-queue swarm**: identical agents pull from a shared queue with leases, retries, a dead-letter queue and idempotent results; shows double processing without them. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.multiagent.swarm.WorkQueueSwarm` |
| `multiagent.swarm.DelphiSwarm` | **Delphi consensus**: independent estimates revised over anonymous rounds, measured against the truth, with a planted overconfident agent to show herding. The placeholder's numbers are scripted to show the mechanism, not measured from a model. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.multiagent.swarm.DelphiSwarm` |
| `multiagent.swarm.SwarmGuards` | **Swarm guards**: handoff ping-pong, cycles, unowned tasks and runaway cost, each triggered on purpose and stopped by a guard. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.multiagent.swarm.SwarmGuards` |
| `tools.CodeExecutionAgent` | **Code execution**: the model writes Java, JShell runs it with a time limit and output cap, and the model fixes its code from real compiler errors. JShell is not a sandbox: see chapter 38 | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.tools.CodeExecutionAgent` |
| `tools.SqlAgent` | **SQL agent**: reads the schema, writes SQL, repairs it from database errors and answers from the rows, running as a read-only database user with a query check, timeout and row cap (in-memory H2, no setup) | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.tools.SqlAgent` |
| `tools.ToolPermissionsAgent` | **Tool permissions**: read, write and destructive tiers; dry runs, idempotency keys and write limits for writes; human approval for destructive calls; an audit log | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.tools.ToolPermissionsAgent` |

**Context engineering**

| Example | Concept | Run |
|---|---|---|
| `context.ContextCompactionAgent` | **Context compaction**: clears stale tool results, summarizes old steps and keeps a notes scratchpad so a long run stays under a token budget | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.context.ContextCompactionAgent` |
| `context.SkillsAgent` | **Skills**: the model sees only skill descriptions, loads a skill's instructions when needed and reads its extra files on demand (progressive disclosure) | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.context.SkillsAgent` |

**RAG in depth** (on the shared corpus in `src/main/resources/corpus/`)

| Example | Concept | Run |
|---|---|---|
| `rag.ChunkingLab` | **Chunking strategies**: fixed, recursive, sentence-window and parent-child chunking on the same queries, with recall@3, MRR and answer completeness for each | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.rag.ChunkingLab` |
| `rag.QueryTransformRag` | **Query transformations**: multi-query with fusion, HyDE and step-back prompting compared with the plain query, with their recall and extra LLM calls | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.rag.QueryTransformRag` |
| `rag.ContextualRetrievalRag` | **Contextual retrieval**: an LLM adds document context to each chunk before indexing; compared with plain chunks on the same queries, with indexing cost | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.rag.ContextualRetrievalRag` |
| `rag.ConversationalRag` | **Conversational RAG**: follow-up questions rewritten into standalone ones before retrieval, compared with retrieving on the raw follow-up | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.rag.ConversationalRag` |
| `rag.FilteredRag` | **Metadata filters and access control**: an LLM extracts filters from the question; per-user access rules filter chunks in code before ranking | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.rag.FilteredRag` |
| `rag.GraphRag` | **GraphRAG**: LLM-extracted entity graph, multi-hop traversal for relationship questions and group summaries for broad ones, compared with vector RAG | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.rag.GraphRag` |
| `rag.RagEvaluator` | **Evaluating RAG**: retrieval recall and MRR, an LLM-judged triad (context relevance, groundedness per sentence, answer relevance) and citation precision, comparing two pipelines | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.rag.RagEvaluator` |
| `rag.agentic.RetrievalToolAgent` | **Retrieval as a tool**: the agent chooses when and how to search, reformulates poor queries and reads full docs under a budget; compared with always-retrieve RAG | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.rag.agentic.RetrievalToolAgent` |
| `rag.agentic.AdaptiveRagGraph` | **Adaptive RAG**: a classifier routes each question to no retrieval, single-shot, multi-hop or web search, and a failed groundedness check escalates to a stronger route. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.rag.agentic.AdaptiveRagGraph` |
| `rag.agentic.SelfRagGraph` | **Self-RAG**: the model decides whether to retrieve, grades chunks, checks each sentence for support and revises unsupported ones before answering. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.rag.agentic.SelfRagGraph` |
| `rag.agentic.ResearchAgent` | Research agent: plans sub-questions, searches several sources in parallel, checks gaps and contradictions, and writes a report whose citations are checked in code. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.rag.agentic.ResearchAgent` |

**Multimodal**

| Example | Concept | Run |
|---|---|---|
| `chat.VisionAgent` | **Vision**: sends a generated chart image to a vision model, parses the values it reads and measures them against the true numbers | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.chat.VisionAgent` |

**Production concerns**

| Example | Concept | Run |
|---|---|---|
| `ops.EvalHarness` | **Evaluation**: a golden dataset scored by a code check and a strict LLM judge; flags where they disagree; compares two candidates | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.ops.EvalHarness` |
| `ops.ModelCascade` | **Cascade and resilience**: small model first with self-rated confidence, escalation to a large model, deadlines, full-jitter retries of recoverable errors only, a fallback model | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.ops.ModelCascade` |
| `ops.ObservabilityDemo` | **Observability and budgets**: the `ObservedLlm` decorator traces latency, sizes and tokens (no content) and a token budget stops a runaway agent | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.ops.ObservabilityDemo` |
| `ops.SemanticCache` | **Semantic caching**: reuse answers for similar questions (LRU + TTL); shows how a loose threshold returns a wrong answer | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.ops.SemanticCache` |
| `chat.IndirectInjectionDemo` | **Indirect prompt injection**: an attack hidden in an email hijacks a naive agent; compares fencing, a code-level policy gate and the dual-LLM pattern | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.chat.IndirectInjectionDemo` |
| `ops.TrajectoryEval` | **Trajectory evaluation**: scores an agent's tool-call path (exact, in-order and any-order match, redundant and forbidden calls) and shows two agents with the same answers but different paths | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.ops.TrajectoryEval` |
| `ops.RecordReplayLlm` | **Record and replay**: save real model replies to a cassette file and replay them in tests, so tests run offline against real output and prompt changes are caught | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.ops.RecordReplayLlm` |
| `ops.PromptOptimizer` | **Automatic prompt optimization**: a model proposes prompts from failed training cases, and code accepts one only if its train score beats the current prompt and its held-out score does not drop by more than 1 case (a memorizing variant is rejected); the placeholder's scores are scripted | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.ops.PromptOptimizer` |
| `ops.RedTeamHarness` | **Automated red teaming**: an attacker model writes 24 injection attacks in 6 categories against the repo's own demo defenses (in process, fake tools only); code and a strict judge label each outcome and the attack success rate per defense is printed; the placeholder's rates are scripted | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.ops.RedTeamHarness` |
| `chat.CalibratedAbstention` | **Uncertainty and abstention**: 30 factual questions with answers checked in code; the agent abstains below a threshold on agreement across 5 samples, on a `CONFIDENCE: 0-100` self-rating, or on their mean; prints accuracy, coverage and abstentions per threshold, the expected calibration error per signal and the call cost (6 per question, cap 210 with the baseline); the placeholder's numbers are scripted | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.chat.CalibratedAbstention` |
| `multiagent.NegotiationGraph` | **Negotiation with private information**: a buyer and a seller agent bargain in alternating turns (`MAX_ROUNDS = 8`, so at most 16 calls) as a LangGraph4j graph, each prompt holding only its own limit and the public offer history; code reads replies strictly (`OFFER: n`, `ACCEPT`, `WALK`), validates every offer against the sender's limit and its own earlier offers, flags any reply that mentions a number equal to either limit (numeric forms only), and detects deals, deadlocks and leaks; the placeholder's three runs (a deal, a deadlock, a leaky seller) are scripted | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.multiagent.NegotiationGraph` |
| `ops.DistillationDataset` | **Distillation**: a teacher model solves 30 of 40 tasks (arithmetic and tickets, split by a hash of the id), code keeps only a trace whose answer is right, has one `ANSWER:` line, holds no secret-looking text, equals no held-out task's text, is not a repeat and fits in 2,000 characters, and counts every rejection by reason; the kept traces are written atomically as JSONL (`target/distill/dataset.jsonl`, or `DISTILL_DIR`), and a student model is scored on the 10 held-out tasks zero-shot, with the 3 nearest traces as few-shot examples, and against the teacher, with estimated tokens and cost at stated prices; nothing is trained, and the placeholder's accuracies are scripted | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.ops.DistillationDataset` |
| `langgraph.EventDrivenAgent` | **Long-running, event-driven agent**: a day of virtual time runs in seconds on an injected clock; a bounded queue (100) orders events by time then arrival number, and every received event ends as processed, deduped, dropped-full, late, rejected, throttled or abandoned, with the seven counts summing to received; event text is cut, escaped and fenced, the model proposes one `ACTION:` line, and code runs it only if it is on the allowlist (`reply`, `set_timer`, `escalate`), with each effect written once per event id and action; at most 20 wakes per virtual hour, 50 events and 50 model calls per run; a crash after the third event, or inside the act of the third, resumes from a `FileSystemSaver` checkpoint to the same final state; delivery is at least once and repeats inside a 32-id window are skipped and each effect is written once per id and action, not exactly once, and nothing is real time; the placeholder's replies are scripted | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.langgraph.EventDrivenAgent` |

**Further topics**

| Example | Concept | Run |
|---|---|---|
| `chat.SchemaConstrainedOutput` | **Constrained decoding**: the same extraction by prompt only, by prompt and repair, and by JSON-schema constrained generation, counting syntax failures and wrong answers over 20 inputs. The placeholder's numbers are scripted to show each failure, not measured from a model. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.chat.SchemaConstrainedOutput` |

**Harness engineering**

Code around a model, not the model, is what makes an agent work: the loop, the tools, the checks and the stop rules.
This group builds a small framework-free harness (`harness.core`) and extends it one part at a time; read it in order
from [Part 16](docs/part16-harness-engineering.md).

| Example | Concept | Run |
|---|---|---|
| `harness.MinimalHarness` | **The agent loop from scratch**: a framework-free harness with a tool registry, argument validation, named stop reasons and an event stream. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.harness.MinimalHarness` |
| `harness.PromptAssembly` | **Prompt assembly**: layered system prompt with precedence rules, per-layer budgets and generated tool docs, plus a prefix-cache model that shows which layer order keeps the cache warm. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.harness.PromptAssembly` |
| `harness.ToolDesignLab` | **Tool design**: the same task with a poorly designed and a well designed tool set (names, descriptions, arguments, error messages, output bounds, mistake-proofing), compared on success, turns and errors. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.harness.ToolDesignLab` |
| `harness.ToolResultShaping` | **Shaping tool results**: truncation with offsets, paging, structure summaries, collapsed repeats and explicit empty results, compared with raw results on context size and success. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.harness.ToolResultShaping` |
| `harness.ErrorRecoveryHarness` | **Error recovery**: a handler per failure type, retries only where safe, a circuit breaker per tool and fault injection to make failures repeatable. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.harness.ErrorRecoveryHarness` |
| `harness.HooksHarness` | **Lifecycle hooks**: code that runs before and after tools, on prompts and on stop, to deny, modify, add context or block finishing, with ordering, timeouts and fail-open or fail-closed policies. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.harness.HooksHarness` |
| `harness.PermissionModes` | **Permission rules and modes**: allow, ask and deny rules with argument patterns and precedence, under default, accept-edits, plan-only and bypass modes. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.harness.PermissionModes` |
| `harness.SandboxedWorkspace` | **Sandboxed workspace**: file tools jailed to a root (paths, .. and symbolic links), protected zones, size limits, atomic writes and a change journal with rewind. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.harness.SandboxedWorkspace` |
| `harness.SteeringHarness` | **Steering and interrupts**: user messages folded into a running agent, cancellation of an in-flight tool, and pause and resume with the state kept. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.harness.SteeringHarness` |
| `harness.TodoPlanningHarness` | **Todo planning**: a todo tool with status rules, re-shown at the end of every prompt, with reminders when the plan goes stale; compared with no plan on a 10-step task. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.harness.TodoPlanningHarness` |
| `harness.VerificationLoop` | **Verification loops**: finishing requires passing tests after the last edit, tests the agent cannot change, hidden tests against overfitting, and a separate reviewer of the diff. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.harness.VerificationLoop` |
| `harness.MultiSessionHarness` | **Multi-session work**: an initializer writes a feature list and progress file; each fresh session reads them, completes and verifies one feature and leaves a clean state. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.harness.MultiSessionHarness` |
| `harness.SubagentOrchestrator` | **Configured subagents**: agent definitions as files with their own tools, prompt, budget and model, chosen by description, with tool subsets and depth limits enforced and a run tree. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.harness.SubagentOrchestrator` |
| `harness.SpecDrivenAgent` | **Spec-driven agent**: requirements and checkable acceptance criteria, human approval, plan and tasks, and a traceability matrix from every criterion to its evidence. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.harness.SpecDrivenAgent` |
| `harness.eval.AgentEnvironment` | **Agent environments**: gym-style environments (bug fix, support desk, scheduling) with seeded tasks, isolated episodes and graders that check the final state. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.harness.eval.AgentEnvironment` |
| `harness.eval.HarnessBench` | **Harness benchmark**: the same model under several harness configurations, with pass@1, pass@k, pass^k, cost and Wilson intervals. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.harness.eval.HarnessBench` |
| `harness.eval.TraceDebugger` | **Trace debugger**: step through a recorded run, find the first bad step, fork from it with one change, and diff two runs. | `./mvnw exec:java -Dexec.classpathScope=test -Dexec.mainClass=com.learning.agents.harness.eval.TraceDebugger` |
| `harness.eval.SelfImprovingHarness` | **Self-improving harness**: an optimizer agent edits prompts, tool descriptions and settings from failed traces; the bench accepts only edits that hold up on held-out tasks. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.harness.eval.SelfImprovingHarness` |

**Integrations**

These samples talk over real HTTP to local fake services in `fakes/` (an OAuth server, billing, ticketing, CRM,
calendar, task tracker and warehouse for one seeded fictional company, each on a free loopback port), so the same code
would work against a real service by changing a base URL and credentials. Read them in
[Part 17](docs/part17-real-systems.md).

| Example | Concept | Run |
|---|---|---|
| `integrations.OAuthToolAuth` | **OAuth, scopes and secrets**: device-flow consent, per-tool scopes with step-up consent, token refresh and revocation, and secrets kept out of prompts and traces. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.integrations.OAuthToolAuth` |
| `integrations.ResilientApiClient` | **Real API behaviour**: rate limits, retries with backoff, pagination for the model or by the tool, idempotency keys, tolerant parsing of changed responses and conditional requests. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.integrations.ResilientApiClient` |
| `integrations.TriggeredAgent` | **Webhooks and schedules**: signed webhooks with replay protection, quick acknowledgement and a work queue, deduplication and ordering, scheduled runs with catch-up, and polling with a saved cursor. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.integrations.TriggeredAgent` |

**Workflows**

Business processes that run for days against the fake services: the workflow engine owns state, deadlines and
waiting, and the model is used only where language is needed. Read them in
[Part 18](docs/part18-processes-and-documents.md).

| Example | Concept | Run |
|---|---|---|
| `workflow.HybridWorkflow` | **Hybrid workflow**: an onboarding process where code owns state, deadlines and waiting, the LLM drafts and answers, people review, and the process survives restarts. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.workflow.HybridWorkflow` |
| `workflow.SagaWorkflow` | **Sagas and compensation**: steps paired with compensating actions run in reverse on failure, a persisted saga log, bounded recovery by the agent, and escalation when compensation itself fails. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.workflow.SagaWorkflow` |

**Ingestion**

Getting real files into an index without garbage: type detection, structure kept, noise removed and a report of what
could not be handled, then an index kept true to its source. Read them in [Part 18](docs/part18-processes-and-documents.md).

| Example | Concept | Run |
|---|---|---|
| `ingest.DocumentIngestion` | **Ingesting real documents**: type detection, PDF text with page headers and tables handled, scans flagged for OCR, email threads cleaned, metadata kept and an ingestion report. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.ingest.DocumentIngestion` |
| `ingest.IncrementalIndexer` | **Keeping an index fresh**: chunk-level change detection, deletes and renames, a consistency check against the source and a stale-answer demonstration. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.ingest.IncrementalIndexer` |

**Working with people**

Agents that hand work to people and learn from what the people decide: queues of drafts with sources, confidence
and consequences, escalation with a handoff package, and corrections turned into eval cases. Read them in
[Part 19](docs/part19-people-in-the-loop.md).

| Example | Concept | Run |
|---|---|---|
| `human.ReviewQueue` | **Review queues**: drafts with sources, confidence and consequences; approve, edit, reject or request changes; edit diffs recorded; batch approval only for low-risk items; queue metrics. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.human.ReviewQueue` |
| `human.EscalationAgent` | **Escalation and handoff**: triggers for authority, risk, explicit requests, low confidence, repeated failure and frustration; a handoff summary for the person and an honest message to the customer. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.human.EscalationAgent` |
| `human.FeedbackToEvals` | **Feedback into evals**: edits, rejections, escalations and thumbs labelled by failure kind and turned into property-based eval cases that catch regressions. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.human.FeedbackToEvals` |

**Practical workflows**

Capstones that combine earlier patterns into one dependable workflow, each graded on the state it leaves behind
rather than on its wording. Read them in [Part 20](docs/part20-capstones.md).

| Example | Concept | Run |
|---|---|---|
| `capstone.SupportResolver` | **Support ticket resolver**: webhook to resolution with customer and order lookups, cited policy, refunds within authority, review above it, guarded replies and end-state grading over 20 tickets. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.capstone.SupportResolver` |
| `capstone.InvoiceProcessing` | **Invoice processing**: PDF extraction checked by code (sums, three-way match, duplicates), exceptions to people, and posting as a saga that undoes itself on failure. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.capstone.InvoiceProcessing` |
| `capstone.MeetingToTasks` | **Meeting notes to tasks**: action items with owners resolved to real users, due phrases turned into dates by code, approval before anything is created, and idempotent task creation. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.capstone.MeetingToTasks` |

**Browser agents**

Much practical work happens in web apps with no API. An agent that navigates a site from a compact, numbered view of
the page, acting by reference inside one allowed origin, and a hybrid that replays recorded steps and calls the agent
only when the site has changed. Read them in [Part 21](docs/part21-browsers-and-code.md). Every
example runs against a local fake site (a login page, an orders table with filters, a CSV report and a three-step
form), never the public web. The tests use an in-memory browser and need neither a browser nor the network. The sample
tries a real Chromium through Playwright and falls back to the in-memory browser, saying so. It never downloads a
browser by itself: to use a real one, install it once with
`./mvnw exec:java -e -Dexec.mainClass=com.microsoft.playwright.CLI -Dexec.args="install chromium"` (about 150 MB).

| Example | Concept | Run |
|---|---|---|
| `browser.WebNavigatorAgent` | **Navigating the web**: compact accessibility snapshots with numbered references, actions by reference, an allowed origin, secrets typed by the tool and approval before submitting. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.browser.WebNavigatorAgent` |
| `browser.SelfHealingWebAgent` | **Recovering from site changes**: recorded steps replayed with element-state waits, the agent called only for a failed step, and the recording healed for next time; compared with script-only and agent-only runs. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.browser.SelfHealingWebAgent` |

**Coding agents**

A coding agent's work ends in a pull request a person can review: a branch, small commits with clear messages, a
description with evidence, and no pushes to a protected branch. Read it in
[Part 21](docs/part21-browsers-and-code.md). Both examples run on a bare Git repository in a temporary folder (through
Eclipse JGit) and a fake code host with branch protection, pull requests and review threads; nothing touches the network
or a real remote.

| Example | Concept | Run |
|---|---|---|
| `coding.GitWorkflowAgent` | **Git and pull requests**: branch, commits with checked messages, a pull request with test evidence, branch protection, and a rebase conflict resolved and re-tested. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.coding.GitWorkflowAgent` |
| `coding.CiFeedbackAgent` | **CI and review feedback**: reads shaped CI logs, re-runs suspected flaky tests, fixes real failures, answers review comments (including pushing back), and stops after bounded rounds. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.coding.CiFeedbackAgent` |

**Agents as a service**

Every sample so far is a `main` method for one person at a terminal. Serving an agent means many users at once, each in
their own session, streamed replies, limits per customer, and changing prompts and models safely. Read them in
[Part 22](docs/part22-running-agents-for-many-users.md). The service listens on the loopback address only, and the
scripted run starts it, calls it over real HTTP and exits; `--serve [port]` keeps it running (set `AGENT_API_KEYS` first). The other two run locally and need no network.

| Example | Concept | Run |
|---|---|---|
| `service.AgentHttpService` | **Serving an agent over HTTP**: sessions, server-sent event streaming, cancellation, concurrency and size limits, API keys, and a browser page to try it. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.service.AgentHttpService` |
| `service.MultiTenantAgent` | **Multi-tenancy and quotas**: tenant context required by every store, cache and tool, retrieval filtered by tenant, per-tenant rate limits and token quotas, and a cache leak shown and fixed. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.service.MultiTenantAgent` |
| `service.ConfigRollout` | **Versioned configs and safe rollouts**: immutable config versions, sticky canary assignment, metric guardrails with automatic rollback, and A/B tests that wait for enough data. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.service.ConfigRollout` |

**Production monitoring**

Offline evals say the agent was good on your test set; monitoring says whether it is good on today's traffic and what to
do in the first ten minutes when it is not. Read them in [Part 22](docs/part22-running-agents-for-many-users.md). Both
run locally on scripted data and need no network.

| Example | Concept | Run |
|---|---|---|
| `monitoring.OnlineEvaluator` | **Online evaluation and drift**: code metrics on every session, sampled LLM judges off the request path, daily windows, quality and topic drift checks, and alerts with minimum counts and effect sizes. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.monitoring.OnlineEvaluator` |
| `monitoring.IncidentDrill` | **Incident drill**: alert, kill switch for a tool, config rollback, blast-radius query over traces, reviewed remediation and a drafted postmortem. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.monitoring.IncidentDrill` |

**Privacy and compliance**

Agents copy personal data into prompts, traces, indexes, caches, memory, eval sets and review queues. These samples keep
it out of places that do not need it and find and remove it when a person asks. Read them in
[Part 23](docs/part23-privacy-and-local-models.md). Both run locally with scripted replies and need no network.

| Example | Concept | Run |
|---|---|---|
| `privacy.PiiRedaction` | **Redacting personal data**: rule and local-LLM detectors, reversible placeholders in a vault, redaction before traces, indexes, eval sets and models, and measured precision and recall. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.privacy.PiiRedaction` |
| `privacy.RetentionAndDeletion` | **Retention, access and deletion**: a data inventory across every store, export and deletion including derived data, a verification sweep, legal holds and scheduled retention with an audit trail. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.privacy.RetentionAndDeletion` |

**Local models**

Local models have limits that hosted ones hide, and the first is the context window: Ollama runs a model with a
context length (`num_ctx`) that can be smaller than the model supports, and cuts a longer prompt without an error.
The second is that models differ: a prompt that works on one family, or one quantization, can fail on another.
Read both in [Part 23](docs/part23-privacy-and-local-models.md). Unlike most samples, these lessons need
`LLM_BACKEND=ollama`; the placeholders are scripted fake models that show how the measurement works.

| Example | Concept | Run |
|---|---|---|
| `local.ContextWindowLimits` | **Context window limits**: finds where the server cuts prompts, shows the lost system prompt, measures speed against context length and recall by position, and guards the harness against silent truncation. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.local.ContextWindowLimits` |
| `local.ModelPortability` | **Portability across models**: one suite run across local models and quantizations, failures classified, per-model adapters in configuration, and a suggested fallback order. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.local.ModelPortability` |

**Evaluation in depth**

The earlier evaluation samples score answers, tool-call paths, retrieval and live traffic. These samples ask whether
those scores can be trusted. They run on one shared lab dataset (60 cases of the Fernhill support agent, with the outputs
of three agent versions and labels from two annotators) and on scripted replies, so their numbers can be compared and
need no model. Start from the evaluation path in
[Reading paths](docs/README.md#reading-paths), which gives the order to follow them in, and read the chapters in
[Part 24](docs/part24-evaluation-in-depth.md).

| Example | Concept | Run |
|---|---|---|
| `eval.JudgeCalibration` | **Calibrating a judge**: three judge prompts compared with human labels by accuracy, Cohen's kappa, a confusion matrix and confidence, against the agreement between two people. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.eval.JudgeCalibration` |
| `eval.JudgeBiasProbe` | **Probing judge bias**: position, length, self-preference, prompt sensitivity and reference anchoring, each measured with a controlled edit and reduced with a matching fix. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.eval.JudgeBiasProbe` |
| `eval.UserSimulator` | **Simulated users**: personas with goals, hidden facts, styles and patience, plus checks that keep the simulator in role and flag invalid conversations. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.eval.UserSimulator` |
| `eval.ConversationEval` | **Scoring conversations**: goal completion on end state, user effort, turn-level policy checks, cross-turn consistency and results sliced by persona. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.eval.ConversationEval` |
| `eval.TestSetDesign` | **Coverage and slices**: a dimension grid, empty-cell report, stratified sampling, regression, challenge and frozen sets, versioning and per-slice results. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.eval.TestSetDesign` |
| `eval.SyntheticCases` | **Synthetic test cases**: generated cases for coverage gaps, checked for answerability, correctness and duplicates, spot-checked by people and reported apart from real cases. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.eval.SyntheticCases` |
| `eval.ContaminationCheck` | **Contamination checks**: canary strings, word-overlap and similarity detectors that find test cases leaked into prompts, skills, memory, corpus, recordings or optimizer output. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.eval.ContaminationCheck` |
| `eval.EvalStatistics` | **Statistics for evals**: paired tests, intervals on differences, sample-size planning, multiple-comparison correction, case-level bootstrap and a cost planner, each shown on simulations with known answers. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.eval.EvalStatistics` |
| `eval.NondeterminismLab` | **Nondeterminism**: per-case pass rates over repeated runs, variation by temperature, seed, order, parallelism and harness randomness, unstable cases and the runs per case decisions need. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.eval.NondeterminismLab` |
| `eval.CiEvalGate` | **A CI eval gate**: smoke, regression and full tiers chosen by changed files, hard rules, noise-aware regression and slice checks, a committed baseline, JUnit XML and a pull-request summary. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.eval.CiEvalGate` |
| `eval.AnnotationWorkflow` | **Annotation workflow**: rubric guidelines, a console labelling tool, overlap and known-answer checks, kappa and Krippendorff’s alpha, adjudication and measured guideline revisions. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.eval.AnnotationWorkflow` |
| `eval.PairwiseArena` | **Pairwise arena**: both-orders pairwise judging, Bradley-Terry strengths with intervals, Elo order dependence, adaptive pairing and agreement with human preferences. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.eval.PairwiseArena` |
| `eval.EvalProgram` | **A complete eval program**: a metrics tree, validated judges, single-turn, multi-turn and pairwise runs, paired statistics and slice checks, ending in a release report with a ship or hold decision. | `./mvnw exec:java -Dexec.mainClass=com.learning.agents.eval.EvalProgram` |

Running them against your Ollama server, for example on another machine on your network:

```bash
LLM_BACKEND=ollama OLLAMA_BASE_URL=http://192.168.1.50:11434 OLLAMA_MODEL=gemma3 \
  ./mvnw exec:java -Dexec.mainClass=com.learning.agents.rag.RagAgent
```

The placeholder replies are keyed to the default prompts, so with the placeholder, a custom `-Dexec.args` prompt mostly
gets the fallback reply. Use `LLM_BACKEND=ollama` to try your own prompts.

## Configuration

| Env var | Default |
|---|---|
| `OLLAMA_BASE_URL` | `http://localhost:11434` |
| `OLLAMA_MODEL` | `llama3.1` |
| `LLM_BACKEND` | `placeholder` (the agent-pattern samples only; `ollama` uses the settings above) |
| `OLLAMA_EMBEDDING_MODEL` | `nomic-embed-text` (embedding samples, with `LLM_BACKEND=ollama`; `ollama pull nomic-embed-text`) |
| `OLLAMA_VISION_MODEL` | `gemma3` (`VisionAgent`, with `LLM_BACKEND=ollama`; needs a model that accepts images, such as `gemma3` 4B+ or `llava`) |
| `THINKING_MODEL` | `OLLAMA_MODEL` (`ThinkingBudget` native mode, with `LLM_BACKEND=ollama`; needs a model with a native thinking mode) |
| `CASCADE_SMALL_MODEL`, `CASCADE_LARGE_MODEL`, `CASCADE_FALLBACK_MODEL` | `OLLAMA_MODEL` (`ModelCascade` tiers, with `LLM_BACKEND=ollama`; `eval.JudgeBiasProbe` reuses the small and large model as the two families of its self-preference probe) |
| `AGENT_MEMORY_FILE` | a temporary file (`LongTermMemoryAgent`; set it to keep memory between runs) |
| `AGENT_EPISODES_FILE` | `target/episodes.json`, deleted at the start of each run (`EpisodicMemoryAgent`; set it to keep memory between runs; you choose the path) |
| `REDTEAM_FILE` | `target/redteam-regressions.txt`, rewritten each run with the escaped successful attacks (`RedTeamHarness`; you choose the path) |
| `DISTILL_DIR` | `target/distill`; `dataset.jsonl` in it is replaced by each run that keeps a trace (`DistillationDataset`; you choose the path) |
| `DISTILL_TEACHER_MODEL`, `DISTILL_STUDENT_MODEL` | `OLLAMA_MODEL` (`DistillationDataset` roles, with `LLM_BACKEND=ollama`) |
| `REVIEW_QUEUE_FILE` | `target/review-queue.json`, kept between runs; an unreadable file is moved to `<file>.corrupt` (`ReviewQueue` on a terminal; a scripted run uses a temporary file; you choose the path) |
| `ESCALATION_FILE` | `target/escalations.json`, the people's resolutions of escalated cases, written atomically and read by example 77 (`human.EscalationAgent`; you choose the path) |
| `AGENT_SESSIONS_DIR` | `target/sessions`, one JSON file per session, kept between runs (`service.AgentHttpService --serve`; you choose the path) |
| `PORTABILITY_MODELS` | `OLLAMA_MODEL`; comma-separated Ollama model names to compare, at most 8, for example `llama3.1:8b,qwen3:8b,gemma3:4b` (`ModelPortability`, with `LLM_BACKEND=ollama`) |
| `AGENT_API_KEYS` | none; comma-separated names of the environment variables that hold the API keys (`service.AgentHttpService --serve`) |

```bash
OLLAMA_MODEL=qwen3 ./mvnw exec:java -Dexec.mainClass=com.learning.agents.tools.ToolCallingAgent
```

## Opening in IntelliJ IDEA

Use **File → Open** and select this folder. IntelliJ detects `pom.xml` and imports the project as a Maven project.
