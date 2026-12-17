# Fabric Intent Extractor

> Testers: see [TESTER-GUIDE.md](TESTER-GUIDE.md) for a quick run guide.

A console Java application that extracts fabric-advice requests written in Vietnamese. It is stage 1 of the fabric-advice pipeline. The output is an envelope with `status`, `result` and `message`. `result` holds `intent`, `preferences`, `constraints` and `unmapped_terms` for the query stage to use.

Stage 2 (matching and ranking the fabrics in the database) is described in [Stage 2: ranking fabrics](#stage-2-ranking-fabrics). Stage 3 (AI analysis of the top 5) is described in [Stage 3: analysis from top 5](#stage-3-analysis-from-top-5).

## Run in Bash on Linux or WSL

Open the folder that contains `pom.xml`. The project uses JDK 21 and Maven. Check which Java version Maven uses:

```bash
mvn -v
```

Run the JUnit tests and print the sample JSON:

```bash
mvn clean test
mvn -q compile exec:java -Dexec.args=--demo
```

The JUnit tests use scripted model responses. `--demo` reads a bundled sample JSON, so both commands work while `llama-server` is off. The CLI writes prompts and error messages to `stderr` and the result JSON to `stdout`.

In IntelliJ IDEA, open the project from `pom.xml` and press **Alt + F12** to open the Terminal. If you are at a Windows prompt, type `wsl` to enter Bash, then check with `ls pom.xml`.

## Run with a real Llama model

In the first Bash tab, run `llama-server` from the folder that contains the binary:

```bash
./llama-server -hf bartowski/Llama-3.2-3B-Instruct-GGUF:Q4_K_M \
  --host 127.0.0.1 --port 8080 --ctx-size 8192 --parallel 1
```

Keep this tab open. `--ctx-size 8192` fits the prompt, the schema and one repair retry. On first start the server may download the model from Hugging Face. If you start the server with `--api-key`, set the `LLAMA_API_KEY` environment variable for the program.

In the second Bash tab, in the folder that contains `pom.xml`, check the server:

```bash
curl -fsS http://127.0.0.1:8080/health
```

When you see `{"status":"ok"}`, run:

```bash
mvn -q compile exec:java
```

Type one sentence and press Enter. Run the command again for each test case. For a different address, set `LLAMA_BASE_URL` (default `http://127.0.0.1:8080`). Set `LLAMA_MODEL` if the server requires a model name.

## Run with the DeepSeek API instead of a local model

Add the `--deepseek` flag to any command; no `llama-server` is needed:

```bash
export DEEPSEEK_API_KEY=sk-...
# Optional: export DEEPSEEK_MODEL=deepseek-flash   (default; use deepseek-v4-pro or another model if available)
# Optional: export DEEPSEEK_BASE_URL=https://api.deepseek.com
# Optional: export DEEPSEEK_TIMEOUT_SECONDS=180
mvn -q compile exec:java -Dexec.args="--deepseek --search --analyze"
```

The flag can be placed anywhere in the arguments. Without `--deepseek`, local `llama-server` is used as before. `LLM_PROVIDER=deepseek` also works as an environment-only switch, and `LLM_PROVIDER=llama` forces local mode unless `--deepseek` is passed. DeepSeek works for all modes that call the model (`--search`, `--search --analyze`, `--eval`, no-argument mode). Stage 1/2 JSON requests use DeepSeek JSON mode (`response_format: json_object`) and append the JSON schema to the system prompt because DeepSeek does not accept the llama.cpp `json_schema` format. Stage 3 sends a plain-text request. Thinking mode is disabled for speed.

Customer sentences are sent to the DeepSeek cloud when this provider is selected. Do not use it with sensitive customer data unless that is allowed. `pending-mappings.jsonl` and logs stay local.

## Model call statistics

After every model call, stderr prints one line with the request parameters, elapsed time, token usage and throughput, for example:

```text
[AI] provider=deepseek model=deepseek-flash endpoint=https://api.deepseek.com/chat/completions max_tokens=4096 temperature=0.0 thinking=disabled time=2.31s prompt_tokens=1234 completion_tokens=231 total_tokens=1465 tokens/s=633.8 cache_hit_tokens=800 cache_miss_tokens=434
```

- DeepSeek returns `prompt_tokens`, `completion_tokens`, `total_tokens` and cache hit/miss counts; local `llama-server` prints token counts when its response includes `usage`.
- `tokens/s` is end-to-end `total_tokens / elapsed time`, including prompt processing and network time.
- `--demo --analyze` makes no model call and prints no stats line.
- The API key is never printed.

## Structure

The Java packages are under `src/main/java/vn/fabricadvisor/extractor`.

| Location | Responsibility |
| --- | --- |
| `cli/FabricExtractorCli.java` | Reads the input sentence (UTF-8, multi-line allowed) and prints the result envelope. Exit code 1 only on `failed`. |
| `catalog/KeywordCatalog.java` | Looks up Vietnamese phrases and canonical ids in the catalog. |
| `service/IntentExtractor.java` | Orchestration: asks the model to list phrases, translates phrases to ids, assembles and validates the result, retries the model once on error. |
| `dataset/` | `GoldenEvaluator` scores the golden set (`--eval`); `MappingReview` reviews pending phrases (`--review`). |
| `ai/SchemaRefs.java` | Replaces `$ref` with the referenced content before the schema is sent to llama.cpp. |
| `service/RankingAnalyzer.java` | Stage 3: sends only the top 5 ranked matches to the model and returns a Vietnamese analysis paragraph; fixed messages (no model call) for `no_match` and `unsupported_advice_type`. |
| `service/ResultAssembler.java` | Places each id into the right result field by group and role. |
| `service/ResultRules.java` | Validation and auto-fix rules (negation, duplicates, sewing-request intent, shape per advice type). |
| `service/DraftSchema.java` | Step 1 schema: the `mentions` list (verbatim phrase, group, role) plus the price fields. |
| `service/PhraseTranslator.java` | Translates phrases to ids: catalog alias match first, then one model call for all unfamiliar phrases; each phrase may only pick an id from its own group, or `none`. |
| `service/Mapping.java`, `MappingListener.java`, `JsonlMappingLog.java` | Evidence for each id, and the `pending-mappings.jsonl` file that records phrases the model had to translate or could not translate. |
| `catalog/KeywordDescriptions.java` | Per-id descriptions shown to the model during translation; checked against the catalog at startup. |
| `service/ExtractionResultNormalizer.java` | Fills default values for optional fields the model left empty in the draft. |
| `service/ExtractionOutcome.java` | Result envelope with status `ok`, `needs_clarification`, `out_of_scope` or `failed`. |
| `service/PriceMentions.java` and `service/VietnameseNumberWords.java` | Read prices from the original sentence: `200k`, `1tr2`, `hai trăm nghìn` (two hundred thousand), `từ … đến …` (from … to …), `trở lên` (or more). |
| `service/PriceEvidence.java` | Checks the model's prices against the original sentence and locks the price with `const` in the schema when the sentence is unambiguous. |
| `ai/LanguageModel.java`, `ai/LlamaCppLanguageModel.java`, `ai/DeepSeekLanguageModel.java` | Model interface, local `llama-server` client, and DeepSeek chat completions client (`LLM_PROVIDER=deepseek`). |
| `search/` | Stage 2: `FabricCsv` (reads the demo fabrics and checks every tag against the catalog), `SqliteFabricStore` + `CandidateQuery` (SQL filters), `SearchRequest` (what the customer asked for), `FabricRanker` (points table), `FabricSearch` (entry point). |
| `src/main/resources/search/` | `schema.sql` (two tables) and `fabrics.csv` (the hand-filled demo fabrics). |
| `src/main/resources/catalog/fabric-keywords.json` | Catalog of ids and their Vietnamese phrasings. |
| `src/main/resources/catalog/price-level-words.txt` | Phrases that signal a price level (cheap, premium, expensive, ...). One phrase per line. |
| `src/main/resources/catalog/keyword-descriptions.json` | English description plus Vietnamese examples for each id. Add a description here when you add an id to the catalog. |
| `src/main/resources/prompts/extract-intent.txt` | Step 1 prompt (list phrases), with Vietnamese examples. |
| `src/main/resources/prompts/translate-phrase.txt` | Step 2 prompt (translate unfamiliar phrases, each to one id or `none`). |
| `src/main/resources/prompts/analyze-ranking.txt` | Stage 3 prompt (plain-text Vietnamese analysis from the top 5 only). |
| `src/main/resources/schema/extraction-result.schema.json` | The JSON output contract. |

## How uncommon wording is handled

1. The model copies, verbatim, the phrases the customer used (including unusual wording such as "mặc không hầm", roughly "doesn't feel stuffy to wear") together with a group and a role. Java checks that each phrase occurs in the original sentence.
2. Each phrase is translated to an id. A phrase found in the catalog is used directly (`source: alias`), including phrases the model filed under group `other`. All remaining phrases are sent to the model in exactly one call; each phrase may only pick an id from its own group, or `none` (`source: model` or `none`). An id outside the group, or an unreadable answer, is treated as `none`. Phrases in group `other` are never sent to the model.
3. Phrases that cannot be translated go to `unmapped_terms`, so a later stage can ask the customer or skip them. Every `model` and `none` phrase is written to `pending-mappings.jsonl` (change the path with `MAPPING_LOG=<path>`, disable with `MAPPING_LOG=off`). The file contains customer sentences, so do not share it publicly.

Each line has `sentence`, `phrase`, `group`, `role`, `id`, `source`. How to use it to build a good dataset quickly:
- A `model` line whose `id` is correct: add `phrase` as a phrase of that id in `fabric-keywords.json`. Next time it matches directly, with no model call and no risk of a wrong guess.
- A `model` line whose `id` is wrong: add the sentence to the golden set (sentence, expected id) and fix the id's description in `keyword-descriptions.json` or the examples in the prompt.
- A `none` line that repeats often: a candidate for a new id (add it to the catalog, the descriptions and the stage 2 data tables).
- The model's real accuracy can only be measured with the golden set on a real llama-server. There are no measurements for this version yet.

## Measuring accuracy with a real Llama model

The 38 sentences with expected answers are in `src/main/resources/eval/golden-set.jsonl`. Each line is a sentence, the expected status, and the fields that must be correct (JSON pointers into the result; lists are compared as sets):

```json
{"sentence": "Cotton có thoáng mát không?", "status": "ok", "expect": {"/intent/advice_type": "ask_fabric_details", "/intent/fabric_types": ["cotton"], "/intent/asked_characteristics": ["breathable"]}}
```

With `llama-server` running:

```bash
mvn -q compile exec:java -Dexec.args=--eval              # the bundled set
mvn -q compile exec:java -Dexec.args="--eval my-set.jsonl"   # your own set
```

The report shows the number of passing cases, per-field accuracy, average and slowest time, and, for every mismatched case, which phrases the model translated or could not translate. The exit code is 1 while any case differs. Add a case whenever you find a real error: append a line and run again. The "uncommon wording" cases carry a `note` explaining why the answer is what it is; if you disagree, edit that line. The four cases marked `"offline": true` are answered by Java alone, so they run even without a model (they are also covered by unit tests).

Review the phrases the model translated during real use:

```bash
mvn -q compile exec:java -Dexec.args=--review             # reads pending-mappings.jsonl
```

This groups repeated phrases, flags phrases the model translated inconsistently, and prints ready-made phrase lines to paste into `fabric-keywords.json`.

Prompt size is checked by `PromptBudgetTest`: the worst case (a 4000-character sentence containing every catalog phrase) needs about 4.9k input tokens plus at most 1536 output tokens, inside the 8192 context. If you add many ids and this test reports an overflow, raise `--ctx-size` or shorten `keyword-descriptions.json`.

## Stage 2: ranking fabrics

```bash
mvn -q compile exec:java -Dexec.args="--search --demo"           # sample sentence, no model needed
mvn -q compile exec:java -Dexec.args=--search                    # your own sentence, needs llama-server
mvn -q compile exec:java -Dexec.args="--search --analyze"       # plus Stage 3 analysis, needs llama-server
```

`--search` runs stage 1, then (only when stage 1 says `ok` and the advice type is `find_fabric`) ranks the demo fabrics. Stage 2 returns at most the top 5 matches; when more matched, `notes` says `Showing top 5 of N matches.` Stdout is one JSON object with `extraction` (the stage 1 envelope) and `search`; stderr gets the same table as plain text.

**Database.** Two tables in an in-memory SQLite database, loaded from `search/fabrics.csv` at startup: `fabric(id, name, price_per_meter)` and `fabric_tag(fabric_id, grp, tag)`. Every property of a fabric is one tag row, and `grp`/`tag` are the catalog group and id, the same ids the model translates phrases into. The loader rejects any tag that is not a catalog id, with the line number, so the database and the model always speak the same vocabulary. To add a fabric, add a line to the CSV; to add a tag, add the id to the catalog first.

**What removes a fabric (SQL).** A fabric with any excluded tag (`excluded_fabric_types`, `excluded_characteristics`) or a price outside the budget is not returned. The ranker checks the exclusion again, so an excluded tag cannot reach the answer even if the store were wrong. Excluded tags are never rows of the table.

**What earns points (`FabricRanker`, all weights at the top of the class).**

| Row | Source in the stage 1 result | Points |
| --- | --- | --- |
| `required` | `constraints.required_fabric_types`, `required_characteristics`, `seasons` | 10 if the fabric has the tag, else 0 |
| `preferred` | `preferences.fabric_types`, `preferences.characteristics`, `intent.garment_types`, `intent.occasions` | 3 if it has the tag, else 0 |
| `price` / `target_price` | `preferences.target_price` | up to 5, falling to 0 as the price moves 100% away from the target |
| `price` / `price_level` | `preferences.price_level` | 3 if the fabric is in the band: economy < 100,000, premium >= 250,000 VND/m, otherwise mid_range |

A missing required tag does not remove the fabric; it only costs 10 points, so the customer rarely gets an empty list. Ties go to the cheaper fabric, then the name. A tag asked for as both required and preferred counts once, as required. A budget or target price that is not in VND per meter (or `unspecified`) is skipped, and `notes` says so.

**Output.**

```json
{"status": "ok", "notes": [],
 "applied_filters": {"excluded": [{"group": "characteristics", "tag": "itchy"}], "lower": null, "upper": {"amount": 200000, "inclusive": false}},
 "matches": [{"rank": 1, "fabric_id": "cotton_poplin", "name": "Cotton poplin", "price_per_meter": 95000, "currency": "VND",
              "total_points": 19.0, "max_points": 19.0,
              "rows": [{"kind": "required", "group": "seasons", "tag": "summer", "matched": true, "points": 10.0, "max_points": 10.0}]}]}
```

`status` is `ok`, `no_match` (the filters removed every fabric) or `unsupported_advice_type`. For now only `find_fabric` is ranked; `ask_fabric_details` and `compare_fabrics` come next. `applied_filters` lists what the database removed fabrics by; it is not part of any fabric's rows.

The demo data and the weights are my assumptions, meant to be reviewed and changed.

## Stage 3: analysis from top 5

```bash
mvn -q compile exec:java -Dexec.args="--search --analyze"        # needs llama-server
mvn -q compile exec:java -Dexec.args="--search --demo --analyze" # offline demo analysis (no model call)
```

`RankingAnalyzer` receives the Stage 2 result bounded to 5 matches. It sends the customer sentence plus the top-5 fact sheet (missing tags already translated to Vietnamese labels) to the model with a plain-text request (no JSON schema) and expects one short Vietnamese paragraph grounded only in those rows. It returns fixed messages without calling the model for `no_match` and `unsupported_advice_type`. With `--analyze`, stdout adds `analysis` alongside `extraction` and `search`; stderr prints the analysis after the table. Stderr also prints `[Stage 3] dùng câu trả lời của AI.` when the model reply is accepted, or `[Stage 3] dùng bản tóm tắt Java (lý do: ...)` with the failed check (empty reply, unknown price, or wrong trimmed count) when the deterministic fallback is used.

## Reading the JSON when connecting to SQLite

- Always read `status` first. Only `ok` carries a `result` usable for queries. `needs_clarification` and `out_of_scope` may carry a `result` with empty conditions, or `null`. Ask the customer again instead of running SQL. `failed` means the model answered incorrectly after one repair retry; `message` lists both errors.
- For `compare_fabrics` and `ask_fabric_details`, `intent.asked_characteristics` holds the attribute being asked about, for example `breathable`. For `find_fabric` this field is always empty because the attribute is already in `preferences.characteristics`.
- `intent.advice_type` selects the advice flow. For a comparison request, `intent.fabric_types` holds the items to compare.
- `constraints` holds hard conditions. The `inclusive` field chooses `<` or `<=` for an upper bound and `>` or `>=` for a lower bound. Use query parameters for amounts and lookup ids. Check the currency and unit against the price column in the database. `basis: "unspecified"` means the input did not state a unit of measure.
- `preferences` is for ranking, for example closeness to `target_price`. Constraints are applied before the fit score is computed.
- `mappings` (at the same level as `result`) shows which phrase each id came from, its role and its source (`alias`, `model`, `none`). Use it to explain results and to display "understood as ...".
- `unmapped_terms` (at most 8) keeps phrases that could not be mapped, for the calling stage to handle or to ask the customer about.
