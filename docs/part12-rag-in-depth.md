# Part 12 — RAG in depth: taking the retrieval pipeline apart

[Guide home](README.md) · Previous: [Part 11, beyond text](part11-multimodal.md) · Next: [Part 13, Agentic RAG](part13-agentic-rag.md)

[Part 5](part5-retrieval-and-memory.md) used retrieval as a whole: search, put the results in the prompt, answer from
them. This part takes that pipeline apart and looks at each stage on its own, on one shared corpus, so the numbers
from one chapter can be compared with the next.

```mermaid
flowchart LR
    D["documents"] --> C["47. chunk<br/>how text is split"]
    C --> X["49. add context<br/>one model call per chunk"]
    X --> I["index<br/>embed and store"]
    Q["question"] --> W["50. make it standalone<br/>using the conversation"]
    W --> T["48. rewrite the query<br/>multi-query, HyDE, step-back"]
    T --> S["search"]
    I --> S
    U["51. access filter<br/>from the user, in code"] --> S
    G["52. graph of entities<br/>walk relationships"] --> A
    E["53. evaluate<br/>retrieval and generation, apart"] -.-> A
    S --> A["answer from<br/>the retrieved chunks"]
```

**The shared corpus.** The chapters in this part use 30 short internal documents of a fictional company, Fernhill
Software: policies, product pages, team pages and incident notes (`src/main/resources/corpus/`, loaded by
`rag.Corpus`). Each has frontmatter (id, title, date, product, region and access level) and a body of `##` sections.
Twenty labelled questions (`corpus/queries.json`) name the documents that answer each one and the phrases a
complete answer must contain, so every chapter can report the same metrics:

| Metric | What it measures |
|---|---|
| **recall@3** | The share of the relevant documents among the top 3 retrieved |
| **MRR** (mean reciprocal rank) | How high the first relevant document ranks: 1 for first place, 1/2 for second, ... averaged over the questions |
| **answer@3** | Whether one of the top 3 retrieved pieces of text holds the *complete* answer on its own |

The placeholder embedding model is `llm.ConceptEmbeddingModel` with this corpus's concepts ("holiday" and "leave",
"stolen" and "lost") plus hashed word dimensions, so both paraphrases and exact terms match without Ollama. With
`LLM_BACKEND=ollama`, the chapters use `OLLAMA_EMBEDDING_MODEL` instead.

**Read in this order: 47 → 53 → 48 → 49 → 50 → 51 → 52.** Chapter 53 comes second so you can measure every technique after it. (Its number is the highest in this part because it was written after the others.)

---

## 47. Chunking strategies — `rag.ChunkingLab`

**The idea.** Before anything can be retrieved, documents are split into *chunks*, and that choice decides what
retrieval can find. A chunk too small loses context; a chunk too big dilutes the match and wastes the prompt; a
boundary in the wrong place cuts an answer in half, and then no search can return it whole. This chapter indexes the
same corpus four ways and scores them side by side.

**How the sample does it.**
- Four chunkers behind one `Chunker` interface. Each `Chunk` has the text that is embedded and searched, and the
  *context* that is handed to the model when the chunk is retrieved:
  - **Fixed size with overlap** (240 characters, 40 overlapping): cut every 200 characters, regardless of meaning.
    The text searched and the context are the same.
  - **Recursive** (at most 240 characters): split by paragraph, then by sentence, then by word, and merge
    neighbours back up to the limit, like LangChain4j's `DocumentSplitters.recursive`.
  - **Sentence window**: search single sentences, but hand the model the sentence with one neighbour on each side.
  - **Parent-child** ("small to big"): search single sentences, but hand the model the whole `##` section the
    sentence belongs to.
- Each strategy's chunks are embedded with the same model into its own `InMemoryEmbeddingStore`.
- For every labelled question, the 10 best chunks are fetched. Their distinct documents give recall@3 and MRR, and
  the top 3 contexts give answer@3.
- `main` prints the table, then the *boundary question*: "How are refunds calculated for an annual plan cancelled
  after the first month?" Its answer sits in one sentence in the refund policy, with the two key phrases 81
  characters apart, right where a fixed-size chunk ends. Finally it answers that question from the best strategy's
  chunks, with chapter 12's grounded prompt.

**The flow, step by step.**
1. `Corpus.load()` reads the 30 documents and the 20 labelled questions from the classpath.
2. Each of the four chunkers splits every document. Fixed size makes 71 chunks of about 190 characters; the two
   sentence-based strategies make 213 sentences of about 56 characters each.
3. Every chunk's text is embedded and stored. Four indexes now exist side by side.
4. For each question, each index returns its 10 nearest chunks. The documents they come from are ranked in order
   of first appearance, and the top 3 contexts are checked for the complete answer.
5. The table prints. All four strategies find the right documents almost always (recall@3 0.95–1.00); they differ
   on answer@3: fixed size 0.90, recursive 1.00, sentence window and parent-child 0.95.
6. For the boundary question, each strategy's top 3 contexts (the ones the answer step would send) are searched
   for one that holds "refunded pro rata", and that context is checked for "minus a 10 percent early-termination
   fee". The fixed-size chunk ends mid-sentence (`CUT: "...every whole month
   lef"`); the other three are complete.
7. The answer step sends the top contexts from the best strategy (recursive) to the model, which cites
   `[p-refunds]`.

**Going deeper.**
- *Recall isn't the whole story.* Every strategy here finds the right document; what differs is whether the piece
  of text handed to the model contains the whole answer. That is why the chapter measures answer@3 as well, and why
  a retrieval eval that only checks document ids can look fine while answers are incomplete.
- *Small to search, big to read.* Small chunks embed precisely: one sentence is about one thing, so its vector
  isn't blurred by its neighbours. But the model needs surrounding context to answer well. Sentence windows and
  parent-child decouple the two, which is why they are popular in production systems.
- *Overlap is a patch, not a fix.* Overlap only saves an answer shorter than the overlap that straddles a boundary.
  Here the answer runs 121 characters, from "refunded pro rata" to the end of the fee, and the overlap is only 40,
  so the answer is still cut. Larger overlaps catch more such cases but duplicate more text into the index.
- *Structure is information.* Headings, paragraphs and list items are where authors put boundaries. Splitting on
  them (recursive, parent-child) keeps ideas whole; counting characters ignores them.

**What to look for.**
- The table: similar recall@3 for all four, but answer@3 0.90 for fixed size against 1.00 for recursive.
- `fixed 240/40  CUT: "...refunded pro rata: you get back the fees for every whole month lef"`: the answer cut in
  half by a chunk boundary.
- The chunk counts and sizes: the sentence-based strategies index three times as many, much smaller, pieces.

**Try this.**
- Set `FIXED_OVERLAP` to 100 and watch the boundary answer become complete, at the cost of more chunks.
- Make `RECURSIVE_MAX` 80 and see recall hold while answer@3 drops.
- Run with `LLM_BACKEND=ollama` and a real embedding model: do the strategies rank the same way?

**In production.**
- Chunk on structure first (headings, paragraphs, table rows, code blocks), and only then by size.
- Store each chunk's parent or neighbours with it, so you can search small and answer big without a second lookup.
- Measure answer completeness on your own questions, not just document recall, before changing the chunker.

## 48. Query transformations — `rag.QueryTransformRag`

**The idea.** People don't ask questions the way documents are written. "My machine got nicked on the train" and a
policy that says "lost or stolen devices must be reported" share almost no words and only a loose meaning, so a
search with the question as typed can miss the one document that answers it. A *query transformation* spends one
model call rewriting the question into something that searches better, before retrieval runs.

**How the sample does it.** It indexes the shared corpus with chapter 47's recursive chunker and compares four ways
of searching:
- **Plain**: the question as typed, the baseline.
- **Multi-query**: the model writes 3 other phrasings ("stolen laptop", "lost device report", ...), parsed with
  `TextLists.items`. The question and each phrasing are searched, and the rankings are fused with reciprocal rank
  fusion (`rag.RankFusion`, moved here from chapter 39 so both share it).
- **HyDE** (hypothetical document embeddings): the model writes a short passage that *would* answer the question,
  and that passage is searched instead. It may be invented; it only needs to sound like the documents.
- **Step-back**: the model writes the more general question behind this one (`QUESTION: What is the policy for lost
  or stolen work devices?`). Both questions are searched and their rankings interleaved, the general one first:
  its top hit, then the original's, then the general one's second, and so on.
- Every rewrite falls back to the plain question if the reply is blank or has no usable line. A HyDE passage is cut
  at 600 characters, and each rewritten query at 200.
- `main` scores each technique on recall@3 over two sets: the 20 shared questions, and 5 *hard* questions written
  the way people talk (slang, vague words, too much detail). It also prints the extra model calls each costs, and,
  for one hard question, what each technique searched and found.
- **Read the numbers as a demonstration, not a benchmark.** The hard questions were picked because plain search
  misses them, and the placeholder's rewrites are canned replies written for those 5 questions. For any other
  question, the 20 shared ones included, the placeholder returns nothing and every transform falls back to the
  plain query, so the shared-set scores are plain search's. Run with `LLM_BACKEND=ollama` to see what a real model's
  rewrites do.

**The flow, step by step.** For "my machine got nicked on the train, what now?":
1. **Plain** embeds the question and searches. "Machine", "nicked" and "train" match nothing useful; the top 3 are
   Ledger and incident pages, and `p-security` isn't among them.
2. **Multi-query**: one model call returns three phrasings. Each of the four strings is searched, giving four
   rankings, and RRF merges them. `p-security` is first in the three phrasings' lists but missing from the
   question's own, so it comes third: `inc-beacon-false-alerts`, at ranks 2 to 6 in all four lists, scores more.
   RRF rewards agreement over a single top rank.
3. **HyDE**: one model call returns "Lost or stolen devices, such as a work laptop, must be reported to the security
   team within 24 hours." That passage shares the security policy's own words, and `p-security` ranks first.
4. **Step-back**: one model call returns the general question. Its search puts `p-security` first, and the
   interleaving puts the original question's top hit (`ledger-overview`) second.
5. Over all five hard questions, recall@3 is 0.20 for plain, 0.80 for multi-query, and 1.00 for HyDE and step-back.
   On the 20 shared questions all four score 1.00, because the placeholder doesn't rewrite them and each transform
   falls back to the plain query. Each transform costs one extra model call per question.

**Going deeper.**
- *Why HyDE works.* A question and its answer look different: one is short and asks, the other states facts in the
  documents' own vocabulary. Embedding a plausible answer moves the search into "answer space", where the real
  document sits. The fake answer can be wrong in its details and still find the right document, because retrieval
  only needs the vocabulary and topic to match. The danger is a confidently wrong passage that points at the wrong
  topic.
- *Why multi-query uses fusion, and why step-back doesn't.* Multi-query's phrasings are peers, so RRF rewards the
  documents most of them agree on. Step-back's two queries aren't peers: the general one finds the principle, the
  original one adds specifics, and in the step-back paper both contexts go to the model. With only two lists, RRF
  lets a document that is mediocre in *both* outrank each list's top hit, which is exactly what happened in this
  sample's first version (step-back scored 0.20, the same as plain). Interleaving keeps both top hits in the top 3.
  Putting all the general question's results first scores the same here, but then the original question never
  reaches the top 3, and a general question that drifts off topic takes the whole top 3 with it.
- *The cost is a model call before every search.* That adds latency to every question, including the easy ones the
  shared set shows don't need it. Production systems often transform only when the first search comes back weak (a
  low top score, or a grader that says no, as in chapter 16).
- *Rewrites can drift.* A rewrite that changes the meaning ("refund" becoming "return policy") searches for the
  wrong thing confidently. Keeping the original question in the search set, as multi-query and step-back do here,
  limits the damage: step-back's interleaving always keeps the original question's top hit in the top 3.

**What to look for.**
- The table: on the hard questions only plain stays at 0.20. The shared column is plain search four times over,
  since the placeholder doesn't rewrite those questions.
- For the stolen-machine question, the `searched` line under each technique: the rewrites are what turn a miss into
  a hit.

**Try this.**
- Run with `LLM_BACKEND=ollama` and a real embedding model, where every question gets a real rewrite. Does the
  shared set still score the same?
- Ask your own vague question with `-Dexec.args="..."` and compare the four rankings.
- Change step-back to fuse with RRF and watch its hard-set recall drop to 0.20.

**In production.**
- Transform conditionally: search plainly first and rewrite only when the results look weak.
- Cache rewrites for repeated questions; they are a model call each time otherwise.
- Keep the rewritten queries with the original question in the request's trace, under the same privacy and
  retention rules as the question (they repeat its content), so a bad rewrite can be found when an answer goes wrong.
  Plain application logs get sizes and timings only, as chapter 31's observability does.

## 49. Contextual retrieval — `rag.ContextualRetrievalRag`

**The idea.** Chopping a document into chunks loses what the chunk was *about*. "Monitors above the plan limit are
paused, never billed." is a clear rule, but nothing in it says it belongs to Beacon's pricing page. Ask "What does
Beacon pricing say about going over the limit?" and a search has no word to connect the question to that chunk.
*Contextual retrieval* repairs this at indexing time: before a chunk is indexed, a model reads the whole document
and the chunk and writes a sentence or two placing the chunk ("This passage is from Beacon: pricing."). The context
is put in front of the chunk, and the pair is what gets embedded and keyword-indexed.

**How the sample does it.**
- It builds two indexes over the 30-document corpus with chapter 47's recursive chunker (77 chunks): a **plain** one,
  and a **contextual** one whose chunker (`ContextualChunker`) wraps the same chunker and makes one model call per
  chunk. The prompt carries the whole document and the chunk, each escaped inside its own tag (`<document>`,
  `<chunk>`), so text in either can't close the tag, and says both are data, not instructions. A document is cut at
  6,000 characters in the prompt.
- The context is **prepended**: the indexed text is `context + "\n" + chunk`. What the answering model gets back when
  the chunk is retrieved is still the original chunk, so the context improves *finding* without being mistaken for
  a fact in the document.
- Both indexes are searched with **hybrid search** (chapter 39's idea, here over chunks): the vector search and the
  keyword search (TF-IDF) each return 10 chunks, and reciprocal rank fusion (`rag.RankFusion`) merges them.
- Contexts are **cached** by a SHA-256 hash of the context prompt (the instructions, the document and the chunk), in
  `target/contextual-placeholder.tsv`, or `target/contextual-ollama-<model>.tsv` with Ollama (one file per backend and
  model, so the placeholder's contexts are never reused for a real model, nor one model's for another). A rerun makes
  no model calls, and `main` prints how many it made and how many came from the cache. Edit a document, or the
  prompt's wording, and only the affected chunks are generated again. The cache is saved even when a model call
  fails part-way, so the contexts already paid for are kept. A blank reply is not cached, so it is retried next time;
  the chunk is then indexed without context. A context is cut to one line of at most 300 characters. The cache holds
  at most 10,000 entries and drops the least recently used (contexts of edited documents age out), and a cache file
  larger than that could ever be is ignored rather than read into memory, as is one that is not valid UTF-8. The file is replaced by an atomic rename,
  so two runs at once never corrupt it; the last one to finish wins.
- The placeholder reads the document title from the prompt and answers `This passage is from the document "<title>".`
  for every chunk, so it needs no per-chunk script.
- `main` scores **answer@3** (a top-3 chunk holds the complete answer phrase) for each index, on the 20 shared
  questions and on 3 *ambiguous* questions. Document recall would hide the problem: another chunk of the right
  document usually reaches the top 3 anyway, while the chunk holding the answer does not.

**The flow, step by step.** For "What does Beacon pricing say about going over the limit?":
1. **Indexing.** For the chunk `beacon-pricing#r1` (`## Overage / Monitors above the plan limit are paused, never
   billed.`), the model is shown the whole pricing page and the chunk, and writes the context. The contextual
   index stores "This passage is from the document "Beacon: pricing". ## Overage Monitors above ...".
2. **Plain search.** The question's words are "Beacon", "pricing", "going over the limit". The chunk contains
   none of "Beacon" or "pricing", so the top 3 are `team-growth#r0` (it mentions pricing experiments),
   `ledger-overview#r1` and `ledger-pricing#r0`. The answer isn't there.
3. **Contextual search.** The same chunk now contains "Beacon" and "pricing", in the keyword index and in the
   embedding. It ranks first. The model is handed only the original chunk.
4. Over the 3 ambiguous questions, answer@3 is 0.00 for plain and 1.00 for contextual. On the 20 shared questions
   both score 0.85: those chunks mostly name their subject already, so context adds little.
5. The cost is 77 model calls the first time, none after, and a longer text to embed per chunk.

**Going deeper.**
- *Why it is an indexing-time fix.* Query transformation (chapter 48) pays a model call on every question.
  Contextual retrieval pays once per chunk, when the document is indexed, and every later search is as fast as a
  plain one. It suits corpora that are read far more often than they change.
- *Why both the embedding and the keywords need it.* Context helps the embedding place the chunk in the right
  topic, and gives the keyword index the product name and document title it never had. Published results (Anthropic's
  "contextual retrieval" write-up) found the keyword half adds a lot on top of embeddings alone.
- *The cost is real.* One call per chunk, each carrying the whole document, is the expensive part. Prompt caching
  of the document (the same prefix for every chunk of it) cuts it sharply with a hosted model; a local model has no
  such discount, hence the file cache here.
- *Contexts can be wrong.* A model may write a confident but wrong sentence ("a Courier passage" for a Beacon
  chunk), and that wrong context is now baked into the index. Keeping the original chunk as what the answering
  model sees limits the harm to *ranking*.
- *This placeholder is generous.* Its context is exactly the title, which is the missing word in these questions.
  A real model writes a different sentence: run with `LLM_BACKEND=ollama` and compare.

**What to look for.**
- The table: the ambiguous column goes from 0.00 to 1.00, and the shared column does not move.
- The line above the table: the first run makes 77 calls, the second run 0 calls and 77 cached.
- For the Beacon question, `plain` and `contextual` top 3: only the second holds `beacon-pricing#r1`.

**Try this.**
- Delete `target/contextual-placeholder.tsv` and rerun to see the 77 calls again.
- Ask your own question with `-Dexec.args="Courier pricing: when do I pay?"` and compare the two lists.
- Change the placeholder to return a *wrong* title, delete `target/contextual-placeholder.tsv` (the cache is keyed by
  the prompt, not by the code that answers it, so it would hand back the old contexts), and watch the ambiguous score
  fall.

**In production.**
- Generate contexts in a batch job when documents change, not at query time, and store them with the chunks.
- Use prompt caching for the document part of the prompt and cap the context length, as here.
- Treat contexts as derived data: they repeat document content, so they carry the document's access level and
  retention rules.

---

## 50. Conversational RAG — `rag.ConversationalRag`

**The idea.** People ask follow-ups. "Does that apply to freelancers too?" is a perfectly good question in a
conversation about leave and no question at all to a search engine: "that" is defined by the earlier turns, and the
search sees only the last message. *Conversational RAG* rewrites each follow-up into a **standalone question**
("Do contractors get paid annual leave, like employees?") using the recent conversation, and searches with that.
The same idea as chapter 48's query rewriting, but the extra context the rewrite needs is the conversation.

**How the sample does it.**
- `ConversationalRag` indexes the shared corpus plus one extra document, `p-contractors` (the contractor policy, in
  the corpus file format), with chapter 47's recursive chunker. The extra document lives in the sample, so the
  numbers in chapters 47 to 49 don't move.
- A `Conversation` keeps the last 4 messages (two questions and two answers) word for word, as chapter 11 does;
  unlike chapter 11 it doesn't summarise what falls off, since a rewrite only needs the recent turns.
- **Turn 1 costs no rewrite call**: with no history there is nothing to resolve. Later turns make one model call.
  The prompt holds the conversation and the question, each escaped inside its own tag, says they are data, and asks
  for one line, `QUESTION: ...`, parsed with `llm.Replies`. A remembered message is cut at 400 characters in the
  prompt, and the rewrite at 300. A blank reply, or one with no `QUESTION:` line, falls back to the question as typed.
- The standalone question is searched, and the top 3 chunks go to chapter 12's grounded prompt (answer only from
  the documents, cite `[doc-id]`, refuse otherwise). The answer is stored in the history.
- `main` runs the same three scripted turns twice, **with** and **without** rewriting, printing for each turn the raw
  question, what was searched, the retrieved documents and the answer.
- The placeholder has a rewrite for each follow-up, and an answer for each set of retrieved text (anything else
  gets the refusal), so a turn answers only if retrieval found the right text.

**The flow, step by step.** The conversation is "How many days of paid annual leave do I get?", then "What happens to
the ones I don't use?", then "Does that apply to freelancers too?".
1. **Turn 1** is searched as typed and finds `p-leave`: 25 days [p-leave]. No rewrite call.
2. **Turn 2, with rewriting.** The model sees the conversation and writes "What happens to unused annual leave days
   at the end of the year?". That finds the carry-over section of `p-leave`: up to 5 days carry over.
   **Without rewriting**, "the ones I don't use" matches nothing; the top documents are `ledger-overview` and
   `p-expenses`, and the answer is the refusal.
3. **Turn 3, with rewriting.** "that" and "freelancers" become "Do contractors get paid annual leave, like
   employees?", which finds `p-contractors`: no paid annual leave [p-contractors]. **Without**, the top
   documents are incident notes and `p-expenses`, and again the refusal.
4. With rewriting all three turns are answered, with two rewrite calls in total; without it only the first is.

**Going deeper.**
- *Why not just send the whole conversation to the search?* Older turns dilute the query: a long history
  matches many documents weakly. A rewrite keeps only what the last question needs. Searching the question
  plus the previous one is a cheaper heuristic that breaks as soon as the referent is two turns back.
- *Rewrites drift.* A rewrite can add something the user never said. The answer prompt receives the standalone
  question, so a wrong rewrite shows up in the answer; showing it to the user ("Searching for: ...") is a cheap
  check.
- *When not to rewrite.* A question that is already standalone ("How many days of leave?") gains nothing and costs
  a call. A cheap check, such as a pronoun or very short question, can skip it. The sample skips only turn 1.
- *The history is untrusted.* Earlier answers include document text, so they are escaped inside the prompt as
  data, like the question, and each message is put on one line, so text in an answer can't pose as a `User:` turn.
  The rewrite is model text written from that history, and it becomes the question the answering prompt sees: it is
  capped, escaped there too, and printed, but a document that steers the rewrite steers the question. See chapter
  35's indirect prompt injection.

**What to look for.**
- The two blocks: the same three questions, with the rewriting block answered and the other mostly refusing.
- The `searched` line for turns 2 and 3: the rewrite is the only thing that changed.

**Try this.**
- Ask your own question with `-Dexec.args="..."`: a single question has no history, so no rewrite happens.
- Run with `LLM_BACKEND=ollama` and a real model: are its rewrites as good as the canned ones?
- Make the rewrite reply empty and watch turns 2 and 3 fall back to the raw question.

**In production.**
- Show the standalone question to the user, and log its size, not its text (it repeats the question).
- Skip the rewrite for questions that are already standalone, and cache it per conversation turn.
- Keep the history short and bounded, and drop it when a new topic starts.

---

## 51. Metadata filters and access control — `rag.FilteredRag`

**The idea.** A vector search ranks by meaning, so "What changed in the EU refund rules in 2025?" can happily return
a 2026 incident, a US note or a document the person asking is not allowed to read. Chunks carry *metadata* (product,
region, year, access level), and a search can be restricted to chunks whose metadata matches. That one mechanism does
two different jobs:
- **Self-query** is about *relevance*. The question itself states the filters ("EU", "2025"), so a model extracts them
  and only matching chunks are searched. If the model gets it wrong, the answer is worse, but nothing leaks.
- **Access control** is about *permission*. What a user may read is a fact about the user, not about the question, so
  it is decided **in code**, applied **inside the search** before chunks are ranked, and **never left to the model**.
  If this goes wrong, restricted text leaks. The two are kept apart on purpose.

**How the sample does it.**
- Each chunk is stored with metadata `product`, `region`, `year` (a number), `access` and its chunk id, as LangChain4j
  `Metadata` on the `TextSegment`. The search is an `EmbeddingSearchRequest` with a `Filter` built by
  `MetadataFilterBuilder` (`metadataKey("region").isIn(...)`, `.and(...)`); the in-memory store applies it before
  it returns the top matches.
- The sample indexes the shared corpus plus one restricted document, `legal-eu-refunds` (a legal memo on the 2025 EU
  refund change), kept in the sample so the numbers in the earlier chapters don't move.
- **Self-query.** One model call gets the question (escaped inside its tag, "data, not instructions") and the allowed
  keys and values, read only from the documents *this user* may read (`vocabulary(user)`), since a value that occurs
  only in restricted documents (region `us`, year 2026 here) would tell a contractor those documents exist. It replies
  with a `FILTERS:` JSON line and a `QUERY:` line, parsed with `llm.Replies`. `parse` keeps only `product`, `year` and
  `region`, only when the value is one of the user's known values (a string in any case, or a four-digit year), and
  drops everything else: unknown keys like `access`, an invented product, nested values, a non-object, bad JSON, a
  `FILTERS` line over 500 characters. A blank or missing `QUERY:` falls back to the question; the query is cut at 300
  characters. The cleaned query is only searched: the answer step gets the question as asked.
- **Matching rules.** A `product` filter also matches documents whose product is `all`, and a `region` filter also
  matches `global` ones, because a global refund policy applies in the EU too. `year` is the year of the document's date.
- **Access control.** `EMPLOYEE` may read `public`, `internal` and `restricted`; `CONTRACTOR` only `public`. The access
  clause is built from the *user*, is always the first clause of the filter, and the model's clauses are only
  `and`-ed onto it, so they can narrow a search but never widen it. A user who may read nothing gets no results,
  without searching.
- `main` asks the same question as both users and prints the filters, the cleaned query, the documents and how many are
  restricted, then the answer. The placeholder has one self-query rule for this question, and answers keyed to the
  documents that were retrieved.

**The flow, step by step.** For "What changed in the EU refund rules in 2025?":
1. **Self-query.** The model replies `FILTERS: {"region": "eu", "year": 2025}` and `QUERY: refund rules changes`. Both
   values are known, so both are kept.
2. **Employee.** The filter is `access in {public, internal, restricted}` and `region in {eu, global}` and `year = 2025`.
   The search returns chunks of `p-refunds` (global, 2025, public) and `legal-eu-refunds` (EU, 2025, restricted).
   The answer comes from the memo: a 14-day right of withdrawal and refunds within 5 business days, not 10.
3. **Contractor.** Every document a contractor may read is `global`, so their prompt offers no region and `parse` drops
   `eu`: the filters are only `year=2025`, and the access clause is `access in {public}`. The memo's chunks can't match, so
   the top documents are only `p-refunds`, and the answer is the general 30-day guarantee. Nothing tells the contractor
   the memo exists.
4. **A hostile filter.** If the model's reply asked for `{"access": "restricted"}`, `parse` drops the key, and even if it
   didn't, the contractor's access clause would still apply. The test `contractorNeverGetsRestrictedChunkEvenWhenModelAsks` does this.

**Going deeper.**
- *Why filter before ranking, not after.* Filtering the top 10 afterwards can leave 2 results, or none, and it means
  restricted text was retrieved, scored and held in memory for a user who may not see it. A pre-filter makes it
  impossible to retrieve. It also makes the "no result" case honest: the search simply has fewer chunks to choose from.
- *Why the model must never decide access.* A model can be talked into anything by the question or by a retrieved
  document (chapter 35). Access rules belong where they can be tested and audited: a function of the user's identity,
  which the application, not the conversation, supplies.
- *A wrong self-query filter is a recall problem.* If the model writes `year: 2024` the right document is filtered out.
  Validating against known values catches invented values but not a wrong, valid one. Production systems often fall back
  to an unfiltered search when a filtered one returns too little.
- *Metadata is only as good as the ingestion.* Filters work if every chunk got the right `region`, `year` and `access`
  when it was indexed; a chunk with no `access` value should be treated as restricted, not public.
- *Leaks through the answer path.* The filter protects retrieval. Anything else that can see restricted text, a cache,
  a log or a shared conversation memory, has to apply the same rule. So does the self-query prompt: the values it offers
  are metadata, and metadata of documents a user may not read is itself restricted.

**What to look for.**
- The two blocks side by side: same question, same filters, different documents, different answer.
- The `(1 restricted)` against `(0 restricted)` count.

**Try this.**
- Ask a question with no EU or year words with `-Dexec.args="..."`: the placeholder returns no filters, so the search covers
  everything the user may read.
- Add a `MANAGER` user that may read `internal` but not `restricted` and see what changes.
- Make the placeholder return `{"region": "mars"}` and watch the filter disappear.

**In production.**
- Take the user's identity from your authentication layer, never from the request body or the conversation, and test
  that a user without access never receives a restricted chunk, with a test that fails if the access clause is removed.
- Use a vector store with native metadata filtering and index the filtered fields.
- Log the filters used (they are not the question), and alert on searches that return nothing under a filter.

---

## 52. GraphRAG — `rag.GraphRag`

**The idea.** Vector search finds passages that *look like* the question. Some questions aren't answered by any
passage: "Which teams does Growth warn before large campaigns, and who leads them?" needs the Growth page, an incident
note, and two other teams' pages, joined by the names they share. *GraphRAG* does that joining at index time. A model
reads each document and writes down its relationships as triples (`Growth | warns | Platform`); the triples form a
graph; a question that names something in the graph is answered by *walking* from it. Broad questions that name
nothing ("What are the main risks across teams?") are answered from model-written **summaries of connected groups**.

**How the sample does it.**
- **Indexing.** One model call per document (30) asks for `subject | relation | object` lines. `parseTriples` keeps
  lines with exactly three non-blank parts (a bullet or number in front is removed), skips the rest, cuts a reply
  at 30 triples, and rejects names over 80 characters and relations over 60. Names are **normalized** (lower case, runs
  of punctuation to one space, accents composed, a leading "the" dropped), so "Payments Service" and "payments service" are one node;
  the first spelling is what's shown. Each edge keeps its **source document id**. The graph is a map of adjacency
  lists, refuses self-loops, repeats and empty names, and stops at 2,000 edges.
- **Local questions** name an entity: `entitiesIn` finds the entities whose names appear as whole words. A
  breadth-first walk follows edges in either direction up to **2 hops**, expanding each entity once so a cycle ends
  the walk. At most 40 edges are grouped by source document and given to chapter 12's grounded prompt, so the
  documents the answer **cites are exactly the documents of the edges used** (computed in code, not read from the model's reply).
- **Global questions** name no entity. The connected components of the graph (a walk that visits each entity once)
  with at least 3 entities each get one model-written summary, made the first time it's needed and then kept; at
  most the 10 largest groups are used, so a graph of many small groups can't turn one question into hundreds of
  model calls and an oversized prompt. The answer is written from those summaries, cited `group-1`, `group-2`, ....
- **Comparison.** `main` asks each of three relationship questions of both the graph and a vector index
  (chapter 47's recursive chunks, top 5), and prints the documents each used and their recall against the documents
  that hold the evidence. Question 3 is a control: one document holds the whole answer.
- The placeholder extracts canned triples, written from what the documents say, for 8 documents; its replies include a
  line that isn't a triple, so you see the skip count (9). Its answers are given **only when the context holds every
  fact the answer states**, as prose or as triples, so what retrieval found decides whether an answer is given. The
  exception is the global question, which it answers only from group summaries (see step 7).
- Like chapters 47 to 50, the sample indexes every document whatever its `access` value; there are no users here.
  Three of the documents behind its answers are `restricted` incident notes (`inc-eu-latency`, `inc-double-charge`,
  `inc-cert-expiry`).
- Every prompt escapes its untrusted text inside a tag and says it is data (document text in extraction,
  relationship lines in a summary).

**The flow, step by step.** Question: "Which teams does Growth warn before large campaigns, and who leads them?"
1. **Index.** Extraction over the 30 documents gives 27 edges over 29 entities, for example `Growth | led by | Hannah
   Schmidt` (`team-growth`), `Growth | warns | Platform` (`inc-eu-latency`) and `Platform | led by | Amara Okafor`
   (`team-platform`).
2. **Find the entity.** "growth" is in the graph. The question has no other entity name.
3. **Walk.** Hop 1 from Growth: its leader, its campaigns, and Platform and SRE. Hop 2 from Platform and SRE: their
   leaders. That is 13 edges from four documents: `team-growth`, `inc-eu-latency`, `team-platform`, `team-sre`.
4. **Answer** with those edges as context: Growth warns Platform (led by Amara Okafor) and SRE (led by Tomás
   Rivera), citing the three team pages. Recall of the evidence documents: **1.00**.
5. **Vector RAG** retrieves five chunks from `team-sre`, `team-growth`, `team-security`, `team-payments` and
   `team-platform`: the mission and people section of each team page. The Growth chunk it gets is not the one that
   says large campaigns are announced to Platform and SRE, and it misses the incident note, so it never sees the
   warning and refuses: recall **0.75** (recall counts documents, so `team-growth` counts as found even though the
   chunk that mattered wasn't).
6. **Question 2**, "Which products use the same payment providers as the Payments team?", is answered by walking
   Payments to Stripe and PayPal and on to Ledger (graph recall 1.00); vector RAG finds `team-payments` but not
   `ledger-integrations` (0.50). **Question 3**, one team and its leader in one document, is answered by both.
7. **Global.** "What are the main risks across teams?" names no entity. Four groups have 3 entities or more (campaigns,
   payments, security, the certificate incident); each is summarized once, and the answer cites `group-1` to `group-4`.
   Vector RAG refuses here by construction: the placeholder answers this question only from group summaries, which
   vector RAG never has. A real model would list whatever risks its five chunks mention, from at most five documents.

**Going deeper.**
- *What the graph buys.* Multi-hop joins by name (Growth to Platform to Amara Okafor) and an answer whose citations are the
  evidence edges. A vector search matches words in one passage and has no notion that "Platform" in one document is
  "Platform" in another.
- *What it costs.* One extraction call per document (more as the corpus grows), an index to keep in step with the
  documents, and every extraction error becomes a wrong edge. Extraction quality is the whole game: a missed
  relation can't be walked, a wrongly merged name joins two things that should be apart. Because names merge across
  documents, any document can add edges to any entity (`Payments | led by | someone else`): the escaping keeps
  injected text from posing as instructions, but not from becoming a wrong fact, so keep each edge's source in view.
- *Normalization is a design decision.* Merging "Payments Service" with "payments service" is safe; merging "Payments"
  with "Payments team" or "Stripe" with "stripe.com" needs an alias table or an entity-resolution step, which the sample doesn't do.
- *Local versus global is a routing question.* Here it is "does the question name an entity?". Real systems often ask a
  model, or combine both answers. Global answers are only as good as the group summaries, and a summary is a
  model's reading of edges, not of the documents.
- *The walk's limits are the safety valves:* depth 2, at most 40 edges, at most 2,000 edges in the graph. A
  hub entity with hundreds of edges would flood the prompt; real graphs weight or prune edges.
- *Where the placeholder flatters the graph.* Its triples are written for these questions from what the documents
  say. A real model's extraction is noisier. Run with `LLM_BACKEND=ollama` and compare recall.

**What to look for.**
- The graph line: 29 entities, 27 edges, 30 calls, and 9 reply lines that weren't triples.
- For each question, `cites [...]` for the graph against `docs [...]` for vector RAG, with the recall in brackets.
- The control question, where both answer: graph retrieval isn't a replacement for vector search.

**Try this.**
- Ask your own question with `-Dexec.args="Who leads Platform?"`: a question that names an entity is local; the
  recall brackets disappear because the question has no labelled evidence.
- Change `DEPTH` to 1 and watch the leaders drop out of question 1.
- Add a triple that closes a cycle and check that the walk still ends.

**In production.**
- Keep the edge's source document and a confidence with it, and re-extract only the documents that changed.
- Resolve entities (aliases, IDs) before merging nodes, and review the highest-degree nodes by hand.
- Apply chapter 51's access filter to edges as well: an edge from a restricted document is restricted too. Here that
  would drop `Growth | warns | Platform` (from `inc-eu-latency`) for a user who may not read restricted documents.
  A group summary is restricted if any of its edges is, so build summaries per access level, or from permitted edges only.

---

## 53. Evaluating RAG — `rag.RagEvaluator`

**The idea.** When a RAG answer is wrong, two different things may have failed. *Retrieval* may have fetched the
wrong text, or *generation* may have said something the right text doesn't support. A single "was the answer good?"
score can't tell them apart, and the fix for each is different (better chunking or query rewriting for the first;
a stricter prompt or a better model for the second). So measure them separately:
- **Retrieval**, with no model at all: for each question the documents that answer it are labelled in advance, and
  the retrieved documents are compared with them: **recall@k** (how many of the right documents are in the top k) and
  **MRR** (how high the first right document ranks).
- **Generation**, scored by an LLM **judge** that must reply `SCORE: 0-2` and `REASON:`: the **RAG triad**.
  *Context relevance*: was the fetched text useful for the question? *Groundedness*: is every sentence of the answer
  supported by the fetched text? *Answer relevance*: does the answer address the question?
- **Citation precision**, in code, no model: of the documents the answer cites (`[doc-id]`), how many were
  actually in the context it was given. A citation to a document it never saw is a made-up source.

**How the sample does it.**
- A pipeline is any `Function<String, RagResult>`; a `RagResult` holds the answer, the retrieved chunks (each with its
  document id) and the cited ids. Two small adapters wrap **chapter 12's** `RagAgent` (keyword search) and
  **chapter 15's** `EmbeddingRagAgent` (rewrite, vector search, rerank) over the same handbook, so the evaluator needs
  no change to either.
- **Groundedness is judged one sentence at a time**, against the context alone (the question is shown too, so a
  short sentence like "No." can be judged). The score is the mean of the per-sentence scores over 2, and every
  sentence the judge scores 0 is reported **by name**, so you see *which* claim was unsupported, not just that
  something was. At most 10 sentences of 500 characters or less are judged; a sentence past the 10th, or a longer
  one, gets no judge call and counts as unsupported (fail closed), so a long answer can't hide a claim the judge
  never read.
- A judge reply is parsed with `llm.Replies`: the first `SCORE:` line, starting with 0, 1 or 2 (`2`, `2.`, `2/2`,
  `**SCORE: 2**`). Anything else ("3", "-1", "1.5", "2.0", "two", a fullwidth digit, nothing) is **unreadable**: it
  scores 0, is counted in the report's `unread` column, and for groundedness fails closed (the sentence is treated
  as unsupported).
- A refusal has no answer to judge: it makes no judge call, and the question prints `refused (no answer to judge)`.
  Only the exact refusal both pipelines are told to give ("I don't know: none of the documents cover that.") or a
  blank answer counts; an answer that merely *starts* "I don't know" is judged, so it can't skip the check.
  Retrieval is still scored.
- A case whose pipeline or judge throws is printed as `FAILED (<exception class>)` and left out of the averages and of
  `answered`; the report then adds `scored n of m cases`, and the other cases are kept.
- Averages of the triad and citations are over the *answered* questions only, so a pipeline that refuses the hard
  questions can score higher than one that tries them: always read those columns next to `answered`. In the sample
  the two pipelines answer *different* pairs of questions.
- Every judge prompt escapes the question, the context, the sentence and the answer inside their own tags and says
  they are data, not instructions, to be ignored as instructions; long inputs are cut (context and answer 4,000
  characters). This lowers the risk of an answer or a document talking the judge into a score, but can't rule it
  out: the scores are evidence, not a control.
- `main` evaluates both pipelines on four labelled questions and prints each question's retrieval and scores, then a
  summary table. **One unsupported sentence is planted**: the embedding pipeline's answer to the leave question
  gets "Unused days are also paid out in cash every January." appended, which no document says. The sample's
  judge is a canned placeholder that marks exactly that sentence 0; a real judge reads the texts.

**The flow, step by step.**
1. **Retrieval.** The keyword pipeline finds the leave and remote-work pages but nothing for the USB question (no
   shared words); the embedding pipeline finds the leave and security pages, and nothing for working from home.
   Each scores recall@2 0.75 and MRR 0.75 over the four questions. The numbers are equal but the failures are different.
2. **Answers.** Each pipeline's canned model answers two questions and refuses two; the refusals are counted as
   `answered 2/4`, not as zero scores.
3. **Triad.** For an answered question the judge is called once for context relevance, once per sentence for
   groundedness and once for answer relevance: 6 calls for the keyword pipeline, 8 for the embedding one (both of
   its answers have two sentences: the planted one, and "No. USB drives ...", where "No." is a sentence).
4. **The planted sentence.** The embedding pipeline's leave answer has two sentences. The first is supported (score 2),
   the second is not (score 0): groundedness is 0.50 for that question, 0.75 averaged over its two answers, and the
   report prints `UNSUPPORTED: Unused days are also paid out in cash every January.`
5. **Citations.** Both pipelines cite only documents they retrieved: precision 1.00.
6. **Reading the table.** Equal retrieval, but the embedding pipeline's lower groundedness is a *generation* problem. Changing
   the retriever would not fix it.

**Going deeper.**
- *Why judge sentences, not the whole answer.* An answer with one invented sentence among five true ones gets a
  high overall score from a judge reading it whole. Per-sentence judging turns "mostly fine" into a list of claims
  to check, and lets a pipeline be gated on "no unsupported sentence".
- *Judges are models and can be wrong.* They favour fluent text, long answers and their own style. Use a different
  model from the generator, check a sample of verdicts by hand, and treat a score as evidence, not truth. The sample counts unreadable replies for that reason.
- *Labelled documents are the expensive part.* Recall and MRR need someone to say which documents answer each question
  (`corpus/queries.json` does that for the shared corpus). Keep the set small, varied and versioned; a pipeline
  tuned to its own eval set looks better than it is.
- *Retrieval metrics do not see chunking.* Recall is over documents, so a pipeline can score 1.00 while the answering
  chunk is the wrong one; chapter 47's answer@3 looks at the text instead.
- *Citation precision checks that the source was given, not that it supports the sentence.* Groundedness covers that.

**What to look for.**
- The two retrieval columns equal and the groundedness column different: that is the diagnosis.
- `UNSUPPORTED:` under the embedding pipeline's leave question, and nowhere else.
- `refused (no answer to judge)` lines, and the `answered 2/4` they cause.

**Try this.**
- Ask your own question with `-Dexec.args="..."`: it has no labelled documents, so recall and MRR show `n/a`, but the triad is judged.
- Change the planted sentence to something the handbook supports and watch the report go clean.
- Make the judge placeholder reply `SCORE: 3` and see the `unread` count and the fail-closed groundedness.

**In production.**
- Run the evaluator in CI on a fixed labelled set and fail the build when recall, groundedness or citation precision drops.
- Sample live traffic, judge it offline, and keep the judge's prompts and model version with the scores so results stay comparable.
- Log the scores and sizes, never the question or answer text (chapter 31's rule).

---

## Check yourself

- Why can every strategy have the same recall@3 and still produce different answers?
- What does parent-child retrieval search, and what does it hand to the model?
- When does overlap rescue a boundary answer, and when doesn't it?
- Why does HyDE search with a made-up answer, and why can that still find the right document?
- Multi-query fuses its searches with RRF; step-back doesn't. Why?
- Why is the context put in front of the chunk for indexing, but not shown to the answering model?
- Why does answer@3 expose the problem that document recall hides?
- Why does turn 1 of a conversation need no rewrite call?
- What does the rewrite prompt treat as data, and why?
- Why is the access filter applied inside the search rather than to its results, and why not by the model?
- What does `parse` do with a `FILTERS` reply that includes `{"access": "restricted"}`?
- Why are the documents a graph answer cites taken from the edges used, not from the model's reply?
- Which kind of question is answered from group summaries, and what can go wrong with a summary?
- Two pipelines have the same recall@2 but different groundedness. Which part of each should you work on?
- Why is groundedness judged one sentence at a time, and what does the evaluator do with a judge reply it cannot read?

**Next:** [Part 13, Agentic RAG](part13-agentic-rag.md): the model decides when and how to retrieve.
