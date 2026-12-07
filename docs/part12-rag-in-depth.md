# Part 12 — RAG in depth: taking the retrieval pipeline apart

[Guide home](README.md) · Previous: [Part 11, beyond text](part11-multimodal.md)

[Part 5](part5-retrieval-and-memory.md) used retrieval as a whole: search, put the results in the prompt, answer from
them. This part takes that pipeline apart and looks at each stage on its own, on one shared corpus, so the numbers
from one chapter can be compared with the next.

```mermaid
flowchart LR
    D["documents"] --> C["47. chunk<br/>how text is split"]
    C --> I["index<br/>embed and store"]
    Q["question"] --> T["rewrite the query"]
    T --> S["search"]
    I --> S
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

**Read in this order: 47**, with the rest of this part's chapters added as they are built.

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

---

## Check yourself

- Why can every strategy have the same recall@3 and still produce different answers?
- What does parent-child retrieval search, and what does it hand to the model?
- When does overlap rescue a boundary answer, and when doesn't it?
