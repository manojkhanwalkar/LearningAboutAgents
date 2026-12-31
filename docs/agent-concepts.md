# Agent concepts guide

The guide has been split into themed parts. Start at the **[guide home](README.md)**.

Every chapter kept its number. This page lists all of them in number order (the [guide home](README.md#chapter-map)
lists them by part). If you followed a link to a chapter here, find it in this map:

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
