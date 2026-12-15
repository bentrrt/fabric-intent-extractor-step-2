package vn.fabricadvisor.extractor.ai;

import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;

/** A language model that returns JSON according to a schema. The real implementation uses llama-server; tests use a fake. */
@FunctionalInterface
public interface LanguageModel {
    String complete(String instructions, String query, JsonNode outputSchema)
            throws IOException, InterruptedException;
}