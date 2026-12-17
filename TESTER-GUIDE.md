# Quick run guide for testers

Goal: run stage 1 (intent extraction) on your machine, try real sentences, and send back enough information for the developer to fix problems.

## 1. Requirements
- JDK 21 and Maven (`java -version`, `mvn -v`).
- `llama-server` (llama.cpp) and the Llama-3.2-3B model (downloaded automatically by the command below; the first run needs internet).

## 2. Start the model (terminal 1, leave it running)
```bash
./llama-server -hf bartowski/Llama-3.2-3B-Instruct-GGUF:Q4_K_M \
  --host 127.0.0.1 --port 8080 --ctx-size 8192 --parallel 1
```
Check: `curl -fsS http://127.0.0.1:8080/health` must return `ok`.
If you keep port 8080 you need no environment variables. Otherwise set `LLAMA_BASE_URL=http://host:port`.

Alternative without a local model: add the `--deepseek` flag and set `DEEPSEEK_API_KEY=<key>` (optional `DEEPSEEK_MODEL`, default `deepseek-flash`). For example `mvn -q compile exec:java -Dexec.args="--deepseek --search --analyze"`. Then skip `llama-server`; the same commands work. Customer sentences are sent to DeepSeek cloud. `LLM_PROVIDER=deepseek` also works as an environment-only switch.

## 3. Run (terminal 2, in the project folder)
| Task | Command |
|---|---|
| Run the automated tests (no model needed) | `mvn clean test` |
| Smoke run without a model | `mvn -q compile exec:java -Dexec.args=--demo` |
| Try one sentence | `mvn -q compile exec:java -Dexec.args="Cần vải may áo sơ mi, giá dưới 200k"` |
| Run the 38-sentence golden set | `mvn -q compile exec:java -Dexec.args=--eval` |
| Review phrases the model had to guess | `mvn -q compile exec:java -Dexec.args=--review` |
| Stage 2 sample: rank demo fabrics (no model needed) | `mvn -q compile exec:java -Dexec.args="--search --demo"` |
| Stage 2 with your own sentence | `mvn -q compile exec:java -Dexec.args=--search` |
| Stage 3 sample: top 5 + AI analysis (real model) | `mvn -q compile exec:java -Dexec.args="--search --analyze"` |

Suggested order: `mvn clean test` → `--demo` → `--eval` → your own sentences → `--review`.

## 3b. Reading the stage 2 table
`--search` prints JSON on stdout and the same table as text on the terminal: one block per fabric, best first, with a row for every requirement (`required` = 10 points, `preferred` = 3, `price` rows), whether the fabric has it, the points earned and the total. Check that: (1) no fabric has a tag the customer excluded, (2) fabrics over the budget are missing, (3) the order makes sense to you. Report anything that looks wrong with the sentence and the full output.

## 4. Reading the output
The output is JSON. Look at `status` first:
- `ok`: understood. See `result` (advice type, fabrics, price, ...).
- `needs_clarification`: the sentence is missing information or has no diacritics; the system asks again.
- `out_of_scope`: not about fabric.
- `failed`: the model answered in the wrong format even after a retry. This is a bug to report.

`mappings` shows which id each phrase of the sentence was translated to, and from where: `alias` (catalog, reliable), `model` (model guess, needs review), `none` (could not translate). `unmapped_terms` lists the phrases that could not be translated.

`--eval` prints the number of passing cases, per-field accuracy and the failing cases. It exits with code 1 if any case fails. Cases marked "offline" run without a model.

`--search --analyze` prints the Stage 2 top-5 table, then a Vietnamese analysis paragraph generated from that top 5 only. The analysis must not mention fabrics, prices, tags or scores outside the table. It takes one extra model call, so on CPU wait longer or set `LLAMA_TIMEOUT_SECONDS=1200`.

After each model call, stderr prints a stats line with provider, model, endpoint, max_tokens, temperature, thinking mode, elapsed time, prompt/completion/total tokens, end-to-end tokens/s, and DeepSeek cache hit/miss tokens when available.

## 5. Sentences to try
- Standard: "Tìm vải may áo sơ mi, chỉ lấy cotton, không lấy polyester, giá không quá 270k/m."
- Different ways to say a price: "giá từ 150k đến 250k", "dưới 2 triệu", "tầm hai trăm nghìn một mét".
- Negation: "không lấy len", "tránh vải nhăn".
- Unusual wording (tests the model's translation step): "vải mặc dễ chịu ngày nắng", "vải đứng form".
- Asking about a fabric: "Cotton có co giãn không?", "So sánh lụa và satin".
- Deliberately bad input: no diacritics, off-topic, empty, very long.

## 6. What to attach to a bug report
1. The exact sentence you typed.
2. The full JSON output.
3. The related lines in `pending-mappings.jsonl`.
4. The terminal log (it may contain customer sentences; do not post it publicly).
5. The result you expected.

## 7. Common problems
| Symptom | Fix |
|---|---|
| `Connection refused` | llama-server is not running, or the port / `LLAMA_BASE_URL` is wrong. |
| `/health` returns `loading model` | Wait for the model to finish loading, then run again. |
| First sentence is very slow | The model is being loaded into memory; later sentences are faster. |
| `status: failed` every time | Report it as in section 6. Check the server was started with the exact command above (`--ctx-size 8192`; newer llama.cpp keeps Jinja off by default, older builds need `--no-jinja`). |
| `Thiếu tài nguyên ứng dụng` (missing application resource) | Run from the project folder and use `compile` before `exec:java`. |
| You do not want phrase logging | Set `MAPPING_LOG=off`. |
| `mvn` cannot download dependencies | The first run needs internet access. |
