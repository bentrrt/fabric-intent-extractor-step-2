package vn.fabricadvisor.extractor.ai;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;

/**
 * A language model. With an output schema it returns JSON matching that schema; with {@code outputSchema == null}
 * it returns plain text. The real implementation uses llama-server; tests use a fake.
 */
@FunctionalInterface
public interface LanguageModel {
    String complete(String instructions, String query, JsonNode outputSchema)
            throws IOException, InterruptedException;
}