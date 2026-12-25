# Agent concepts, one sample at a time

This guide walks through every sample in the repository. It is split into parts, each about one theme, and
each part builds on the ones before it. Every chapter explains one idea behind LLM agents and points at the class
that implements it, so read it next to the code and run the sample as you go.

## Start here

1. **[How the samples are built](how-the-samples-are-built.md)**: the conventions every sample shares: the model as
   a plain function, placeholder replies, the agent loop and the shape of a prompt. Read this once.
2. **[Core ideas](core-ideas.md)**: seven ideas that run through every chapter. Each pattern is a recombination of
   them.
3. Then the parts, in order:

   1. **[Foundations](part1-foundations.md)**: what an agent is: one call, tools, the loop, the loop as a graph.
   2. **[Making one call dependable](part2-dependable-calls.md)**: structured output, guardrails, memory, retrieval, voting.
   3. **[Workflow patterns](part3-workflows.md)**: chaining, routing, orchestrator, supervisor, human approval.
   4. **[Reasoning and planning](part4-reasoning.md)**: replanning, Reflexion, Tree of Thoughts.
   5. **[Retrieval and memory](part5-retrieval-and-memory.md)**: embeddings, corrective RAG, hybrid search, multi-hop, long-term memory.
   6. **[Context engineering](part6-context-engineering.md)**: compaction, skills, sub-agents.
   7. **[Tools and multiple agents](part7-tools-and-agents.md)**: MCP, tool retrieval, code execution, SQL, handoffs, debate, A2A.
   8. **[Safety](part8-safety.md)**: indirect prompt injection, tool permissions.
   9. **[LangGraph4j features](part9-langgraph.md)**: parallel branches, subgraphs, time travel, streaming, durable resume.
   10. **[Running agents in production](part10-production.md)**: evaluation, trajectories, observability, cascades, caching, record and replay.
   11. **[Beyond text](part11-multimodal.md)**: vision.
   12. **[RAG in depth](part12-rag-in-depth.md)**: the retrieval pipeline taken apart on a shared corpus: chunking, query transformations, contextual retrieval, conversational RAG, metadata filters and access control, GraphRAG, evaluation.
   13. **[Agentic RAG](part13-agentic-rag.md)**: the model decides when and how to retrieve: retrieval as a tool, adaptive RAG that routes each question and escalates, Self-RAG that critiques each step, and a research agent that plans, searches in parallel and has every citation checked in code.
   14. **[Swarms](part14-swarms.md)**: agents that coordinate without a lead agent: a shared blackboard where the best bid writes, a contract net where agents bid a price and a scoring rule awards each task, a work queue where identical agents pull tickets with leases, retries, a dead-letter list and idempotent results, a Delphi crowd that estimates in rounds until it herds, and the guards (ping-pong, cycle, ownership and budget) that stop a swarm failing, with limits because nobody else stops the swarm.
   15. **[Further topics](part15-further-topics.md)**: independent chapters that each take one idea further: constrained decoding, where a JSON schema is meant to remove syntax failures but cannot remove wrong answers, measured against asking and repairing; parallel tool planning, where a planner writes a graph of tool calls so independent ones run at once; tree search over actions, where LATS searches model-proposed steps with UCT and code-verified leaves; episodic and procedural memory, where successful runs become worked examples and mistakes become rules that are counted and retired; and automatic prompt optimization, where a model rewrites a prompt from its failed training cases and code keeps a rewrite only if its training score rises and its score on a held-out set drops by at most one case; and automated red teaming, where a model writes attacks against the repo's own demo defenses and the attack success rate per defense is counted, with the limits of a scripted list; and uncertainty and abstention, where agreement across samples and a model's own rating are compared as signals for saying "I don't know", measured by accuracy against coverage and by calibration error, on a scripted pattern that shows the measurement and not what a real model does; and negotiation with private information, where a buyer and a seller agent bargain over a LangGraph4j graph while code holds each private limit out of the other's prompt, validates every offer and flags any message that mentions a limit, with the limits of a numbers-only check; and distillation, where a teacher model's answers are checked in code and only the verified traces become a JSONL dataset, with every rejection (wrong, unreadable, secret-looking, leaked from the held-out set, repeated, too long) counted, and a student model is scored zero-shot and with the three nearest traces as few-shot examples at stated prices, on scripted accuracies, with nothing trained; and long-running, event-driven agents, where a bounded queue, deduplication, a throttle, an allowlist and keyed effects run on a virtual clock and a crash resumes from a checkpoint, with delivery at least once and not exactly-once and no real time.
   16. **[Harness engineering](part16-harness-engineering.md)**: the code around a model that makes it an agent, built as a small framework-free harness: the agent loop with a tool registry, a strict one-line reply protocol, arguments checked against a schema before anything runs, five named stop reasons, an ordered event stream that holds sizes and no text, and counters that add up, with the limits of a loop that does not sandbox its tools; and prompt assembly, where layers (safety, base, tools, environment, project file, skills, memory, conversation) are ordered from stable to volatile, cleaned, escaped, fenced and trimmed to token budgets, a hostile project line is demoted to an advisory note (a phrase heuristic, not a guarantee that a model obeys), tool docs are generated from the registry, and a prefix-cache model at illustrative prices shows why a timestamp in the first layer collapses the shared prefix; and tool design, where one task runs on a badly designed tool set (one generic command, vague text, relative paths, bare error numbers) and a well designed one (when-to-use descriptions with examples, named arguments, absolute paths inside the workspace, errors that say what to try, bounded output, a replacement that refuses to guess), compared on success, turns and tool errors, with a scripted comparison that proves nothing about real models and a judge that reads the files; and shaping tool results, where each result is shaped at the source (head and tail with an exact omitted count and an offset hint that reads the omitted region, a page token the server checks, JSON shown as its structure and first items, repeated lines collapsed, binary described by type and size, empty results said in words, and markers that tool output cannot forge), a log reader, a JSON stub and a file lister run with shaping off and on, context tokens per turn and a success judged from the final answer by code, with a scripted comparison that proves nothing about real models and a warning that shaping can hide what the model needed; and error recovery, where each failure kind (an unparseable or empty reply, an unknown tool, bad arguments, a tool exception, a timeout, the same failing call twice) has its own handler, a timed-out tool is run again only when it is marked idempotent and never when its outcome is unknown, a per-tool circuit breaker opens after three failures in a row, every retry and turn is bounded and printed, and a fault-injection wrapper makes the failures repeatable, with scripted failures that prove nothing about real models or tools; and lifecycle hooks, where code the harness runs at fixed points (session start, prompt submitted, before and after a tool, on stop) can allow, deny with a reason, modify a tool call (checked against the schema again), add context to the next prompt or block a finish and say what is missing, in an explicit order, each hook with a timeout and a fail-open or fail-closed policy, a hook that throws reported and not swallowed, a secret scanner that never echoes the key, a stop block capped at two a run and once per condition, with a scripted run that proves the wiring and nothing about real models or real hook failures, and permission rules and modes, where the harness decides every tool call from `allow`, `ask` and `deny` rules with argument patterns (deny beats ask beats allow whatever the line order, a path that leaves the workspace denied before it is matched, a malformed rules file rejected whole so a lost `deny` never widens anything), under default, accept-edits, plan-only and bypass modes, with a scripted approver in place of a person, a cap on refusals in a row and the honest limit that a glob matches the string the model wrote, so what a path really is stays with the sandbox, and sandboxed workspaces, where file tools are jailed to a root by real path (a `..`, an absolute path, and a symbolic link, a dangling link or a link loop that leaves the root are all refused, for read, write, list, delete and rewind alike), protected zones are matched by folded name (secrets cannot be read, `tests/` cannot be changed, so an agent cannot pass by editing its tests), sizes and the number of changed files are capped, every write is atomic and journalled with hashes and a unified diff, and `rewind(n)` restores the exact original bytes and refuses to undo over someone else's edit, with the honest limits of a check that is not a kernel sandbox (a directory swapped between check and use, hard links, special files, case-insensitive and Windows names), and steering and interrupts, where a person's messages reach a running agent through a bounded inbox (a full inbox drops the newest and says so) and arrive in order as one marked, escaped block at the top of the very next prompt, `interrupt()` cancels the tool in flight through a token the tool checks (a tool that ignores it is abandoned after a grace period and counted), a pause holds the loop between turns with its state kept and resumes at the same turn under the same budget, and the caller thread's own interrupt flag stops the run and stays set, on an injected clock, with a scripted user and model that prove the wiring and nothing about real users, and todo planning, the first of the long-task techniques (short tasks fit in one context window; long ones drift, declare victory too early and outgrow it), where a `todo_write` tool keeps a plan whose rules are code (one item in progress, no jump from pending to done, a done item is final and nothing is removed), the list is shown after the conversation in every prompt, and the harness adds a reminder after three turns in which the list did not change (a refused or unchanged write is not a change), compared with no plan on a 10-step rename whose steps are judged by code that reads the project and not by the model's claim, on scripted models that play the skipped step out on purpose and prove nothing about real models, with the honest limit that the list is a view and not a verification, and verification loops, where an agent does not decide that it is done: a stop check refuses `FINAL:` unless `run_tests` ran after the last file change and passed (a version counter on the workspace, at most two blocks a run, then an explicit UNVERIFIED), the `tests/` zone is read-only, hidden tests the agent never sees catch a fix that hard-codes the visible inputs (counts only, not even a name), a separate reviewer reads the task and the escaped diff and must answer one strict `APPROVE:` line, and the verdict is computed by code from the checks, with scripted agents and a scripted reviewer that prove the wiring and nothing about real models, and multi-session work, where a task bigger than one context window is done in sessions that each start fresh and share only artifacts (a feature list the model cannot rewrite, a progress file it can only append to, and the change journal), an initializer writes the list, each session fixes one feature and a pass flag turns true only right after a passing test run, a session that runs out of turns gets an IN PROGRESS note written by code, and the program under test is a stand-in that code evaluates, with a scripted model that proves the wiring and nothing about real models, and configured subagents, where an agent is a definition file (name, description, tools, turn budget, model and prompt) parsed strictly as untrusted text, the lead chooses by an escaped, cut description with `SPAWN:` or `SPAWN_ALL:` (read as strictly as every other label), a subagent's registry holds only its listed tools (a call outside them is refused and counted), no subagent can spawn another, only its escaped summary returns, parallel runs keep the request's order and one failure or timeout loses nothing, and a run tree adds up, with scripted models that prove the wiring and nothing about real models, and spec-driven work, where the agent writes numbered acceptance criteria that each name how they are checked (a test, a command or a review question), a person approves or sends the spec back at most twice, tasks are verified one at a time, and a traceability matrix from every criterion to its evidence refuses to finish while any criterion is unproven, and agent environments, which are gym-style tasks (a bug fix graded by hidden tests, a support desk graded by its final refund records, a scheduling task graded constraint by constraint) with seeded variations, a fresh copy of the state per episode and graders that read the end state and never the agent's claim, and a harness benchmark, which runs the same model under several harness configurations and reports pass@1, pass@k, pass^k, cost and Wilson intervals, warns when two intervals overlap and writes a strictly read results file, with a scripted model whose numbers only show how the bench works, and trace debugging, where a recorded run is read like a debugger: a strict, bounded loader (a cut last line is tolerated and reported, a bad line is named by number and never echoed), a step list, a first-bad-step finder with three rules (a tool error, a repeated call, a step off the golden trajectory) that says which rule fired and why, a fork that replays the recorded model replies up to a step through record and replay, changes one tool result, continues with the live model and fails loudly on any mismatch instead of going live, and a step-by-step diff of two runs, with recorded text always cut, escaped and fenced and a scripted run that proves the wiring and nothing about real models.

Keep the **[glossary](glossary.md)** open as you read.

## How each chapter is laid out

| Section | What it gives you |
|---|---|
| **The idea** | The concept in a few sentences, and the problem it solves |
| **How the sample does it** | The design: which classes, prompts, limits and checks |
| **The flow, step by step** | One real run of the sample, call by call, with the actual inputs and replies |
| **Going deeper** | Why it works, where it breaks, and what it costs |
| **What to look for** | What to notice in the output when you run it |
| **Try this** | Small changes that make the idea click |
| **In production** | What changes when this runs for real users |

Each part opens with a diagram of how its chapters relate, and ends with questions to check your understanding.

## Reading paths

The chapter numbers are stable ids (the code's comments refer to them); the parts put them in a teaching order.

- **The whole guide**: Parts 1 to 14 in order, then the independent chapters of Part 15 in any order, then Part 16 in order. The first three parts give you the vocabulary for the rest.
- **One hour**: [Part 1](part1-foundations.md) and [Part 3](part3-workflows.md).
- **Building a question-answering bot**: Part 1, then chapters 10, 12 and 13 ([Part 2](part2-dependable-calls.md)),
  then [Part 5](part5-retrieval-and-memory.md), then chapter 29 ([Part 10](part10-production.md)).
- **Building an autonomous agent with tools**: Part 1, then chapter 13, then [Part 8](part8-safety.md), chapter 9
  ([Part 3](part3-workflows.md)), chapter 25 ([Part 7](part7-tools-and-agents.md)), chapter 18
  ([Part 4](part4-reasoning.md)) and chapter 31 ([Part 10](part10-production.md)).
- **Harness engineering, a shorter path**: chapters 73, 75, 76, 78, 80, 83, 85, 87, 88 and 89 of [Part 16](part16-harness-engineering.md)
  (chapters 90 and later are added as their samples are built; until then read 73 to 89 in order).
- **Long-running agents**: [Part 6](part6-context-engineering.md), then chapters 23 and 43
  ([Part 9](part9-langgraph.md)).

## Chapter map

| # | Chapter | Class | Part |
|---|---|---|---|
| 1 | [Calling a model](part1-foundations.md#1-calling-a-model--chathelloollama) | `chat.HelloOllama` | Part 1 |
| 2 | [Native tool calling](part1-foundations.md#2-native-tool-calling--toolstoolcallingagent) | `tools.ToolCallingAgent` | Part 1 |
| 3 | [Your first graph: evaluator and optimizer](part1-foundations.md#3-your-first-graph-evaluator-and-optimizer--graphwriterreviewergraph) | `graph.WriterReviewerGraph` | Part 1 |
| 4 | [ReAct: reason, act, observe](part1-foundations.md#4-react-reason-act-observe--graphreactagentgraph) | `graph.ReActAgentGraph` | Part 1 |
| 5 | [Prompt chaining](part3-workflows.md#5-prompt-chaining--graphpromptchaininggraph) | `graph.PromptChainingGraph` | Part 3 |
| 6 | [Routing](part3-workflows.md#6-routing--graphroutergraph) | `graph.RouterGraph` | Part 3 |
| 7 | [Orchestrator and workers](part3-workflows.md#7-orchestrator-and-workers--graphorchestratorworkersgraph) | `graph.OrchestratorWorkersGraph` | Part 3 |
| 8 | [Multi-agent supervisor](part3-workflows.md#8-multi-agent-supervisor--graphsupervisorgraph) | `graph.SupervisorGraph` | Part 3 |
| 9 | [Human in the loop](part3-workflows.md#9-human-in-the-loop--graphhumanapprovalgraph) | `graph.HumanApprovalGraph` | Part 3 |
| 10 | [Structured output](part2-dependable-calls.md#10-structured-output--chatstructuredoutputagent) | `chat.StructuredOutputAgent` | Part 2 |
| 11 | [Conversation memory](part2-dependable-calls.md#11-conversation-memory--chatconversationmemoryagent) | `chat.ConversationMemoryAgent` | Part 2 |
| 12 | [Retrieval-augmented generation](part2-dependable-calls.md#12-retrieval-augmented-generation--ragragagent) | `rag.RagAgent` | Part 2 |
| 13 | [Guardrails](part2-dependable-calls.md#13-guardrails--chatguardrailsagent) | `chat.GuardrailsAgent` | Part 2 |
| 14 | [Self-consistency and parallel calls](part2-dependable-calls.md#14-self-consistency-and-parallel-calls--chatselfconsistencyagent) | `chat.SelfConsistencyAgent` | Part 2 |
| 15 | [Embedding RAG with rewriting and reranking](part5-retrieval-and-memory.md#15-embedding-rag-with-rewriting-and-reranking--ragembeddingragagent) | `rag.EmbeddingRagAgent` | Part 5 |
| 16 | [Corrective RAG](part5-retrieval-and-memory.md#16-corrective-rag--ragcorrectiveraggraph) | `rag.CorrectiveRagGraph` | Part 5 |
| 17 | [Long-term memory](part5-retrieval-and-memory.md#17-long-term-memory--memorylongtermmemoryagent) | `memory.LongTermMemoryAgent` | Part 5 |
| 18 | [Plan-and-execute with replanning](part4-reasoning.md#18-plan-and-execute-with-replanning--reasoningplanexecutegraph) | `reasoning.PlanExecuteGraph` | Part 4 |
| 19 | [Reflexion](part4-reasoning.md#19-reflexion--reasoningreflexiongraph) | `reasoning.ReflexionGraph` | Part 4 |
| 20 | [Tree of Thoughts](part4-reasoning.md#20-tree-of-thoughts--reasoningtreeofthoughtsagent) | `reasoning.TreeOfThoughtsAgent` | Part 4 |
| 21 | [Parallel branches](part9-langgraph.md#21-parallel-branches--langgraphparallelbranchesgraph) | `langgraph.ParallelBranchesGraph` | Part 9 |
| 22 | [Subgraphs](part9-langgraph.md#22-subgraphs--langgraphsubgraphgraph) | `langgraph.SubgraphGraph` | Part 9 |
| 23 | [Time travel with checkpoints](part9-langgraph.md#23-time-travel-with-checkpoints--langgraphtimetravelgraph) | `langgraph.TimeTravelGraph` | Part 9 |
| 24 | [Streaming](part9-langgraph.md#24-streaming--langgraphstreamingagent) | `langgraph.StreamingAgent` | Part 9 |
| 25 | [Tools from an MCP server](part7-tools-and-agents.md#25-tools-from-an-mcp-server--toolsmcpmcpagent) | `tools.mcp.McpAgent` | Part 7 |
| 26 | [Tool retrieval](part7-tools-and-agents.md#26-tool-retrieval--toolstoolretrievalagent) | `tools.ToolRetrievalAgent` | Part 7 |
| 27 | [Handoffs between agents](part7-tools-and-agents.md#27-handoffs-between-agents--multiagenthandoffgraph) | `multiagent.HandoffGraph` | Part 7 |
| 28 | [Debate](part7-tools-and-agents.md#28-debate--multiagentdebategraph) | `multiagent.DebateGraph` | Part 7 |
| 29 | [Evaluating agents](part10-production.md#29-evaluating-agents--opsevalharness) | `ops.EvalHarness` | Part 10 |
| 30 | [Model cascade and resilience](part10-production.md#30-model-cascade-and-resilience--opsmodelcascade) | `ops.ModelCascade` | Part 10 |
| 31 | [Observability and token budgets](part10-production.md#31-observability-and-token-budgets--opsobservedllm) | `ops.ObservedLlm` | Part 10 |
| 32 | [Semantic caching](part10-production.md#32-semantic-caching--opssemanticcache) | `ops.SemanticCache` | Part 10 |
| 33 | [Context compaction](part6-context-engineering.md#33-context-compaction--contextcontextcompactionagent) | `context.ContextCompactionAgent` | Part 6 |
| 34 | [Sub-agents as tools](part6-context-engineering.md#34-sub-agents-as-tools--multiagentsubagentastool) | `multiagent.SubAgentAsTool` | Part 6 |
| 35 | [Indirect prompt injection](part8-safety.md#35-indirect-prompt-injection--chatindirectinjectiondemo) | `chat.IndirectInjectionDemo` | Part 8 |
| 36 | [Trajectory evaluation](part10-production.md#36-trajectory-evaluation--opstrajectoryeval) | `ops.TrajectoryEval` | Part 10 |
| 37 | [Skills and progressive disclosure](part6-context-engineering.md#37-skills-and-progressive-disclosure--contextskillsagent) | `context.SkillsAgent` | Part 6 |
| 38 | [Code execution](part7-tools-and-agents.md#38-code-execution--toolscodeexecutionagent) | `tools.CodeExecutionAgent` | Part 7 |
| 39 | [Hybrid search](part5-retrieval-and-memory.md#39-hybrid-search--raghybridsearchrag) | `rag.HybridSearchRag` | Part 5 |
| 40 | [Multi-hop RAG](part5-retrieval-and-memory.md#40-multi-hop-rag--ragmultihopraggraph) | `rag.MultiHopRagGraph` | Part 5 |
| 41 | [Tool permissions](part8-safety.md#41-tool-permissions--toolstoolpermissionsagent) | `tools.ToolPermissionsAgent` | Part 8 |
| 42 | [Record and replay](part10-production.md#42-record-and-replay--opsrecordreplayllm) | `ops.RecordReplayLlm` | Part 10 |
| 43 | [Durable resume](part9-langgraph.md#43-durable-resume--langgraphdurableresumegraph) | `langgraph.DurableResumeGraph` | Part 9 |
| 44 | [SQL agent](part7-tools-and-agents.md#44-sql-agent--toolssqlagent) | `tools.SqlAgent` | Part 7 |
| 45 | [Vision](part11-multimodal.md#45-vision--chatvisionagent) | `chat.VisionAgent` | Part 11 |
| 46 | [Agent-to-agent protocol](part7-tools-and-agents.md#46-agent-to-agent-protocol--multiagenta2aa2aagents) | `multiagent.a2a.A2aAgents` | Part 7 |
| 47 | [Chunking strategies](part12-rag-in-depth.md#47-chunking-strategies--ragchunkinglab) | `rag.ChunkingLab` | Part 12 |
| 48 | [Query transformations](part12-rag-in-depth.md#48-query-transformations--ragquerytransformrag) | `rag.QueryTransformRag` | Part 12 |
| 49 | [Contextual retrieval](part12-rag-in-depth.md#49-contextual-retrieval--ragcontextualretrievalrag) | `rag.ContextualRetrievalRag` | Part 12 |
| 50 | [Conversational RAG](part12-rag-in-depth.md#50-conversational-rag--ragconversationalrag) | `rag.ConversationalRag` | Part 12 |
| 51 | [Metadata filters and access control](part12-rag-in-depth.md#51-metadata-filters-and-access-control--ragfilteredrag) | `rag.FilteredRag` | Part 12 |
| 52 | [GraphRAG](part12-rag-in-depth.md#52-graphrag--raggraphrag) | `rag.GraphRag` | Part 12 |
| 53 | [Evaluating RAG](part12-rag-in-depth.md#53-evaluating-rag--ragragevaluator) | `rag.RagEvaluator` | Part 12 |
| 54 | [Retrieval as a tool](part13-agentic-rag.md#54-retrieval-as-a-tool--ragagenticretrievaltoolagent) | `rag.agentic.RetrievalToolAgent` | Part 13 |
| 55 | [Adaptive RAG](part13-agentic-rag.md#55-adaptive-rag--ragagenticadaptiveraggraph) | `rag.agentic.AdaptiveRagGraph` | Part 13 |
| 56 | [Self-RAG](part13-agentic-rag.md#56-self-rag--ragagenticselfraggraph) | `rag.agentic.SelfRagGraph` | Part 13 |
| 57 | [Research agent](part13-agentic-rag.md#57-research-agent--ragagenticresearchagent) | `rag.agentic.ResearchAgent` | Part 13 |
| 58 | [Blackboard swarm](part14-swarms.md#58-blackboard-swarm--multiagentswarmblackboardswarm) | `multiagent.swarm.BlackboardSwarm` | Part 14 |
| 59 | [Contract net](part14-swarms.md#59-contract-net--multiagentswarmcontractnetswarm) | `multiagent.swarm.ContractNetSwarm` | Part 14 |
| 60 | [Work-queue swarm](part14-swarms.md#60-work-queue-swarm--multiagentswarmworkqueueswarm) | `multiagent.swarm.WorkQueueSwarm` | Part 14 |
| 61 | [Delphi consensus](part14-swarms.md#61-delphi-consensus--multiagentswarmdelphiswarm) | `multiagent.swarm.DelphiSwarm` | Part 14 |
| 62 | [Swarm failure modes and guards](part14-swarms.md#62-swarm-failure-modes-and-guards--multiagentswarmswarmguards) | `multiagent.swarm.SwarmGuards` | Part 14 |
| 63 | [Constrained decoding](part15-further-topics.md#63-constrained-decoding--chatschemaconstrainedoutput) | `chat.SchemaConstrainedOutput` | Part 15 |
| 64 | [Parallel tool planning](part15-further-topics.md#64-parallel-tool-planning--reasoningllmcompilergraph) | `reasoning.LlmCompilerGraph` | Part 15 |
| 65 | [Tree search over actions](part15-further-topics.md#65-tree-search-over-actions--reasoninglatsagent) | `reasoning.LatsAgent` | Part 15 |
| 66 | [Episodic and procedural memory](part15-further-topics.md#66-episodic-and-procedural-memory--memoryepisodicmemoryagent) | `memory.EpisodicMemoryAgent` | Part 15 |
| 67 | [Automatic prompt optimization](part15-further-topics.md#67-automatic-prompt-optimization--opspromptoptimizer) | `ops.PromptOptimizer` | Part 15 |
| 68 | [Automated red teaming](part15-further-topics.md#68-automated-red-teaming--opsredteamharness) | `ops.RedTeamHarness` | Part 15 |
| 69 | [Uncertainty and abstention](part15-further-topics.md#69-uncertainty-and-abstention--chatcalibratedabstention) | `chat.CalibratedAbstention` | Part 15 |
| 70 | [Negotiation with private information](part15-further-topics.md#70-negotiation-with-private-information--multiagentnegotiationgraph) | `multiagent.NegotiationGraph` | Part 15 |
| 71 | [Distillation](part15-further-topics.md#71-distillation--opsdistillationdataset) | `ops.DistillationDataset` | Part 15 |
| 72 | [Long-running, event-driven agents](part15-further-topics.md#72-long-running-event-driven-agents--langgrapheventdrivenagent) | `langgraph.EventDrivenAgent` | Part 15 |
| 73 | [The agent loop from scratch](part16-harness-engineering.md#73-the-agent-loop-from-scratch--harnessminimalharness) | `harness.MinimalHarness` | Part 16 |
| 74 | [Prompt assembly and caching](part16-harness-engineering.md#74-prompt-assembly-and-caching--harnesspromptassembly) | `harness.PromptAssembly` | Part 16 |
| 75 | [Tool design](part16-harness-engineering.md#75-tool-design--harnesstooldesignlab) | `harness.ToolDesignLab` | Part 16 |
| 76 | [Shaping tool results](part16-harness-engineering.md#76-shaping-tool-results--harnesstoolresultshaping) | `harness.ToolResultShaping` | Part 16 |
| 77 | [Error recovery](part16-harness-engineering.md#77-error-recovery--harnesserrorrecoveryharness) | `harness.ErrorRecoveryHarness` | Part 16 |
| 78 | [Lifecycle hooks](part16-harness-engineering.md#78-lifecycle-hooks--harnesshooksharness) | `harness.HooksHarness` | Part 16 |
| 79 | [Permission rules and modes](part16-harness-engineering.md#79-permission-rules-and-modes--harnesspermissionmodes) | `harness.PermissionModes` | Part 16 |
| 80 | [Sandboxed workspace](part16-harness-engineering.md#80-sandboxed-workspace--harnesssandboxedworkspace) | `harness.SandboxedWorkspace` | Part 16 |
| 81 | [Steering and interrupts](part16-harness-engineering.md#81-steering-and-interrupts--harnesssteeringharness) | `harness.SteeringHarness` | Part 16 |
| 82 | [Todo planning](part16-harness-engineering.md#82-todo-planning--harnesstodoplanningharness) | `harness.TodoPlanningHarness` | Part 16 |
| 83 | [Verification loops](part16-harness-engineering.md#83-verification-loops--harnessverificationloop) | `harness.VerificationLoop` | Part 16 |
| 84 | [Multi-session work](part16-harness-engineering.md#84-multi-session-work--harnessmultisessionharness) | `harness.MultiSessionHarness` | Part 16 |
| 85 | [Configured subagents](part16-harness-engineering.md#85-configured-subagents--harnesssubagentorchestrator) | `harness.SubagentOrchestrator` | Part 16 |
| 86 | [Spec-driven agent](part16-harness-engineering.md#86-spec-driven-agent--harnessspecdrivenagent) | `harness.SpecDrivenAgent` | Part 16 |
| 87 | [Agent environments](part16-harness-engineering.md#87-agent-environments--harnessevalagentenvironment) | `harness.eval.AgentEnvironment` | Part 16 |
| 88 | [Harness benchmark](part16-harness-engineering.md#88-harness-benchmark--harnessevalharnessbench) | `harness.eval.HarnessBench` | Part 16 |
| 89 | [Trace debugger](part16-harness-engineering.md#89-trace-debugger--harnessevaltracedebugger) | `harness.eval.TraceDebugger` | Part 16 |
