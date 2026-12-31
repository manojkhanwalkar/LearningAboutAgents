# Agent concepts, one sample at a time

This guide walks through the samples in the repository: 131 chapters in 24 parts, each part about one theme.
Every chapter explains one idea behind LLM agents and points at the class that implements it, so read it next to the
code and run the sample as you go.

**Jump to:** [start here](#start-here) · [parts](#the-parts) · [reading paths](#reading-paths) ·
[chapter map](#chapter-map) · [glossary](glossary.md)

## Start here

1. **[How the samples are built](how-the-samples-are-built.md)**: the conventions the samples share: the model as
   a plain function, placeholder replies, the agent loop and the shape of a prompt. Read this once.
2. **[Core ideas](core-ideas.md)**: seven ideas that run through the chapters.
3. Then [the parts](#the-parts) in order, or one of the [reading paths](#reading-paths).

Keep the **[glossary](glossary.md)** open as you read.

## The parts

Each part opens with a diagram or short overview of its chapters and ends with "Check yourself" questions.

### A. Foundations and patterns

| Part | What it covers |
|---|---|
| [1. Foundations](part1-foundations.md) | What an agent is: one call, tools, the loop, the loop as a graph. |
| [2. Making one call dependable](part2-dependable-calls.md) | Structured output, guardrails, memory, retrieval, voting. |
| [3. Workflow patterns](part3-workflows.md) | Chaining, routing, orchestrator, supervisor, human approval. |
| [4. Reasoning and planning](part4-reasoning.md) | Replanning, Reflexion, Tree of Thoughts, thinking budgets. |

### B. Knowledge, context, tools and safety

| Part | What it covers |
|---|---|
| [5. Retrieval and memory](part5-retrieval-and-memory.md) | Embeddings, corrective, hybrid and multi-hop RAG, long-term memory and consolidation. |
| [6. Context engineering](part6-context-engineering.md) | Compaction, skills, sub-agents. |
| [7. Tools and multiple agents](part7-tools-and-agents.md) | MCP, tool retrieval, code execution, SQL, handoffs, debate, A2A. |
| [8. Safety](part8-safety.md) | Indirect prompt injection and tool permissions. |
| [9. LangGraph4j features](part9-langgraph.md) | Parallel branches, subgraphs, time travel, streaming, durable resume. |

### C. Production and images

| Part | What it covers |
|---|---|
| [10. Running agents in production](part10-production.md) | Evaluation, trajectories, observability, cascades, caching, record and replay. |
| [11. Beyond text](part11-multimodal.md) | Vision, scored against values the code knows. |

### D. Retrieval and agents in depth

| Part | What it covers |
|---|---|
| [12. RAG in depth](part12-rag-in-depth.md) | The retrieval pipeline stage by stage on one shared corpus. |
| [13. Agentic RAG](part13-agentic-rag.md) | The model decides when and how to retrieve, within limits set in code. |
| [14. Swarms](part14-swarms.md) | Agents that coordinate with no lead agent, and the guards that stop them failing. |
| [15. Further topics](part15-further-topics.md) | Ten independent chapters, each taking one idea further. |

### E. Harness engineering

| Part | What it covers |
|---|---|
| [16. Harness engineering](part16-harness-engineering.md) | The code around a model that makes it an agent, built without a framework, then measured and improved. |

### F. Real systems and processes

| Part | What it covers |
|---|---|
| [17. Connecting to real systems](part17-real-systems.md) | OAuth, rate limits, idempotency and webhooks against local fake services. |
| [18. Processes and documents](part18-processes-and-documents.md) | Long-running workflows, sagas, document ingestion and a fresh index. |
| [19. People in the loop](part19-people-in-the-loop.md) | Review queues, escalation, and feedback turned into eval cases. |
| [20. Capstones](part20-capstones.md) | Three end-to-end workflows: the model reads, code decides what moves money. |
| [21. Beyond APIs: browsers and code](part21-browsers-and-code.md) | Browser agents and coding agents whose result is a pull request. |

### G. Serving, privacy and trust

| Part | What it covers |
|---|---|
| [22. Running agents for many users](part22-running-agents-for-many-users.md) | An agent API, tenants, safe rollouts, monitoring and incidents. |
| [23. Privacy and local models](part23-privacy-and-local-models.md) | Personal data, retention and deletion, context limits and model portability. |
| [24. Evaluation in depth](part24-evaluation-in-depth.md) | Whether your scores can be trusted: judges, test sets, statistics, CI gate, release decision. |

## How each chapter is laid out

Most chapters use these headings. Later chapters often add, rename or drop one.

| Section | What it gives you |
|---|---|
| **The idea** | The concept in a few sentences, and the problem it solves |
| **How the sample does it** | The design: which classes, prompts, limits and checks |
| **The flow, step by step** | One real run of the sample, call by call, with the actual inputs and replies |
| **Going deeper** | Why it works, where it breaks, and what it costs |
| **What to look for** | What to notice in the output when you run it |
| **Try this** | Small changes that make the idea click |
| **In production** | What changes when this runs for real users |

## Reading paths

Chapter numbers are stable ids (the code's comments refer to them); the parts put them in a teaching order, so a
path can jump between numbers.

### The whole guide

Parts 1 to 14 in order, then the independent chapters of [Part 15](part15-further-topics.md) in any order, then Parts 16 to 24 in order.
The first three parts give you the vocabulary for the rest.

### One hour

[Part 1](part1-foundations.md) and [Part 3](part3-workflows.md).

### Building a question-answering bot

1. [Part 1](part1-foundations.md).
2. Chapters [10](part2-dependable-calls.md#10-structured-output--chatstructuredoutputagent), [12](part2-dependable-calls.md#12-retrieval-augmented-generation--ragragagent), [13](part2-dependable-calls.md#13-guardrails--chatguardrailsagent) ([Part 2](part2-dependable-calls.md)).
3. [Part 5](part5-retrieval-and-memory.md).
4. Chapter [29](part10-production.md#29-evaluating-agents--opsevalharness) ([Part 10](part10-production.md)).

### Building an autonomous agent with tools

1. [Part 1](part1-foundations.md), then chapter [13](part2-dependable-calls.md#13-guardrails--chatguardrailsagent).
2. [Part 8](part8-safety.md), then chapter [9](part3-workflows.md#9-human-in-the-loop--graphhumanapprovalgraph) ([Part 3](part3-workflows.md)).
3. Chapter [25](part7-tools-and-agents.md#25-tools-from-an-mcp-server--toolsmcpmcpagent) ([Part 7](part7-tools-and-agents.md)), chapter [18](part4-reasoning.md#18-plan-and-execute-with-replanning--reasoningplanexecutegraph) ([Part 4](part4-reasoning.md)) and chapter [31](part10-production.md#31-observability-and-token-budgets--opsobservedllm) ([Part 10](part10-production.md)).

### Long-running agents

[Part 6](part6-context-engineering.md), then chapters [23](part9-langgraph.md#23-time-travel-with-checkpoints--langgraphtimetravelgraph), [43](part9-langgraph.md#43-durable-resume--langgraphdurableresumegraph) ([Part 9](part9-langgraph.md)).

### Harness engineering, a shorter path

Chapters [73](part16-harness-engineering.md#73-the-agent-loop-from-scratch--harnessminimalharness), [75](part16-harness-engineering.md#75-tool-design--harnesstooldesignlab), [76](part16-harness-engineering.md#76-shaping-tool-results--harnesstoolresultshaping), [78](part16-harness-engineering.md#78-lifecycle-hooks--harnesshooksharness), [80](part16-harness-engineering.md#80-sandboxed-workspace--harnesssandboxedworkspace), [83](part16-harness-engineering.md#83-verification-loops--harnessverificationloop), [85](part16-harness-engineering.md#85-configured-subagents--harnesssubagentorchestrator), [87](part16-harness-engineering.md#87-agent-environments--harnessevalagentenvironment), [88](part16-harness-engineering.md#88-harness-benchmark--harnessevalharnessbench), [89](part16-harness-engineering.md#89-trace-debugger--harnessevaltracedebugger), [90](part16-harness-engineering.md#90-self-improving-harness--harnessevalselfimprovingharness) ([Part 16](part16-harness-engineering.md)). For the whole subject, read 73 to 90 in order.

### Ship a support agent

1. Chapters [96](part17-real-systems.md#96-oauth-scopes-and-secrets--integrationsoauthtoolauth), [97](part17-real-systems.md#97-real-api-behaviour--integrationsresilientapiclient), [98](part17-real-systems.md#98-webhooks-and-schedules--integrationstriggeredagent) ([Part 17](part17-real-systems.md)).
2. Chapters [107](part19-people-in-the-loop.md#107-review-queues--humanreviewqueue), [108](part19-people-in-the-loop.md#108-escalation-and-handoff--humanescalationagent) ([Part 19](part19-people-in-the-loop.md)).
3. Chapter [93](part20-capstones.md#93-support-ticket-resolver--capstonesupportresolver) ([Part 20](part20-capstones.md)).
4. Chapters [110](part22-running-agents-for-many-users.md#110-serving-an-agent-over-http--serviceagenthttpservice), [113](part22-running-agents-for-many-users.md#113-online-evaluation-and-drift--monitoringonlineevaluator) ([Part 22](part22-running-agents-for-many-users.md)).
5. Chapter [115](part23-privacy-and-local-models.md#115-redacting-personal-data--privacypiiredaction) ([Part 23](part23-privacy-and-local-models.md)).

### Evaluation

1. Chapters [29](part10-production.md#29-evaluating-agents--opsevalharness), [36](part10-production.md#36-trajectory-evaluation--opstrajectoryeval), [42](part10-production.md#42-record-and-replay--opsrecordreplayllm) ([Part 10](part10-production.md)) and [53](part12-rag-in-depth.md#53-evaluating-rag--ragragevaluator) ([Part 12](part12-rag-in-depth.md)).
2. Chapters [69](part15-further-topics.md#69-uncertainty-and-abstention--chatcalibratedabstention), [67](part15-further-topics.md#67-automatic-prompt-optimization--opspromptoptimizer), [68](part15-further-topics.md#68-automated-red-teaming--opsredteamharness) ([Part 15](part15-further-topics.md)).
3. Chapters [83](part16-harness-engineering.md#83-verification-loops--harnessverificationloop), [87](part16-harness-engineering.md#87-agent-environments--harnessevalagentenvironment), [88](part16-harness-engineering.md#88-harness-benchmark--harnessevalharnessbench), [89](part16-harness-engineering.md#89-trace-debugger--harnessevaltracedebugger), [90](part16-harness-engineering.md#90-self-improving-harness--harnessevalselfimprovingharness) ([Part 16](part16-harness-engineering.md)).
4. Chapter [109](part19-people-in-the-loop.md#109-feedback-into-evals--humanfeedbacktoevals) ([Part 19](part19-people-in-the-loop.md)) and chapters [112](part22-running-agents-for-many-users.md#112-versioned-configs-and-safe-rollouts--serviceconfigrollout), [113](part22-running-agents-for-many-users.md#113-online-evaluation-and-drift--monitoringonlineevaluator) ([Part 22](part22-running-agents-for-many-users.md)).
5. [Part 24](part24-evaluation-in-depth.md), following its [five study stages](part24-evaluation-in-depth.md#study-stages).

## Chapter map

The chapters are listed by part, in each part's reading order. To look one up by number, use the
[list in number order](agent-concepts.md).

### Part 1: Foundations

| # | Chapter | Class |
|---|---|---|
| 1 | [Calling a model](part1-foundations.md#1-calling-a-model--chathelloollama) | `chat.HelloOllama` |
| 2 | [Native tool calling](part1-foundations.md#2-native-tool-calling--toolstoolcallingagent) | `tools.ToolCallingAgent` |
| 4 | [ReAct: reason, act, observe](part1-foundations.md#4-react-reason-act-observe--graphreactagentgraph) | `graph.ReActAgentGraph` |
| 3 | [Your first graph: evaluator and optimizer](part1-foundations.md#3-your-first-graph-evaluator-and-optimizer--graphwriterreviewergraph) | `graph.WriterReviewerGraph` |

### Part 2: Making one call dependable

| # | Chapter | Class |
|---|---|---|
| 10 | [Structured output](part2-dependable-calls.md#10-structured-output--chatstructuredoutputagent) | `chat.StructuredOutputAgent` |
| 13 | [Guardrails](part2-dependable-calls.md#13-guardrails--chatguardrailsagent) | `chat.GuardrailsAgent` |
| 11 | [Conversation memory](part2-dependable-calls.md#11-conversation-memory--chatconversationmemoryagent) | `chat.ConversationMemoryAgent` |
| 12 | [Retrieval-augmented generation](part2-dependable-calls.md#12-retrieval-augmented-generation--ragragagent) | `rag.RagAgent` |
| 14 | [Self-consistency and parallel calls](part2-dependable-calls.md#14-self-consistency-and-parallel-calls--chatselfconsistencyagent) | `chat.SelfConsistencyAgent` |

### Part 3: Workflow patterns

| # | Chapter | Class |
|---|---|---|
| 5 | [Prompt chaining](part3-workflows.md#5-prompt-chaining--graphpromptchaininggraph) | `graph.PromptChainingGraph` |
| 6 | [Routing](part3-workflows.md#6-routing--graphroutergraph) | `graph.RouterGraph` |
| 7 | [Orchestrator and workers](part3-workflows.md#7-orchestrator-and-workers--graphorchestratorworkersgraph) | `graph.OrchestratorWorkersGraph` |
| 8 | [Multi-agent supervisor](part3-workflows.md#8-multi-agent-supervisor--graphsupervisorgraph) | `graph.SupervisorGraph` |
| 9 | [Human in the loop](part3-workflows.md#9-human-in-the-loop--graphhumanapprovalgraph) | `graph.HumanApprovalGraph` |

### Part 4: Reasoning and planning

| # | Chapter | Class |
|---|---|---|
| 18 | [Plan-and-execute with replanning](part4-reasoning.md#18-plan-and-execute-with-replanning--reasoningplanexecutegraph) | `reasoning.PlanExecuteGraph` |
| 19 | [Reflexion](part4-reasoning.md#19-reflexion--reasoningreflexiongraph) | `reasoning.ReflexionGraph` |
| 20 | [Tree of Thoughts](part4-reasoning.md#20-tree-of-thoughts--reasoningtreeofthoughtsagent) | `reasoning.TreeOfThoughtsAgent` |
| 91 | [Thinking budgets](part4-reasoning.md#91-thinking-budgets--reasoningthinkingbudget) | `reasoning.ThinkingBudget` |

### Part 5: Retrieval and memory

| # | Chapter | Class |
|---|---|---|
| 15 | [Embedding RAG with rewriting and reranking](part5-retrieval-and-memory.md#15-embedding-rag-with-rewriting-and-reranking--ragembeddingragagent) | `rag.EmbeddingRagAgent` |
| 16 | [Corrective RAG](part5-retrieval-and-memory.md#16-corrective-rag--ragcorrectiveraggraph) | `rag.CorrectiveRagGraph` |
| 39 | [Hybrid search](part5-retrieval-and-memory.md#39-hybrid-search--raghybridsearchrag) | `rag.HybridSearchRag` |
| 40 | [Multi-hop RAG](part5-retrieval-and-memory.md#40-multi-hop-rag--ragmultihopraggraph) | `rag.MultiHopRagGraph` |
| 17 | [Long-term memory](part5-retrieval-and-memory.md#17-long-term-memory--memorylongtermmemoryagent) | `memory.LongTermMemoryAgent` |
| 92 | [Memory consolidation](part5-retrieval-and-memory.md#92-memory-consolidation--memorymemoryconsolidation) | `memory.MemoryConsolidation` |

### Part 6: Context engineering

| # | Chapter | Class |
|---|---|---|
| 33 | [Context compaction](part6-context-engineering.md#33-context-compaction--contextcontextcompactionagent) | `context.ContextCompactionAgent` |
| 37 | [Skills and progressive disclosure](part6-context-engineering.md#37-skills-and-progressive-disclosure--contextskillsagent) | `context.SkillsAgent` |
| 34 | [Sub-agents as tools](part6-context-engineering.md#34-sub-agents-as-tools--multiagentsubagentastool) | `multiagent.SubAgentAsTool` |

### Part 7: Tools and multiple agents

| # | Chapter | Class |
|---|---|---|
| 25 | [Tools from an MCP server](part7-tools-and-agents.md#25-tools-from-an-mcp-server--toolsmcpmcpagent) | `tools.mcp.McpAgent` |
| 26 | [Tool retrieval](part7-tools-and-agents.md#26-tool-retrieval--toolstoolretrievalagent) | `tools.ToolRetrievalAgent` |
| 38 | [Code execution](part7-tools-and-agents.md#38-code-execution--toolscodeexecutionagent) | `tools.CodeExecutionAgent` |
| 44 | [SQL agent](part7-tools-and-agents.md#44-sql-agent--toolssqlagent) | `tools.SqlAgent` |
| 27 | [Handoffs between agents](part7-tools-and-agents.md#27-handoffs-between-agents--multiagenthandoffgraph) | `multiagent.HandoffGraph` |
| 28 | [Debate](part7-tools-and-agents.md#28-debate--multiagentdebategraph) | `multiagent.DebateGraph` |
| 46 | [Agent-to-agent protocol](part7-tools-and-agents.md#46-agent-to-agent-protocol--multiagenta2aa2aagents) | `multiagent.a2a.A2aAgents` |

### Part 8: Safety

| # | Chapter | Class |
|---|---|---|
| 35 | [Indirect prompt injection](part8-safety.md#35-indirect-prompt-injection--chatindirectinjectiondemo) | `chat.IndirectInjectionDemo` |
| 41 | [Tool permissions](part8-safety.md#41-tool-permissions--toolstoolpermissionsagent) | `tools.ToolPermissionsAgent` |

### Part 9: LangGraph4j features

| # | Chapter | Class |
|---|---|---|
| 21 | [Parallel branches](part9-langgraph.md#21-parallel-branches--langgraphparallelbranchesgraph) | `langgraph.ParallelBranchesGraph` |
| 22 | [Subgraphs](part9-langgraph.md#22-subgraphs--langgraphsubgraphgraph) | `langgraph.SubgraphGraph` |
| 23 | [Time travel with checkpoints](part9-langgraph.md#23-time-travel-with-checkpoints--langgraphtimetravelgraph) | `langgraph.TimeTravelGraph` |
| 24 | [Streaming](part9-langgraph.md#24-streaming--langgraphstreamingagent) | `langgraph.StreamingAgent` |
| 43 | [Durable resume](part9-langgraph.md#43-durable-resume--langgraphdurableresumegraph) | `langgraph.DurableResumeGraph` |

### Part 10: Running agents in production

| # | Chapter | Class |
|---|---|---|
| 29 | [Evaluating agents](part10-production.md#29-evaluating-agents--opsevalharness) | `ops.EvalHarness` |
| 36 | [Trajectory evaluation](part10-production.md#36-trajectory-evaluation--opstrajectoryeval) | `ops.TrajectoryEval` |
| 31 | [Observability and token budgets](part10-production.md#31-observability-and-token-budgets--opsobservedllm) | `ops.ObservedLlm` |
| 30 | [Model cascade and resilience](part10-production.md#30-model-cascade-and-resilience--opsmodelcascade) | `ops.ModelCascade` |
| 32 | [Semantic caching](part10-production.md#32-semantic-caching--opssemanticcache) | `ops.SemanticCache` |
| 42 | [Record and replay](part10-production.md#42-record-and-replay--opsrecordreplayllm) | `ops.RecordReplayLlm` |

### Part 11: Beyond text

| # | Chapter | Class |
|---|---|---|
| 45 | [Vision](part11-multimodal.md#45-vision--chatvisionagent) | `chat.VisionAgent` |

### Part 12: RAG in depth

| # | Chapter | Class |
|---|---|---|
| 47 | [Chunking strategies](part12-rag-in-depth.md#47-chunking-strategies--ragchunkinglab) | `rag.ChunkingLab` |
| 48 | [Query transformations](part12-rag-in-depth.md#48-query-transformations--ragquerytransformrag) | `rag.QueryTransformRag` |
| 49 | [Contextual retrieval](part12-rag-in-depth.md#49-contextual-retrieval--ragcontextualretrievalrag) | `rag.ContextualRetrievalRag` |
| 50 | [Conversational RAG](part12-rag-in-depth.md#50-conversational-rag--ragconversationalrag) | `rag.ConversationalRag` |
| 51 | [Metadata filters and access control](part12-rag-in-depth.md#51-metadata-filters-and-access-control--ragfilteredrag) | `rag.FilteredRag` |
| 52 | [GraphRAG](part12-rag-in-depth.md#52-graphrag--raggraphrag) | `rag.GraphRag` |
| 53 | [Evaluating RAG](part12-rag-in-depth.md#53-evaluating-rag--ragragevaluator) | `rag.RagEvaluator` |

### Part 13: Agentic RAG

| # | Chapter | Class |
|---|---|---|
| 54 | [Retrieval as a tool](part13-agentic-rag.md#54-retrieval-as-a-tool--ragagenticretrievaltoolagent) | `rag.agentic.RetrievalToolAgent` |
| 55 | [Adaptive RAG](part13-agentic-rag.md#55-adaptive-rag--ragagenticadaptiveraggraph) | `rag.agentic.AdaptiveRagGraph` |
| 56 | [Self-RAG](part13-agentic-rag.md#56-self-rag--ragagenticselfraggraph) | `rag.agentic.SelfRagGraph` |
| 57 | [Research agent](part13-agentic-rag.md#57-research-agent--ragagenticresearchagent) | `rag.agentic.ResearchAgent` |

### Part 14: Swarms

| # | Chapter | Class |
|---|---|---|
| 58 | [Blackboard swarm](part14-swarms.md#58-blackboard-swarm--multiagentswarmblackboardswarm) | `multiagent.swarm.BlackboardSwarm` |
| 59 | [Contract net](part14-swarms.md#59-contract-net--multiagentswarmcontractnetswarm) | `multiagent.swarm.ContractNetSwarm` |
| 60 | [Work-queue swarm](part14-swarms.md#60-work-queue-swarm--multiagentswarmworkqueueswarm) | `multiagent.swarm.WorkQueueSwarm` |
| 61 | [Delphi consensus](part14-swarms.md#61-delphi-consensus--multiagentswarmdelphiswarm) | `multiagent.swarm.DelphiSwarm` |
| 62 | [Swarm failure modes and guards](part14-swarms.md#62-swarm-failure-modes-and-guards--multiagentswarmswarmguards) | `multiagent.swarm.SwarmGuards` |

### Part 15: Further topics

| # | Chapter | Class |
|---|---|---|
| 63 | [Constrained decoding](part15-further-topics.md#63-constrained-decoding--chatschemaconstrainedoutput) | `chat.SchemaConstrainedOutput` |
| 64 | [Parallel tool planning](part15-further-topics.md#64-parallel-tool-planning--reasoningllmcompilergraph) | `reasoning.LlmCompilerGraph` |
| 65 | [Tree search over actions](part15-further-topics.md#65-tree-search-over-actions--reasoninglatsagent) | `reasoning.LatsAgent` |
| 66 | [Episodic and procedural memory](part15-further-topics.md#66-episodic-and-procedural-memory--memoryepisodicmemoryagent) | `memory.EpisodicMemoryAgent` |
| 67 | [Automatic prompt optimization](part15-further-topics.md#67-automatic-prompt-optimization--opspromptoptimizer) | `ops.PromptOptimizer` |
| 68 | [Automated red teaming](part15-further-topics.md#68-automated-red-teaming--opsredteamharness) | `ops.RedTeamHarness` |
| 69 | [Uncertainty and abstention](part15-further-topics.md#69-uncertainty-and-abstention--chatcalibratedabstention) | `chat.CalibratedAbstention` |
| 70 | [Negotiation with private information](part15-further-topics.md#70-negotiation-with-private-information--multiagentnegotiationgraph) | `multiagent.NegotiationGraph` |
| 71 | [Distillation](part15-further-topics.md#71-distillation--opsdistillationdataset) | `ops.DistillationDataset` |
| 72 | [Long-running, event-driven agents](part15-further-topics.md#72-long-running-event-driven-agents--langgrapheventdrivenagent) | `langgraph.EventDrivenAgent` |

### Part 16: Harness engineering

| # | Chapter | Class |
|---|---|---|
| 73 | [The agent loop from scratch](part16-harness-engineering.md#73-the-agent-loop-from-scratch--harnessminimalharness) | `harness.MinimalHarness` |
| 74 | [Prompt assembly and caching](part16-harness-engineering.md#74-prompt-assembly-and-caching--harnesspromptassembly) | `harness.PromptAssembly` |
| 75 | [Tool design](part16-harness-engineering.md#75-tool-design--harnesstooldesignlab) | `harness.ToolDesignLab` |
| 76 | [Shaping tool results](part16-harness-engineering.md#76-shaping-tool-results--harnesstoolresultshaping) | `harness.ToolResultShaping` |
| 77 | [Error recovery](part16-harness-engineering.md#77-error-recovery--harnesserrorrecoveryharness) | `harness.ErrorRecoveryHarness` |
| 78 | [Lifecycle hooks](part16-harness-engineering.md#78-lifecycle-hooks--harnesshooksharness) | `harness.HooksHarness` |
| 79 | [Permission rules and modes](part16-harness-engineering.md#79-permission-rules-and-modes--harnesspermissionmodes) | `harness.PermissionModes` |
| 80 | [Sandboxed workspace](part16-harness-engineering.md#80-sandboxed-workspace--harnesssandboxedworkspace) | `harness.SandboxedWorkspace` |
| 81 | [Steering and interrupts](part16-harness-engineering.md#81-steering-and-interrupts--harnesssteeringharness) | `harness.SteeringHarness` |
| 82 | [Todo planning](part16-harness-engineering.md#82-todo-planning--harnesstodoplanningharness) | `harness.TodoPlanningHarness` |
| 83 | [Verification loops](part16-harness-engineering.md#83-verification-loops--harnessverificationloop) | `harness.VerificationLoop` |
| 84 | [Multi-session work](part16-harness-engineering.md#84-multi-session-work--harnessmultisessionharness) | `harness.MultiSessionHarness` |
| 85 | [Configured subagents](part16-harness-engineering.md#85-configured-subagents--harnesssubagentorchestrator) | `harness.SubagentOrchestrator` |
| 86 | [Spec-driven agent](part16-harness-engineering.md#86-spec-driven-agent--harnessspecdrivenagent) | `harness.SpecDrivenAgent` |
| 87 | [Agent environments](part16-harness-engineering.md#87-agent-environments--harnessevalagentenvironment) | `harness.eval.AgentEnvironment` |
| 88 | [Harness benchmark](part16-harness-engineering.md#88-harness-benchmark--harnessevalharnessbench) | `harness.eval.HarnessBench` |
| 89 | [Trace debugger](part16-harness-engineering.md#89-trace-debugger--harnessevaltracedebugger) | `harness.eval.TraceDebugger` |
| 90 | [Self-improving harness](part16-harness-engineering.md#90-self-improving-harness--harnessevalselfimprovingharness) | `harness.eval.SelfImprovingHarness` |

### Part 17: Connecting to real systems

| # | Chapter | Class |
|---|---|---|
| 96 | [OAuth, scopes and secrets](part17-real-systems.md#96-oauth-scopes-and-secrets--integrationsoauthtoolauth) | `integrations.OAuthToolAuth` |
| 97 | [Real API behaviour](part17-real-systems.md#97-real-api-behaviour--integrationsresilientapiclient) | `integrations.ResilientApiClient` |
| 98 | [Webhooks and schedules](part17-real-systems.md#98-webhooks-and-schedules--integrationstriggeredagent) | `integrations.TriggeredAgent` |

### Part 18: Processes and documents

| # | Chapter | Class |
|---|---|---|
| 99 | [Hybrid workflow](part18-processes-and-documents.md#99-hybrid-workflow--workflowhybridworkflow) | `workflow.HybridWorkflow` |
| 100 | [Sagas and compensation](part18-processes-and-documents.md#100-sagas-and-compensation--workflowsagaworkflow) | `workflow.SagaWorkflow` |
| 101 | [Ingesting real documents](part18-processes-and-documents.md#101-ingesting-real-documents--ingestdocumentingestion) | `ingest.DocumentIngestion` |
| 102 | [Keeping an index fresh](part18-processes-and-documents.md#102-keeping-an-index-fresh--ingestincrementalindexer) | `ingest.IncrementalIndexer` |

### Part 19: People in the loop

| # | Chapter | Class |
|---|---|---|
| 107 | [Review queues](part19-people-in-the-loop.md#107-review-queues--humanreviewqueue) | `human.ReviewQueue` |
| 108 | [Escalation and handoff](part19-people-in-the-loop.md#108-escalation-and-handoff--humanescalationagent) | `human.EscalationAgent` |
| 109 | [Feedback into evals](part19-people-in-the-loop.md#109-feedback-into-evals--humanfeedbacktoevals) | `human.FeedbackToEvals` |

### Part 20: Capstones

| # | Chapter | Class |
|---|---|---|
| 93 | [Support ticket resolver](part20-capstones.md#93-support-ticket-resolver--capstonesupportresolver) | `capstone.SupportResolver` |
| 94 | [Invoice processing](part20-capstones.md#94-invoice-processing--capstoneinvoiceprocessing) | `capstone.InvoiceProcessing` |
| 95 | [Meeting notes to tasks](part20-capstones.md#95-meeting-notes-to-tasks--capstonemeetingtotasks) | `capstone.MeetingToTasks` |

### Part 21: Beyond APIs: browsers and code

| # | Chapter | Class |
|---|---|---|
| 103 | [Navigating the web](part21-browsers-and-code.md#103-navigating-the-web--browserwebnavigatoragent) | `browser.WebNavigatorAgent` |
| 104 | [Recovering from site changes](part21-browsers-and-code.md#104-recovering-from-site-changes--browserselfhealingwebagent) | `browser.SelfHealingWebAgent` |
| 105 | [Git and pull requests](part21-browsers-and-code.md#105-git-and-pull-requests--codinggitworkflowagent) | `coding.GitWorkflowAgent` |
| 106 | [CI and review feedback](part21-browsers-and-code.md#106-ci-and-review-feedback--codingcifeedbackagent) | `coding.CiFeedbackAgent` |

### Part 22: Running agents for many users

| # | Chapter | Class |
|---|---|---|
| 110 | [Serving an agent over HTTP](part22-running-agents-for-many-users.md#110-serving-an-agent-over-http--serviceagenthttpservice) | `service.AgentHttpService` |
| 111 | [Multi-tenancy and quotas](part22-running-agents-for-many-users.md#111-multi-tenancy-and-quotas--servicemultitenantagent) | `service.MultiTenantAgent` |
| 112 | [Versioned configs and safe rollouts](part22-running-agents-for-many-users.md#112-versioned-configs-and-safe-rollouts--serviceconfigrollout) | `service.ConfigRollout` |
| 113 | [Online evaluation and drift](part22-running-agents-for-many-users.md#113-online-evaluation-and-drift--monitoringonlineevaluator) | `monitoring.OnlineEvaluator` |
| 114 | [Incident drill](part22-running-agents-for-many-users.md#114-incident-drill--monitoringincidentdrill) | `monitoring.IncidentDrill` |

### Part 23: Privacy and local models

| # | Chapter | Class |
|---|---|---|
| 115 | [Redacting personal data](part23-privacy-and-local-models.md#115-redacting-personal-data--privacypiiredaction) | `privacy.PiiRedaction` |
| 116 | [Retention, access and deletion](part23-privacy-and-local-models.md#116-retention-access-and-deletion--privacyretentionanddeletion) | `privacy.RetentionAndDeletion` |
| 117 | [Context window limits](part23-privacy-and-local-models.md#117-context-window-limits--localcontextwindowlimits) | `local.ContextWindowLimits` |
| 118 | [Portability across models](part23-privacy-and-local-models.md#118-portability-across-models--localmodelportability) | `local.ModelPortability` |

### Part 24: Evaluation in depth

| # | Chapter | Class |
|---|---|---|
| 119 | [Calibrating a judge](part24-evaluation-in-depth.md#119-calibrating-a-judge-against-people--evaljudgecalibration) | `eval.JudgeCalibration` |
| 120 | [Probing judge bias](part24-evaluation-in-depth.md#120-probing-judge-bias--evaljudgebiasprobe) | `eval.JudgeBiasProbe` |
| 121 | [Simulated users](part24-evaluation-in-depth.md#121-simulated-users--evalusersimulator) | `eval.UserSimulator` |
| 122 | [Scoring conversations](part24-evaluation-in-depth.md#122-scoring-conversations--evalconversationeval) | `eval.ConversationEval` |
| 123 | [Coverage and slices](part24-evaluation-in-depth.md#123-coverage-and-slices--evaltestsetdesign) | `eval.TestSetDesign` |
| 124 | [Synthetic test cases](part24-evaluation-in-depth.md#124-synthetic-test-cases--evalsyntheticcases) | `eval.SyntheticCases` |
| 125 | [Contamination checks](part24-evaluation-in-depth.md#125-contamination-checks--evalcontaminationcheck) | `eval.ContaminationCheck` |
| 126 | [Statistics for evals](part24-evaluation-in-depth.md#126-statistics-for-evals--evalevalstatistics) | `eval.EvalStatistics` |
| 127 | [Nondeterminism](part24-evaluation-in-depth.md#127-nondeterminism--evalnondeterminismlab) | `eval.NondeterminismLab` |
| 128 | [A CI eval gate](part24-evaluation-in-depth.md#128-a-ci-eval-gate--evalcievalgate) | `eval.CiEvalGate` |
| 129 | [Annotation workflow](part24-evaluation-in-depth.md#129-annotation-workflow--evalannotationworkflow) | `eval.AnnotationWorkflow` |
| 130 | [Pairwise arena](part24-evaluation-in-depth.md#130-pairwise-arena--evalpairwisearena) | `eval.PairwiseArena` |
| 131 | [A complete eval program](part24-evaluation-in-depth.md#131-a-complete-eval-program--evalevalprogram) | `eval.EvalProgram` |
