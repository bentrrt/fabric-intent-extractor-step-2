# Changes since the previous version

Stage 2: ranking fabrics (round 8)
- New `search/` package. Demo fabrics in `search/fabrics.csv` (21 fabrics, hand-filled) are loaded into in-memory SQLite (`fabric`, `fabric_tag`). Every tag is checked against the catalog at load time, so the database uses exactly the ids the model translates to.
- SQL removes fabrics with an excluded tag or outside the budget. The ranker re-checks exclusions, so an excluded tag cannot appear in the answer or in a row.
- The ranker returns, per fabric, a table of every required and preferred tag with its points, price rows, a total and a maximum. Weights are constants at the top of `FabricRanker`.
- New CLI mode `--search [--demo]`. Only `find_fabric` is ranked so far.
- `pom.xml` gained `org.xerial:sqlite-jdbc:3.49.1.0` (runtime). Built on your copy of step 1 (including your `LLAMA_TIMEOUT_SECONDS` change).
- 21 new tests (155 total). The SQL the code generates was also run on real SQLite (Python) against an independent filter for 5 cases. The Java JDBC code itself has not been run here (no driver offline).

Guide and cleanup (round 7)
- Added `TESTER-GUIDE.md`: a quick run guide for testers.
- Added `Resources` (loads bundled resources and names the missing one) in place of three separate copies in `IntentExtractor`, the CLI and `PriceMentions`. Replaced fully qualified names in code with imports.
- Docs and code comments are now in English. User-facing messages, prompts, the catalog, the golden set and test data stay Vietnamese on purpose. No behavior change; 133 tests still pass.

Measurement and review tools (round 6)
- `--eval [file]` runs the 38-sentence golden set (`eval/golden-set.jsonl`) and prints per-field accuracy, timing and the source of each error. `--review [file]` groups `pending-mappings.jsonl` into a list of phrases suggested for the catalog.
- `$ref` is inlined before the schema is sent to llama.cpp (`SchemaRefs`), avoiding the unverified risk of nested `$ref` handling. Checked by comparing validation results of the original and inlined schemas on many documents.
- At most 20 phrases per sentence (was 24) and at most 1536 output tokens (was 1024) so the longest draft is not cut off. `PromptBudgetTest` checks that the worst case still fits the 8192 context.
- The CLI is split into small modes (`Mode`) instead of one long method.
- 133 tests; `mvn clean test` not run.

Changed (round 4, uncommon wording)
- New flow: the model lists verbatim phrases with group and role (not limited by the catalog); each phrase is then translated to an id (catalog first, model within one group second); finally Java assembles the result. The prompt, the step 1 schema, `PhraseTranslator`, `DraftSchema` and `KeywordDescriptions` are new.
- Each phrase must occur in the original sentence; otherwise it is sent back once, then `failed`.
- A role the model assigned that does not fit the advice type is fixed by Java (fabric "subject" when searching becomes preferred; "preferred" when asking for information becomes the asked subject) instead of being rejected.
- The result envelope gained `mappings` (phrase, group, role, id, source). `pending-mappings.jsonl` records phrases the model had to translate or could not translate, to grow the catalog and build the golden set.
- A price-only repair keeps the already translated phrases and does not call the model to translate again.
- `unmapped_terms` is capped at 8 items per the schema. `--demo` uses `demo/draft-result.json`.
- All unfamiliar phrases are translated in one model call (keys p1, p2, ..., each with its own group's id list). At most 2 model calls per request (step 1 and translation), not counting the repair retry.
- A phrase the model filed under group `other` but that is in the catalog is still matched (previously it went to `unmapped_terms`).
- Tests rewritten for the new flow (112 tests, run with a stand-in validator, `mvn clean test` not run).

Fixed (round 3, maintenance gaps)
- A fabric negated in the original sentence ("không lấy", "tránh", "không phải") is moved by Java to `excluded_fabric_types` instead of being sent back to the model. Each fix is logged.
- The catalog is validated at startup: a phrase shared by two ids, repeated within one id, or differing only by diacritics between two ids in the same group is an error.
- Logging uses `System.Logger` (no new library): the customer sentence, errors, and the model's raw response (cut to 2000 characters) when a result is rejected or fails. Logs contain customer text; do not post them publicly.
- "vải cotton" is treated like the bare fabric name "cotton".
- Added tests for the HTTP client (fake llama-server), the CLI and catalog validation.

Fixed (round 2, from re-review)
- "không cần cotton" is no longer treated as excluding cotton. "không phải polyester" is now recognized as an exclusion.
- A very large amount (> 1,000,000,000,000) returns `needs_clarification` and is not put into the schema sent to llama-server.
- Price-level words (đắt tiền, giá hợp lý, hợp túi tiền, ...) moved to `catalog/price-level-words.txt`, editable without recompiling.

Fixed (round 1)
- Repeated fabrics/characteristics across `intent`, `preferences` and `constraints` are cleaned automatically; a fabric stays in `intent` only when `find_fabric` is rejected.
- Price reader rewritten (`PriceMentions`, `VietnameseNumberWords`): `1tr2`, `2tr5`, `2k5`, `hai trăm nghìn`, `một triệu rưỡi`, `5 tỷ`, `100-200k`, `từ 100 đến 200k`, `300k trở xuống`, `200k trở lên`, `under/at most`, `$`/USD.
- A clear price in the sentence is locked with `const` on the first call; a target price outside the budget or in a different unit is rejected.
- Added `intent.asked_characteristics` (schema, prompt, demo, normalizer, validation).
- `compare_fabrics` needs at least 2 fabrics, `ask_fabric_details` at least 1. `other`/`unclear` clear all conditions automatically.
- A negated fabric ("không lấy", "tránh", "trừ", "loại bỏ") must be in `excluded_fabric_types`; a catalog fabric the model missed is rejected.
- NFC normalization; the "để may" regex tolerates "một ít vải", "3 m vải", "đặt may", "cho việc may".
- `extractOutcome()` returns `ExtractionOutcome` (ok / needs_clarification / out_of_scope / failed) and keeps both errors. `extract()` keeps its old signature.
- A sentence containing only a fabric name no longer calls the model. A sentence written without diacritics is asked to be re-entered with them.
- HTTP: pinned HTTP/1.1, API key via `LLAMA_API_KEY`, error body shown, timeout/503/401/length distinguished, duplicate field removed, null URL check.
- CLI: UTF-8, multi-line input, catches every RuntimeException, prints the result envelope.
- Catalog: added a few safe aliases. Removed `Main.java`. README updated.

Not done (needs a design decision together with the SQL stage)
- Typed records instead of `JsonNode`.
- Automatic unaccented matching (currently only detected, then the user is asked to re-enter).
- Negation/polarity for `characteristics` (only done for fabrics).
