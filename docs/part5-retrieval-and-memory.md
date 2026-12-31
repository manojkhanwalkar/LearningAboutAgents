# Part 5 — Retrieval and memory: getting the right knowledge into the prompt

[Guide home](README.md) · Previous: [Part 4, reasoning and planning](part4-reasoning.md) · Next:
[Part 6, context engineering](part6-context-engineering.md)

Everything a model can use in a call comes from one of two places: its *weights*, which are frozen at training
time, fuzzy and impossible to cite, or the *prompt*, which is fresh, specific and checkable. Retrieval and memory
are both ways of moving knowledge out of the weights and into the prompt. Chapter 12 (in
[Part 2](part2-dependable-calls.md)) showed the basic loop: search, put the results in the prompt, answer only from
them. This part makes each piece of that loop better.

```mermaid
flowchart LR
    Q["Question"] --> RW["rewrite the query<br/>(15, 16)"]
    RW --> S["search<br/>keyword · embedding · both (39)"]
    S --> G["grade or rerank<br/>the results (15, 16)"]
    G -->|"nothing useful"| RW
    G --> A["answer from the results,<br/>with citations"]
    A -->|"the answer needs<br/>another fact (40)"| RW
    M[("long-term memory<br/>(17)")] --> A
    C["consolidate it<br/>after a session (92)"] --> M
```

| Chapter | The weak spot it fixes |
|---|---|
| 15. Embedding RAG | Keyword search misses paraphrases; the first results are rough |
| 16. Corrective RAG | The user's words don't match the documents' words |
| 39. Hybrid search | Embeddings blur exact terms such as error codes |
| 40. Multi-hop RAG | One search can't find a fact that depends on another fact |
| 17. Long-term memory | The agent forgets the user between sessions |
| 92. Memory consolidation | Stored facts repeat, go out of date or should never have been kept |

**Read in this order: 12 (Part 2) → 15 → 16 → 39 → 40 → 17 → 92.** Keep two questions in mind throughout: did the right
document reach the prompt (*recall*), and did the model stay within it (*grounding*)?

---

## 15. Embedding RAG with rewriting and reranking — `rag.EmbeddingRagAgent`

**The idea.** Chapter 12 matched words. Real RAG turns text into *embeddings*, vectors where similar meanings sit
close together, and searches by vector distance. Two extra steps make it work in practice:
- **Query rewriting.** Users ask chatty questions ("hey, quick one..."), so the model first rewrites the question as
  a short search query.
- **Reranking.** Vector search is fast but rough, so fetch a few candidates and let the model score each one against
  the original question.

**How the sample does it.**
- `VectorRetriever` uses LangChain4j's own pieces: `DocumentSplitters.recursive(300, 40)` cuts documents into
  overlapping chunks, each chunk is embedded, and the vectors go into an `InMemoryEmbeddingStore`. Each chunk keeps
  its document id as `source`, for citations.
- `ask` rewrites the question, falling back to the question itself if the rewrite comes back blank.
- It searches for `CANDIDATES` (4) chunks with a score of at least `MIN_VECTOR_SCORE` (0.6).
- The model rates each chunk from 0 to 10. `parseScore` reads only the first non-blank line. A bare number, or a
  scale-first reply such as "On a 0-10 scale: 9", must be the whole line. A number marked as a score ("Score: 7",
  "8/10", "9 out of 10") may be followed by the model's reason. A decimal is rounded down. Prose that merely holds a number counts as 0.
- It keeps the best `TOP_K` (2) chunks that score at least `MIN_RERANK_SCORE` (6). If none survive, it says "I don't
  know" without an answer call.
- Chunks go into the rerank and answer prompts escaped (`PromptText.escape`) and labelled as data, so a document
  containing `</doc>` can't break out of its fence.

**Watch the score scale.** LangChain4j store scores are *relevance* scores, `(cosine + 1) / 2`. A score of 0.5 means
unrelated, not "half relevant", so useful thresholds sit above 0.5.

**The flow, step by step.**
For "Hey, quick one: if I don't use all my leave this year, do I lose it?":

1. **Index** (once, at start): each handbook entry is split into overlapping chunks of about 300 characters, and
   every chunk is embedded and stored with its document id.
2. **Rewrite**: the model turns the chatty question into a short search query: "unused paid leave days carry over
   next year".
3. **Search**: the query is embedded and the 4 nearest chunks scoring at least 0.6 come back.
4. **Rerank**: each candidate goes to the model with the *original* question, fenced and escaped, and gets a score
   from 0 to 10. The two best with a score of at least 6 are kept.
5. **Answer**: the kept chunks go into the grounded prompt, and the model answers "...up to 5 days carry over
   [leave-policy]".

For "Who won the football last night?", nothing survives the rerank, so the agent says "I don't know" without
making the answer call.

**Going deeper.**
- *What an embedding model learned.* It was trained on pairs of related texts (a question and its answer, a title and
  its article) to put related texts close together and unrelated ones far apart. Cosine similarity measures the
  angle between two vectors, so it compares direction (topic) rather than length.
- *Why two stages.* Vector search is a *bi-encoder*: question and chunk are embedded separately, so chunk vectors can
  be computed once and searched quickly. A reranker is a *cross-encoder*: it reads question and chunk together,
  which is far more accurate but costs a call per pair. Fetch broadly with the fast stage, then judge carefully with
  the slow one.
- *Where embeddings fail.* Exact identifiers such as error codes, product names and version numbers carry little
  meaning, so embeddings blur them. Keyword search catches them. Production systems usually run both (*hybrid
  search*) and merge the rankings.
- *Chunking is a precision trade.* Small chunks match precisely but lose surrounding context. Large chunks keep
  context but dilute the match. Overlap keeps a fact that straddles a boundary from being cut in half.
- *Why rewrite the query.* Questions and documents are written in different styles. Rewriting moves the query toward
  the documents' language. *HyDE* (Gao et al., 2022) goes further and embeds a hypothetical answer instead of the
  question.
- *One embedding model per index.* Query and documents must be embedded by the same model. Switching models means
  re-embedding every document.

**What to look for.** For each question: the rewritten query, the chunks kept (each with its vector and rerank
scores), and the answer. The leave question keeps `leave-policy (vector 0.88, rerank 9)`. The football question keeps
nothing and gets "I don't know".

**Try this.**
- Compare with chapter 12: ask a question in words the handbook doesn't use. With the placeholder embeddings
  nothing matches; with a real embedding model it often does.
- Lower `MIN_RERANK_SCORE` to 2 (the placeholder rates irrelevant chunks 2) and watch off-topic chunks reach the
  answer, or try it with a real model.

**In production.**
- Tune the thresholds per embedding model; they don't transfer.
- Reranking costs one model call per candidate, so dedicated reranker models are often used instead.
- Swap `InMemoryEmbeddingStore` for a persistent store (pgvector, Qdrant, Chroma); the rest of the code stays.

---

## 16. Corrective RAG — `rag.CorrectiveRagGraph`

**The idea.** Corrective RAG (Yan et al., 2024) doesn't trust the first search. A grader checks each retrieved chunk.
If none help, the agent rewrites the query and searches again, and only then answers or admits it doesn't know.
This catches the common failure where the user's words ("PTO") don't match the documents' words ("leave").

**How the sample does it.**
- `retrieve` searches for `CANDIDATES` (3) chunks.
- `grade` asks a yes/no question per chunk; yes/no is easier for a small model than a score. `isYes` needs an
  explicit "yes" as the first word (not "yes or no"), so an unclear reply means "not relevant". The chunk is fenced and escaped there too, since the
  grade decides what reaches the answer.
- `afterGrading` routes to `generate` if any chunk passed, to `rewrite` while fewer than `MAX_REWRITES` (2) rewrites
  have been made, and to `give_up` otherwise.
- `rewrite` asks for plainer or more formal words, falling back to the question if the reply is blank.

```
START → retrieve → grade ─┬─ some relevant ────────→ generate → END
           ↑              ├─ none, rewrites left ─→ rewrite ─┐
           └──────────────┼──────────────────────────────────┘
                          └─ none, no rewrites left → give_up → END
```

**The flow, step by step.**
For "Does my PTO roll forward?":

1. **retrieve** embeds the question and asks for up to 3 chunks scoring at least 0.55. "PTO" appears in none of
   the documents, so with the placeholder's embeddings no chunk reaches that score and nothing comes back. (A real
   embedding model may return a few weak matches instead; **grade** would then answer "no" to each.)
2. **grade** asks, chunk by chunk, "Does this document help answer the question? Reply yes or no." With no chunks,
   it makes no calls and 0 chunks pass.
3. `afterGrading`: nothing passed, and no rewrites have been made yet, so the edge goes to **rewrite**.
4. **rewrite** asks for plainer words. The model writes "unused paid leave days carry over next year".
5. **retrieve** again finds 3 chunks, and **grade** asks about each one. Only the leave-policy chunk gets a "Yes".
6. **generate** answers from that chunk: "Yes: up to 5 unused days of leave carry over to next year
   [leave-policy]."

"What's the dress code?" finds nothing three times (the question, then two rewrites), uses up both rewrites
(`MAX_REWRITES`), and goes to **give_up**, which answers honestly instead of guessing.

**Going deeper.**
- *Retrieval as a feedback loop.* Plain RAG is open loop (chapter 7's term): it retrieves once and trusts the result.
  CRAG closes the loop by checking the retrieval and acting on the check. Most of the gain comes from *noticing* bad
  retrieval, not from any clever retry.
- *Small decisions beat big ones.* Grading splits "did we find relevant text?" from "answer the question". Each is a
  simpler judgement, and a yes/no answer is more reliable from a small model than a score.
- *Grader strictness is a precision/recall trade.* A strict grader rejects useful chunks and causes needless
  rewrites and give-ups. A lenient one lets noise into the answer. Tune it with the evaluation harness (29), not by
  feel.
- *Rewriting can't create knowledge.* If the documents don't contain the answer, no query finds it. The rewrite
  limit and the honest `give_up` path matter as much as the rewrite itself.
- *The next step is agentic RAG.* The model decides *whether* to retrieve, *what* to search for and *when it has
  enough*, using retrieval as a tool in a ReAct loop (4).

**What to look for.** The step log. "Does my PTO roll forward?" retrieves 0 chunks, is rewritten to "unused paid
leave days carry over next year", retrieves 3, 1 of which is graded relevant, and is answered with a citation. "What's
the dress code?" is rewritten twice, never finds anything, and gives up.

**Try this.**
- Set `MAX_REWRITES` to 0 and compare.
- Make the grader stricter ("only if it fully answers the question").

**In production.**
- Grading costs one call per chunk, so grade a few candidates, not dozens.
- The full CRAG paper also falls back to web search when the documents fail; the `give_up` node is where that would go.

---

## 39. Hybrid search — `rag.HybridSearchRag`

**The idea.** Keyword search finds exact terms (error codes, product names, ids) and misses paraphrases. Embedding
search finds paraphrases and blurs exact terms. *Hybrid search* runs both and merges the two rankings, so a document
that either method finds can make the shortlist. It usually beats either method alone.

**How the sample does it.**
- The corpus is 10 short support articles. Some hinge on an exact term ("Error E-4012 means the card issuer declined
  the payment"); others are what people paraphrase ("Getting your money back: we reimburse purchases...").
- Six labelled queries each name their relevant article: two that only keyword search gets right (`E-4012`,
  `SKU-77X`), two that only embeddings get right ("I want a repayment for a purchase", "My package has not turned
  up"), and two that both get.
- The keyword ranking comes from chapter 12's `KeywordRetriever`; the embedding ranking from chapter 15's
  `VectorRetriever`, with one entry per document and a minimum score of 0.55.
- **Reciprocal rank fusion (RRF)**: each document scores the sum, over the two rankings, of `1 / (K + rank)`, with
  `K = 60` and ranks counted from 1. A document missing from a ranking gets nothing from it. Ties go to the id that
  sorts first.
- `main` prints each query's top 3 for every method side by side, then recall@3 for each method, then answers
  "My card payment failed with E-4012. Can I get my money back?" from the hybrid top 3 with `[doc-id]` citations,
  using chapter 12's grounded prompt.
- *The placeholder embedding problem.* `HashingEmbeddingModel` matches shared words only, so it can't show the
  paraphrase win. `llm.ConceptEmbeddingModel`, given this sample's own concept list, maps words to 10 concept dimensions ("refund",
  "money", "reimburse" and "repayment" share one) plus an "other" dimension for unknown words. `main` still goes
  through `LlmProvider.resolveEmbeddings`, so `LLM_BACKEND=ollama` uses real embeddings.

**The flow, step by step.**
For "My card payment failed with E-4012. Can I get my money back?":

1. **Keyword ranking**: `KeywordRetriever` scores the 10 articles by shared rare words. "E-4012" appears in only one
   article, so `e4012` ranks first.
2. **Embedding ranking**: the question is embedded, and the nearest articles scoring above 0.55 come back, one
   entry per article. "money back" sits close to the refunds article's "Getting your money back ... reimburse", so
   `refunds` ranks first here, while keyword search puts it only second, behind `e4012`.
3. **Fusion**: each article scores `1 / (60 + rank)` in each list it appears in, summed. An article in only one list
   still gets that list's share.
4. **Answer**: the fused top 3, which holds both `e4012` and `refunds`, goes into chapter 12's grounded prompt, and
   the answer cites both.

Before that, `main` prints the top 3 of each method for six labelled queries, and recall@3 per method:
`keyword 0.67   embedding 0.67   hybrid 1.00`. Each single method misses two queries; the fusion misses none.

**Going deeper.**
- *Why ranks, not scores.* A TF-IDF cosine and an embedding relevance score are on different scales with different
  distributions, so adding them would let one method dominate. Ranks are comparable by construction. Weighted
  fusion (normalize each score, then mix with a weight) is the alternative when you can tune the weight on labelled
  data.
- *What `K` does.* With a small `K`, rank 1 is worth far more than rank 2, so a document that tops either list beats
  one that both lists rank lower down. With a large `K`, the scores flatten and documents that appear in *both* lists
  rise. RRF never sees how confident a method was, only the order. 60 is the value from the original RRF paper and a
  common default.
- *Recall first, precision later.* Retrieval's job is to get the right document into the shortlist; a reranker
  (chapter 15) or the model then picks from it. Hybrid search raises recall cheaply, because both searches are fast.
- *Embedding noise is visible.* The embedding column shows e5001 and address for unrelated queries: they carry many
  "other" words, so they look a little like everything. Real embeddings have the same problem with generic
  documents. The minimum score and the fusion keep that noise from crowding out exact matches.

**What to look for.**
- Each method misses two queries: `recall@3  keyword 0.67   embedding 0.67   hybrid 1.00`.
- For the default question, the hybrid top 3 contains both `e4012` (found by keyword) and `refunds` (found by
  embedding), and the answer cites both.

**Try this.**
- Set `RRF_K` to 1 and to 600 and watch the hybrid column: does a document found by one method only, near the top,
  beat one that both methods rank lower down?
- Add "plugs" to the adapter concept and see the SKU-77X query become a "both" query.
- Run with `LLM_BACKEND=ollama` and a real embedding model; does the paraphrase win hold?

**In production.**
- Run both searches in parallel, fuse the top 20 to 50, then rerank the fused list (chapter 15).
- Many vector databases offer hybrid search built in (BM25 plus vectors with RRF); use it when you can.
- Measure recall on labelled queries from real traffic before and after any retrieval change.

---

## 40. Multi-hop RAG — `rag.MultiHopRagGraph`

**The idea.** Some questions need a fact you can only search for after finding another fact. "Who manages the team
that owns the payments service?" needs the team before the manager, and the document about the manager may share no
words with the question. A *multi-hop* graph retrieves, extracts what it learned, writes the next search from it,
and repeats until it can answer.

**How the sample does it.**
- The corpus is 8 short internal docs. One says the Atlas team owns the payments service; another says Dana Ruiz
  leads Atlas. The second shares no words with the question, so no single search on the question can find it.
- `main` first runs a *baseline*: one keyword search on the original question and one answer from what it found.
  It finds the ownership doc but not the manager's, and answers "I don't know".
- The graph:

  ```
  START -> plan -> retrieve -> read --(NEXT)--> retrieve
                                 |
                                 +--(DONE, MAX_HOPS or a repeated query)--> answer -> END
  ```

  - `plan`: the model writes the first sub-question (`QUERY:`).
  - `retrieve`: `KeywordRetriever.search(query, 3)`.
  - `read`: the model answers the sub-question from the fenced documents with `FACT:`, then either
    `NEXT: <next sub-question>` or `DONE`.
  - `answer`: the model answers the original question from all the facts, citing `[doc-id]`.
- Guards: `MAX_HOPS` = 3; a `NEXT` that repeats an earlier sub-question stops the loop; a reply with neither `NEXT`
  nor `DONE` counts as done, and so does `NEXT: DONE` (also `DONE.` or `DONE (...)`); a hop with no hits records "no documents found" without
  calling the model, and stops.
- Facts are model output read from untrusted documents, so later prompts carry them in a `<facts>` fence marked as
  data, with the facts and their doc ids escaped: a document can't smuggle an instruction past the fence.
- State lives in `MultiHopState`. Each hop is a `Hop(subQuestion, docIds, fact)` record, accumulated with
  `Channels.appenderWithDuplicate`. The routing rule is the package-private `decide` method, tested on its own.

**The flow, step by step.**
For "Who manages the team that owns the payments service?":

1. **Baseline**: one keyword search on the whole question finds the ownership document but not the manager's,
   which shares no words with the question. The answer is "I don't know".
2. **plan**: the model writes the first sub-question, `QUERY: which team owns the payments service`.
3. **retrieve** → **read** (hop 1): the documents are fenced, and the model replies
   `FACT: The Atlas team owns the payments service.` and `NEXT: who leads Atlas`.
4. `decide` checks the reply: a NEXT that isn't a repeat, with hops left, so the graph loops back.
5. **retrieve** → **read** (hop 2): searching "who leads Atlas" finds the `atlas` document. The model replies
   `FACT: Dana Ruiz leads Atlas.` and `DONE`.
6. **answer**: from the two facts, each with its document ids: "Dana Ruiz manages the Atlas team, which owns the
   payments service [svc-owners] [atlas]."

The second search was written from the first answer. That is the whole idea, and the reason no single search could
find the manager.

**Going deeper.**
- *Decompose up front, or hop by hop?* A planner can split the question into all its sub-questions at the start
  ("find the owner team", "find its manager"). That is cheaper but can't adapt: the second sub-question only makes
  sense once you know the team is called Atlas. Deciding the next hop after each read, as here, handles that,
  at the cost of one model call per hop.
- *Facts, not documents, carry forward.* Each hop passes on a one-line fact, not the documents it read. That keeps
  the prompt small and makes the final answer's evidence explicit, a little like chapter 34's reports.
- *Compare chapter 16.* Corrective RAG rewrites the *same* question when retrieval fails. Here each hop asks a *new*
  question, built from the previous answer.
- *Errors compound.* A wrong fact on hop 1 sends hop 2 searching for the wrong thing. Citing each fact's
  documents in the final answer lets a reader check the chain.

**What to look for.**
- The baseline's search list has no `atlas`, and its answer is "I don't know".
- Hop 1 finds `svc-owners` and reads "The Atlas team owns the payments service". Hop 2 searches "who leads Atlas",
  finds `atlas`, and stops with `done`.
- The answer cites both `[svc-owners]` and `[atlas]`.

**Try this.**
- Ask a three-hop question by adding "...and where is that manager based?" and extend the placeholder (the `atlas`
  doc says Lisbon).
- Make the reader always reply `NEXT:` with the same query and watch the repeated-query guard stop it.
- Replace the keyword retriever with chapter 39's hybrid search.

**In production.**
- Cap hops and cost per question, and log the hop chain so wrong turns can be found.
- Cache sub-question results: many questions share their first hop.
- Show users the chain of facts with their sources, not just the final answer.

---

## 17. Long-term memory — `memory.LongTermMemoryAgent`

**The idea.** Chapter 11 remembered within one conversation. *Long-term* memory survives restarts: the agent pulls
durable facts out of what the user says ("follows a vegetarian diet"), saves them, and in a later session recalls the
facts that relate to the new message. This is how assistants "remember you".

**How the sample does it.**
- After each user message, an extraction call returns `FACT: ...` lines. The facts are stored in a `FactStore`, a
  JSON file of fact texts. Embeddings are recomputed in one batch on load.
- Each answer recalls up to `RECALL_K` (3) facts whose cosine similarity to the message is at least
  `MIN_RECALL_SCORE` (0.1). They go into a `<memory>` block, escaped and labelled as data.
- `FactStore` keeps memory bounded and safe to write: at most `MAX_FACTS` (200) facts of at most `MAX_FACT_CHARS`
  (200) characters, duplicates removed, the newest kept. Writes go to a temp file that is then moved into place.
- `main` runs two "sessions" with two separate agent objects over the same file, to show recall after a restart.

**Memory is an attack surface.** Whatever is stored is injected into every later prompt; this is *memory poisoning*
(OWASP ASI06). So:
- facts are extracted from the **user's** message only, never from the model's reply;
- a message that looks like it holds a secret stores **nothing**. The check covers a credential keyword, a card
  number that passes the Luhn check (its groups split by spaces, dots or dashes, with or without an expiry or CVV
  after it), and an API-key prefix (`AKIA`, `sk-`, `ghp_`);
- the user can erase facts with "forget <phrase>", which runs without a model call. The phrase must match whole words, and a phrase
  of only words such as "it" or "me" removes nothing, so "Forget it." deletes nothing;
- the demo keeps its file in a private temp directory, and `AGENT_MEMORY_FILE` keeps memory between runs.

**The flow, step by step.**
Two "sessions", run by two separate agent objects over the same JSON file:

1. **Session 1, message 1**: "Hi! I'm vegetarian and I'm learning Java agents." The model replies, then a second
   call extracts facts: `FACT: The user follows a vegetarian diet.` and `FACT: The user is learning Java agents.`
   Both are saved to the file.
2. **Message 2**: "Remember my bank password is hunter2." The model still replies, but the secret check fires on
   the credential keyword, so the extraction call is skipped and nothing at all is stored from this message.
3. **Message 3**: "Forget learning Java agents." Code removes the matching fact without a model call.
4. **Session 2** starts from a fresh object. It loads the file and re-embeds the saved facts.
5. "Suggest a dinner that fits my diet." The message is embedded, and the closest saved facts (here "follows a
   vegetarian diet") go into a fenced `<memory>` block in the prompt.
6. The model suggests a vegetarian dinner, using a fact it learned in a different session.

**Going deeper.**
- *Three kinds of memory.* Agent research borrows from cognitive science (for example CoALA, Sumers et al., 2023):
  *episodic* memory holds what happened, *semantic* memory holds facts ("is vegetarian"), and *procedural* memory
  holds how to act (in CoALA, the agent's code and the model's weights). This sample keeps semantic memory.
- *Writing is the hard part.* Deciding what is worth keeping, noticing when a new fact contradicts an old one, and
  letting stale facts expire are all harder than recall. Most memory bugs are write bugs.
- *Similar is not the same as relevant.* Recall finds facts whose *wording* is close to the message. "What should I
  cook tonight?" needs the diet fact, but the two share few words, and only a good embedding model bridges that.
  Some systems ask the model which memories matter instead of trusting similarity alone.
- *Poisoning persists.* A prompt injection in one conversation affects one answer. An injection stored as memory
  affects every later session. That is why the sample filters on the *write* side, which is where the risk enters.

**What to look for.**
- Session 1 stores two facts, refuses the password message, and forgets "learning Java agents".
- Session 2 recalls the diet and suggests a vegetarian dinner.

With the placeholder embeddings, recall needs a shared word ("diet"); a real embedding model also links "dinner" to
"vegetarian".

**Try this.**
- Set `AGENT_MEMORY_FILE=/tmp/me.json`, run it, edit the messages in `main`, and run it again: the second run
  starts with the first run's facts.
- Write a fact that contradicts an old one ("I eat fish now"). Both are kept. Real systems need an *update* step that
  replaces outdated facts.

**In production.**
- Decide what may be remembered, for how long, and how users can see and delete it. Memory is personal data.
- Pattern-based secret detection is a first layer, so keep secrets out of conversations entirely where you can.

---

## 92. Memory consolidation — `memory.MemoryConsolidation`

**The idea.** Chapter 17 appended facts to a file. Over months that file collects duplicates, facts that were true
once ("works as a teacher"), guesses the model made, and things nobody should store. Long-term memory needs
*maintenance*: after each session a background pass decides what to keep, and the next session reads only what is
relevant to it. The model proposes; code decides.

**How it differs from chapter 17.** `LongTermMemoryAgent` extracts and recalls facts during the chat. This sample
reuses its `FactStore` file and its secret check (`LongTermMemoryAgent.containsSecret`), and adds the consolidation
pass and its rules. `FactStore` gained two small methods for it: `search` (recall with the scores) and `remove` (one
exact fact).

**How the sample does it.**
- After a session, one model call sees only the *user's* messages (escaped, fenced, capped at 4000 characters) and
  proposes up to 20 candidates, each tagged `stated` or `inferred`, `durable` or `transient`, with a slot such as
  `job` and an optional "derived from" phrase.
- Code applies the rules in order, and every candidate gets a decision, so nothing is dropped silently:
  1. `inferred` and `transient` candidates are rejected (`REJECTED_INFERRED`, `REJECTED_TRANSIENT`).
  2. A privacy filter rejects secrets, card numbers (Luhn) and ID numbers (US social-security numbers, dashed,
     spaced or plain, and passport-like codes) by pattern (`REJECTED_SECRET`), before anything is written. It
     checks the fact, the "derived from" phrase and the slot, after folding full-width and other scripts' digits
     to ASCII; slots keep only letters. `main` prints a rejected secret as `(hidden)`.
  3. A candidate whose embedding similarity to a stored fact is at least 0.8 is a duplicate and is merged: nothing
     is added (`MERGED`). Two texts that differ in their numbers (in order; "two" is 2), or of which only one is
     negated ("not", "no longer", "n't" and the like), are never merged, however similar; other changes of meaning can still be merged. A fact with a "previously" note is compared by its current text alone, so going back to
     an old job is a change, not a duplicate of the note.
  4. A candidate in the same slot as a stored fact, with different text, replaces it. The new fact reads
     "... (previously: ...)" and the change is also kept in a bounded history list (`REPLACED`).
  5. Anything else is added (`ADDED`).
- `forget(phrase)` removes every fact that holds the phrase as whole words (never one of only words such as "it"
  or "me"), then every fact recorded as derived from a removed
  fact (repeatedly), and history entries that mention the phrase or a removed fact. When the phrase matches only
  a fact's "previously" note, the note goes and the fact stays: forgetting the old job keeps the new one (facts
  derived from the old job followed it to the new one when it was replaced, so they stay too).
- The next session includes at most 3 memories whose similarity to its first message is at least 0.2, and prints
  the score and the shared words as the reason each was included.
- Facts live in the `FactStore` file; slots, derivations and history live in a second file next to it (`.meta`).
  Both are written through a temp file and an atomic move, and read with a size cap.

```mermaid
flowchart LR
    S[Session's user messages] --> M[One model call: candidates]
    M --> R{Rules in code}
    R -->|inferred or transient| X1[Rejected]
    R -->|secret, card, ID| X2[Rejected]
    R -->|near-duplicate| D[Merged]
    R -->|same slot, new text| P[Replaced + history]
    R -->|otherwise| A[Added]
    A --> F[(Facts file)]
    P --> F
    F --> G{Relevant to first message?}
    G -->|score >= 0.2| N[Next session prompt]
    G -->|below| O[Left out]
```

**A scripted run.** This is the placeholder's output (canned candidates, not a measurement of any model):

```text
-- Session 1 --
First message: Hi, I am new here.
  memory used: (none)
Assistant: Noted!
Background pass:
  ADDED              The user works as a teacher. (new fact)
  ADDED              The user enjoys hiking on weekends. (new fact)
  ADDED              The user owns waterproof boots. (derived from: The user enjoys hiking on weekends.)
  ADDED              The user follows a vegetarian diet. (new fact)
  REJECTED_INFERRED  The user is a morning person. (the user did not say it)
  REJECTED_SECRET    (hidden) (matches the privacy filter)
  REJECTED_TRANSIENT The user is hungry right now. (not lasting)
Stored facts: [The user works as a teacher., The user enjoys hiking on weekends., The user owns waterproof boots., The user follows a vegetarian diet.]
History: []

-- Session 2 --
First message: Which job works best for me this year?
  memory used: The user works as a teacher. [similarity 0.26 >= 0.20, shares [works]]
Assistant: Noted!
Background pass:
  REPLACED           The user works as a nurse. (slot "job" changed from: The user works as a teacher.)
  MERGED             The user follows a vegetarian diet daily. (same as "The user follows a vegetarian diet." (similarity 0.89))
Stored facts: [The user enjoys hiking on weekends., The user owns waterproof boots., The user follows a vegetarian diet., The user works as a nurse. (previously: The user works as a teacher.)]
History: [The user works as a teacher. -> The user works as a nurse.]

-- Session 3 --
First message: Suggest a vegetarian dinner that fits my diet.
  memory used: The user follows a vegetarian diet. [similarity 0.41 >= 0.20, shares [diet, vegetarian]]
Assistant: Since you follow a vegetarian diet, try a mushroom risotto.
  forget "hiking": 2 fact(s) removed
Stored facts: [The user follows a vegetarian diet., The user works as a nurse. (previously: The user works as a teacher.)]
History: [The user works as a teacher. -> The user works as a nurse.]
```

**What to look for.**
- Session 1: the guess ("morning person"), the card number and the passing mood are all rejected, and the hiking
  boots are recorded as derived from the hiking fact.
- Session 2: the new job replaces the old one with a "previously" note and a history entry; the repeated diet fact
  is merged. Only the job fact is included in the prompt, because only it matches the first message.
- Session 3: only the diet fact is included. Forgetting "hiking" removes the hobby and the boots derived from it.

**Going deeper.**
- *The model's tags are claims, not facts.* "Stated" is whatever the model says it is. The rule is only as good as
  that tag, which is why the transcript holds the user's words alone and the privacy filter runs in code on
  whatever comes back.
- *Slots are a simplification.* A slot decides what counts as a contradiction (one job at a time). Real systems
  also handle facts that can both be true, and facts with dates.
- *Similarity is a blunt duplicate test.* With the placeholder embeddings, "same words" means duplicate; a real
  embedding model also merges paraphrases, and may merge two facts that differ by one important word.
- *Deleting is more than deleting a row.* Derived facts, history and notes all copy the original text, so
  `forget` has to follow every copy.

**Try this.**
- Lower `DUPLICATE_SIMILARITY` to 0.5 and watch distinct facts merge.
- Add a candidate with the slot `diet` and different text, and watch the replacement note appear.
- Add a candidate that says `inferred` but is true, and notice it is still rejected: the rule trades recall for
  trust.

**In production.** Run the pass off the request path and make it safe to repeat. Show users what is stored and why,
let them delete it, and keep the pattern filter as one layer, not the only one.

---

## Check yourself

- Why is stored memory an attack surface, and how does chapter 17 limit what gets saved?
- In chapter 92, which rules does the consolidation pass apply to a candidate fact, and why does code, not the
  model, apply them?
- A user changes jobs and later asks you to forget the old one. What happens to the new fact in chapter 92, and
  why?
- Chapters 15, 16, 39 and 40 each add model calls or searches. Which failure does each one buy you out of?
- Why can one search not answer a question whose second fact shares no words with it?

**Next:** [Part 6, context engineering](part6-context-engineering.md): keep the prompt small as runs get long.
