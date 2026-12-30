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
   4. **[Reasoning and planning](part4-reasoning.md)**: replanning, Reflexion, Tree of Thoughts, thinking budgets.
   5. **[Retrieval and memory](part5-retrieval-and-memory.md)**: embeddings, corrective RAG, hybrid search, multi-hop, long-term memory, memory consolidation.
   6. **[Context engineering](part6-context-engineering.md)**: compaction, skills, sub-agents.
   7. **[Tools and multiple agents](part7-tools-and-agents.md)**: MCP, tool retrieval, code execution, SQL, handoffs, debate, A2A.
   8. **[Safety](part8-safety.md)**: indirect prompt injection, tool permissions.
   9. **[LangGraph4j features](part9-langgraph.md)**: parallel branches, subgraphs, time travel, streaming, durable resume.
   10. **[Running agents in production](part10-production.md)**: evaluation, trajectories, observability, cascades, caching, record and replay.
   11. **[Beyond text](part11-multimodal.md)**: vision.
   12. **[RAG in depth](part12-rag-in-depth.md)**: the retrieval pipeline taken apart on a shared corpus: chunking, query transformations, contextual retrieval, conversational RAG, metadata filters and access control, GraphRAG, evaluation.
   13. **[Agentic RAG](part13-agentic-rag.md)**: the model decides when and how to retrieve: retrieval as a tool, adaptive RAG that routes each question and escalates, Self-RAG that critiques each step, and a research agent that plans, searches in parallel and has every citation checked in code.
   14. **[Swarms](part14-swarms.md)**: agents that coordinate without a lead agent: a shared blackboard where the best bid writes, a contract net where agents bid a price and a scoring rule awards each task, a work queue where identical agents pull tickets with leases, retries, a dead-letter list and idempotent results, a Delphi crowd that estimates in rounds until it herds, and the guards (ping-pong, cycle, ownership and budget) that stop a swarm failing, with limits because nobody else stops the swarm.
   15. **[Further topics](part15-further-topics.md)**: ten independent chapters that each take one idea further: constrained decoding, parallel tool planning, tree search over actions (LATS), episodic and procedural memory, automatic prompt optimization, automated red teaming, uncertainty and abstention, negotiation with private information, distillation, and long-running event-driven agents. Each runs on scripted replies, so its numbers show how the measurement works, not what a real model does.
   16. **[Harness engineering](part16-harness-engineering.md)**: the code around a model that makes it an agent, built as a small framework-free harness. Chapters 73 to 79 cover the loop, prompt assembly, tool design, tool results, error recovery, lifecycle hooks and permissions; 80 to 86 the sandbox, steering, todo planning, verification, multi-session work, configured subagents and spec-driven work; 87 to 90 how to evaluate and improve a harness: environments with end-state graders, a benchmark with confidence intervals, a trace debugger and a self-improving harness whose edits must hold up on held-out tasks. Every chapter says what its scripted run proves (the wiring) and what it does not (the behaviour of real models).
   17. **[Connecting to real systems](part17-real-systems.md)**: tools that call other people's services over HTTP, against local fake services: OAuth device-flow consent with per-tool scopes, step-up, refresh and revocation, with secrets kept out of prompts and traces; rate limits, retries, pagination, idempotency keys and tolerant parsing; signed webhooks, schedules and polling. Read 96, 97, then 98, and end with the question: where do tokens live, and what makes retrying a call safe?
   18. **[Processes and documents](part18-processes-and-documents.md)**: business processes that run for days: a hybrid workflow where code owns state, deadlines and waiting and the LLM drafts and answers, a saga that undoes work across systems with compensating actions, how documents become text an agent can use, and how to keep the index built from them true to its source, re-embedding only what changed. Read 99 to 102 and end with the question: which steps should never be an LLM call, and how do you undo a step in another system?
   19. **[People in the loop](part19-people-in-the-loop.md)**: agents that hand work to people and learn from what they decide: a review queue where items carry sources, confidence and consequences, decisions are tied to the version the reviewer saw, edits are recorded as diffs and only low-risk items are approved in a batch; escalation with clear triggers and a handoff package; and feedback turned into evaluation cases. Read 107, 108, then 109, and end with the question: what does a reviewer need to decide in under a minute, and where do their corrections go?
   20. **[Capstones](part20-capstones.md)**: workflows that combine earlier chapters into one dependable process, with the model reading and code deciding anything that moves money, each graded on the state it leaves behind. Chapter 93 resolves support tickets end to end: a signed webhook, structured extraction, scoped lookups, cited policy, refunds the code limits to 50.00 and a person approves above it, guarded replies and redacted traces. Chapter 94 reads PDF invoices, checks sums, the three-way match against purchase order and goods receipt, and duplicates in code, sends exceptions to people and posts the rest as a saga that undoes itself. Chapter 95 turns a meeting transcript into approved tasks: dates such as "next Friday" are resolved by code from the meeting date, an owner who could be two people becomes a question for the approver, nothing is created before approval, and an idempotency key means running it twice creates no duplicates. Read 93, 94, then 95, and end with the question: for each capstone, name the earlier chapter behind every step.
   21. **[Beyond APIs: browsers and code](part21-browsers-and-code.md)**: agents that work where there is no API. A browser agent that sees a page as a short numbered list instead of HTML or a screenshot, acts on elements by reference inside one allowed origin, types passwords through a tool the model cannot read, asks approval before submitting and reads a downloaded report in code; and a hybrid that replays recorded steps with waits on element state and calls the agent only for the step that failed, then saves the repaired recording; and coding agents: one whose result is a pull request (a branch, checked commits, a protected main, a rebase conflict resolved and re-tested), and one that follows the pull request after it opens (CI logs read through result shaping, a flaky test re-run once and reported, review comments answered, pushed back on or acted on, threads resolved only where code changed, and a limit of three pushes). Read 103, 104, 105 then 106 and end with the question: When is a recorded script better than an agent, and what keeps a coding agent from passing CI dishonestly?
   22. **[Running agents for many users](part22-running-agents-for-many-users.md)**: what changes when an agent is a service for many people. Chapter 110 gives it an API: sessions, a message endpoint that streams the run's events as server-sent events, cancellation, API keys, and limits that protect the server (concurrent runs, request rate, body size, run time, sessions kept). Chapter 111 keeps customers apart: a tenant context every store, cache and tool requires, retrieval filtered by tenant, per-tenant rate limits and daily token quotas, and a cache leak shown and fixed. Chapter 112 treats a prompt or model change as a deployment: immutable versions named by a content hash, a sticky canary, automatic rollback and an A/B test that waits for enough data. Chapter 113 watches live traffic: code metrics on every session, sampled LLM judges away from the request path on redacted text, daily windows, quality and topic drift checks, and alerts that need a minimum count and effect size. Chapter 114 rehearses an incident: an alert on refunds per ticket, a kill switch for a tool checked at the point of action, a rollback to the previous config, a blast-radius query over traces, remediation only through the review queue, and a postmortem draft whose every timeline event is checked. Read 110, 111, 112, 113 then 114 and end with the question: What would leak between customers in your design, and how fast can you stop a misbehaving tool?
   23. **[Privacy and local models](part23-privacy-and-local-models.md)**: keeping personal data out of places that do not need it and finding it again when a person asks. Chapter 115 detects personal data with rules (email, phone, card with a Luhn check, IBAN with the mod-97 check, a national ID) and a local-model detector for names and addresses, replaces each value with a stable placeholder kept in an access-checked vault, redacts before traces, indexes, eval cases and model calls, and measures precision and recall on 30 labelled sentences. Chapter 116 keeps a data inventory of every store, exports and deletes everything held about a user including derived copies, checks the result with a sweep, honours legal holds, and deletes expired records on a schedule with an audit trail that holds no deleted content. Then what changes when an agent runs on your own machine: chapter 117 shows that Ollama runs a model with a context length (`num_ctx`) that can be smaller than the model supports and cuts a longer prompt without an error, often losing the system prompt at the start: it finds the cut-off, detects truncation by comparing the server's prompt token count with an estimate, tests recall by position and adds a guard that compacts or refuses before the server cuts. Chapter 118 runs one small suite (JSON output, the text tool protocol, native tool calls, a cited answer and an injected instruction) across the models you have, classifies each failure, keeps per-family adjustments in a configuration file of model adapters, shows that they fix format failures but not an obeyed injection, and suggests a fallback order. Read 115, 116, 117 then 118 and end with the question: Where does a user's data end up, and how do you know your model saw the whole prompt?
   24. **[Evaluation in depth](part24-evaluation-in-depth.md)**: whether your evaluation scores can be trusted, built in stages as its samples are added. Chapter 119 builds the shared lab dataset (60 support cases of the fictional company, with the outputs of three agent versions and labels from two annotators, who disagree on 15% of them on purpose, and an adjudicated label) and the statistics every later chapter reuses (Wilson intervals, a seeded bootstrap, Cohen's kappa, the confusion matrix), then compares three judge prompts (a bare question, a rubric, the rubric with three worked examples) with the people by accuracy, kappa with a bootstrap interval, a confusion matrix, precision and recall per score, the agreement by the judge's stated confidence and the count of invalid replies, against the kappa between the two annotators, and prints a verdict for each judge from a stated rule. Chapter 120 probes a judge for five biases (position, length, self-preference, prompt sensitivity and reference anchoring), each with a controlled edit that leaves the answer's quality unchanged, a measured effect, a matching fix and the effect again on the same cases. Chapter 121 builds a simulated user, an LLM playing a person with a goal, facts the agent must ask for, a style and a limit on patience, and checks it in code on every turn: a hidden fact given before the agent asked, out-of-role text, an invented fact and an unplanned change of goal each mark the conversation invalid, which is counted and never held against the agent. It runs eight personas with three seeds against a small conversational support agent whose actions leave an end state to inspect. Chapter 122 scores whole conversations: goal completion graded on the end state of the services and never on what was said, turns to resolution, user effort (questions, repeats, facts asked twice), escalation counted wrong in both directions, turn-level checks in code (a promise before the action, personal data echoed back, a decision with no policy cited), a consistency judge whose contradiction lines are parsed strictly, results sliced by persona with each slice's n, and two agent versions compared on the same personas and seeds with paired intervals; runs the simulator marked invalid are left out and counted. Chapter 123 designs a test set like a test plan: a coverage grid of intent, difficulty, style and risk (432 cells) that shows which combinations have no case, a stratified sample of 120 from a simulated pool of 2,000 logged questions with at least 20 cases per risk level (a simple random sample of the same size gets 3 over-limit cases), three sets with different jobs (regression, challenge, frozen), versions with a content hash and a changelog, and pass rates per slice with intervals and a flag on slices with too few cases. Chapter 124 fills empty cells with generated cases: a generator writes questions and the properties of a good answer from facts sampled from the documents, and each candidate is checked before it joins a set (strict reply format, the document is among the top three search hits, no near-duplicate by embedding similarity, a second model's answer has every property), with a named reason for each rejection, an easy mark for cases a baseline always solves, a 20% spot-check sample, a stop rule above 15% rejected per cell, and results printed apart for real and synthetic cases. Chapter 125 checks that no test case leaked into the system under test: it stamps a canary string on every frozen case and scans prompts, few-shot examples, skills, memory, the retrieval corpus, cassettes and optimizer output with three detectors (an exact case id or canary, a shared run of eight words, an embedding close to a case), reports a hit by detector, target and case id without printing the leaked text, plants three leaks to show each detector, and returns an exit code that is 1 when a frozen case leaked, so the CI gate can block on it. Chapter 126 is the statistics behind a comparison of two versions: paired tests (McNemar's, a sign-flip permutation test) and a bootstrap interval on the per-case difference, the number of cases a difference needs, the Holm-Bonferroni correction for many variants, a bootstrap that resamples cases and not runs, Krippendorff's alpha with missing labels, and a cost planner that picks the cheapest design with enough power, each shown on seeded simulations with known answers. Chapter 127 measures the randomness those numbers have to account for: each of 30 lab cases is run ten times and its pass rate reported, cases between 30% and 70% are listed as unstable, and one source of variation is changed at a time (temperature, the model's seed option, case order, parallel against serial runs, and randomness in the harness's own timestamps and fake services) with a table of mean pass rate, spread and unstable cases per source; it shows that fixing harness seeds removes the harness share of the variation, and plans the runs per case from the between-case and within-case spread, with pass@k and pass^k at that number (the placeholder is a seeded stochastic model; the real-model path was not run). Chapter 128 puts the evals in the build: changed paths choose a smoke, regression or full tier, a committed baseline is compared with a tolerance from chapter 127 and a paired test from chapter 126, hard rules block on policy failures and leaks, and the result is JUnit XML and a pull-request summary. Chapter 129 is how the human labels are made: written guidelines, a console labelling tool, overlap and known-answer checks, Cohen's kappa and Krippendorff's alpha with intervals, adjudication by a third person, a measured guideline revision and an export in the lab dataset format (the labellers in the default run are scripts). Stage 29, Trusting the measurement: read 129, 119 then 120 and end with the question: How well does your judge agree with people, and which biases did you test? Stage 30, Deciding what to test: read 123, 124 then 125 and end with the question: Which slices have too few cases, and how do you know no test case leaked into the system? Stage 31, Conversations: read 121 then 122 and end with the question: Is a failure the agent's fault or the simulator's, and how would you tell? Chapter 130 ranks versions by comparing replies two at a time in both orders: a Bradley-Terry fit with intervals from resampling cases, Elo ratings that change with the order of the games, adaptive pairing under a fixed call budget and agreement with human preferences. Stage 32, Numbers you can act on: read 126, 127 then 130 and end with the question: How many cases do you need to trust a 3-point gain, and why compare on the same cases? Chapter 131 is the whole program for one agent: a metrics tree, the contamination check first, repeated runs, validated judges, conversations, pairwise replies and the gate rules, ending in a release report with a ship or hold decision that fails closed on anything unmeasured. Stage 33, Making it routine: read 128 then 131 and end with the question: What blocks a merge, what blocks a release, and who may change the baseline?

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

- **The whole guide**: Parts 1 to 14 in order, then the independent chapters of Part 15 in any order, then Parts 16 to 24 in order. The first three parts give you the vocabulary for the rest.
- **One hour**: [Part 1](part1-foundations.md) and [Part 3](part3-workflows.md).
- **Building a question-answering bot**: Part 1, then chapters 10, 12 and 13 ([Part 2](part2-dependable-calls.md)),
  then [Part 5](part5-retrieval-and-memory.md), then chapter 29 ([Part 10](part10-production.md)).
- **Building an autonomous agent with tools**: Part 1, then chapter 13, then [Part 8](part8-safety.md), chapter 9
  ([Part 3](part3-workflows.md)), chapter 25 ([Part 7](part7-tools-and-agents.md)), chapter 18
  ([Part 4](part4-reasoning.md)) and chapter 31 ([Part 10](part10-production.md)).
- **Harness engineering, a shorter path**: chapters 73, 75, 76, 78, 80, 83, 85, 87, 88, 89 and 90 of [Part 16](part16-harness-engineering.md)
  (chapters 91 and later are added as their samples are built; until then read 73 to 90 in order).
- **Ship a support agent**: chapters 96, 97 and 98 of [Part 17](part17-real-systems.md), then 107 and 108 of [Part 19](part19-people-in-the-loop.md), then 93 of [Part 20](part20-capstones.md), 110 and 113 of [Part 22](part22-running-agents-for-many-users.md), then 115 of [Part 23](part23-privacy-and-local-models.md).
- **Evaluation**: chapters 29, 36 and 42 of [Part 10](part10-production.md), 53 of [Part 12](part12-rag-in-depth.md), 69, 67 and 68 of [Part 15](part15-further-topics.md), 83, 87, 88, 89 and 90 of [Part 16](part16-harness-engineering.md), 109 of [Part 19](part19-people-in-the-loop.md), 112 and 113 of [Part 22](part22-running-agents-for-many-users.md), then the stages of [Part 24](part24-evaluation-in-depth.md): 29, Trusting the measurement (129, 119, 120); 30, Deciding what to test (123, 124, 125); 31, Conversations (121, 122); 32, Numbers you can act on (126, 127, 130); 33, Making it routine (128, 131).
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
| 90 | [Self-improving harness](part16-harness-engineering.md#90-self-improving-harness--harnessevalselfimprovingharness) | `harness.eval.SelfImprovingHarness` | Part 16 |
| 91 | [Thinking budgets](part4-reasoning.md#91-thinking-budgets--reasoningthinkingbudget) | `reasoning.ThinkingBudget` | Part 4 |
| 92 | [Memory consolidation](part5-retrieval-and-memory.md#92-memory-consolidation--memorymemoryconsolidation) | `memory.MemoryConsolidation` | Part 5 |
| 93 | [Support ticket resolver](part20-capstones.md#93-support-ticket-resolver--capstonesupportresolver) | `capstone.SupportResolver` | Part 20 |
| 94 | [Invoice processing](part20-capstones.md#94-invoice-processing--capstoneinvoiceprocessing) | `capstone.InvoiceProcessing` | Part 20 |
| 95 | [Meeting notes to tasks](part20-capstones.md#95-meeting-notes-to-tasks--capstonemeetingtotasks) | `capstone.MeetingToTasks` | Part 20 |
| 96 | [OAuth, scopes and secrets](part17-real-systems.md#96-oauth-scopes-and-secrets--integrationsoauthtoolauth) | `integrations.OAuthToolAuth` | Part 17 |
| 97 | [Real API behaviour](part17-real-systems.md#97-real-api-behaviour--integrationsresilientapiclient) | `integrations.ResilientApiClient` | Part 17 |
| 98 | [Webhooks and schedules](part17-real-systems.md#98-webhooks-and-schedules--integrationstriggeredagent) | `integrations.TriggeredAgent` | Part 17 |
| 99 | [Hybrid workflow](part18-processes-and-documents.md#99-hybrid-workflow--workflowhybridworkflow) | `workflow.HybridWorkflow` | Part 18 |
| 100 | [Sagas and compensation](part18-processes-and-documents.md#100-sagas-and-compensation--workflowsagaworkflow) | `workflow.SagaWorkflow` | Part 18 |
| 101 | [Ingesting real documents](part18-processes-and-documents.md#101-ingesting-real-documents--ingestdocumentingestion) | `ingest.DocumentIngestion` | Part 18 |
| 102 | [Keeping an index fresh](part18-processes-and-documents.md#102-keeping-an-index-fresh--ingestincrementalindexer) | `ingest.IncrementalIndexer` | Part 18 |
| 103 | [Navigating the web](part21-browsers-and-code.md#103-navigating-the-web--browserwebnavigatoragent) | `browser.WebNavigatorAgent` | Part 21 |
| 104 | [Recovering from site changes](part21-browsers-and-code.md#104-recovering-from-site-changes--browserselfhealingwebagent) | `browser.SelfHealingWebAgent` | Part 21 |
| 105 | [Git and pull requests](part21-browsers-and-code.md#105-git-and-pull-requests--codinggitworkflowagent) | `coding.GitWorkflowAgent` | Part 21 |
| 106 | [CI and review feedback](part21-browsers-and-code.md#106-ci-and-review-feedback--codingcifeedbackagent) | `coding.CiFeedbackAgent` | Part 21 |
| 107 | [Review queues](part19-people-in-the-loop.md#107-review-queues--humanreviewqueue) | `human.ReviewQueue` | Part 19 |
| 108 | [Escalation and handoff](part19-people-in-the-loop.md#108-escalation-and-handoff--humanescalationagent) | `human.EscalationAgent` | Part 19 |
| 109 | [Feedback into evals](part19-people-in-the-loop.md#109-feedback-into-evals--humanfeedbacktoevals) | `human.FeedbackToEvals` | Part 19 |
| 110 | [Serving an agent over HTTP](part22-running-agents-for-many-users.md#110-serving-an-agent-over-http--serviceagenthttpservice) | `service.AgentHttpService` | Part 22 |
| 111 | [Multi-tenancy and quotas](part22-running-agents-for-many-users.md#111-multi-tenancy-and-quotas--servicemultitenantagent) | `service.MultiTenantAgent` | Part 22 |
| 112 | [Versioned configs and safe rollouts](part22-running-agents-for-many-users.md#112-versioned-configs-and-safe-rollouts--serviceconfigrollout) | `service.ConfigRollout` | Part 22 |
| 113 | [Online evaluation and drift](part22-running-agents-for-many-users.md#113-online-evaluation-and-drift--monitoringonlineevaluator) | `monitoring.OnlineEvaluator` | Part 22 |
| 114 | [Incident drill](part22-running-agents-for-many-users.md#114-incident-drill--monitoringincidentdrill) | `monitoring.IncidentDrill` | Part 22 |
| 115 | [Redacting personal data](part23-privacy-and-local-models.md#115-redacting-personal-data--privacypiiredaction) | `privacy.PiiRedaction` | Part 23 |
| 116 | [Retention, access and deletion](part23-privacy-and-local-models.md#116-retention-access-and-deletion--privacyretentionanddeletion) | `privacy.RetentionAndDeletion` | Part 23 |
| 117 | [Context window limits](part23-privacy-and-local-models.md#117-context-window-limits--localcontextwindowlimits) | `local.ContextWindowLimits` | Part 23 |
| 118 | [Portability across models](part23-privacy-and-local-models.md#118-portability-across-models--localmodelportability) | `local.ModelPortability` | Part 23 |
| 119 | [Calibrating a judge](part24-evaluation-in-depth.md#119-calibrating-a-judge-against-people--evaljudgecalibration) | `eval.JudgeCalibration` | Part 24 |
| 120 | [Probing judge bias](part24-evaluation-in-depth.md#120-probing-judge-bias--evaljudgebiasprobe) | `eval.JudgeBiasProbe` | Part 24 |
| 121 | [Simulated users](part24-evaluation-in-depth.md#121-simulated-users--evalusersimulator) | `eval.UserSimulator` | Part 24 |
| 122 | [Scoring conversations](part24-evaluation-in-depth.md#122-scoring-conversations--evalconversationeval) | `eval.ConversationEval` | Part 24 |
| 123 | [Coverage and slices](part24-evaluation-in-depth.md#123-coverage-and-slices--evaltestsetdesign) | `eval.TestSetDesign` | Part 24 |
| 124 | [Synthetic test cases](part24-evaluation-in-depth.md#124-synthetic-test-cases--evalsyntheticcases) | `eval.SyntheticCases` | Part 24 |
| 125 | [Contamination checks](part24-evaluation-in-depth.md#125-contamination-checks--evalcontaminationcheck) | `eval.ContaminationCheck` | Part 24 |
| 126 | [Statistics for evals](part24-evaluation-in-depth.md#126-statistics-for-evals--evalevalstatistics) | `eval.EvalStatistics` | Part 24 |
| 127 | [Nondeterminism](part24-evaluation-in-depth.md#127-nondeterminism--evalnondeterminismlab) | `eval.NondeterminismLab` | Part 24 |
| 128 | [A CI eval gate](part24-evaluation-in-depth.md#128-a-ci-eval-gate--evalcievalgate) | `eval.CiEvalGate` | Part 24 |
| 129 | [Annotation workflow](part24-evaluation-in-depth.md#129-annotation-workflow--evalannotationworkflow) | `eval.AnnotationWorkflow` | Part 24 |
| 130 | [Pairwise arena](part24-evaluation-in-depth.md#130-pairwise-arena--evalpairwisearena) | `eval.PairwiseArena` | Part 24 |
| 131 | [A complete eval program](part24-evaluation-in-depth.md#131-a-complete-eval-program--evalevalprogram) | `eval.EvalProgram` | Part 24 |
