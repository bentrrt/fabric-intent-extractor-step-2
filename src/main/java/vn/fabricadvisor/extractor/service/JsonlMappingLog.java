package vn.fabricadvisor.extractor.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;

/**
  * Writes each phrase needing review as one JSON line. This file is the dataset for adding phrases to the catalog
  * and for scoring AI accuracy. It contains customer sentence text, so do not send it to a shared location.
 */
public final class JsonlMappingLog implements MappingListener {
    private static final System.Logger LOG = System.getLogger(JsonlMappingLog.class.getName());

    private final ObjectMapper mapper;
    private final Path file;

    public JsonlMappingLog(ObjectMapper mapper, Path file) {
        this.mapper = mapper;
        this.file = file;
    }

    @Override
    public synchronized void accept(Mapping mapping, String sentence) {
        ObjectNode line = mapper.createObjectNode();
        line.put("time", Instant.now().toString());
        line.put("sentence", sentence);
        line.put("phrase", mapping.phrase());
        line.put("group", mapping.group());
        line.put("role", mapping.role());
        if (mapping.id() == null) {
            line.putNull("id");
        } else {
            line.put("id", mapping.id());
        }
        line.put("source", mapping.source());
        try {
            Files.writeString(file, mapper.writeValueAsString(line) + System.lineSeparator(),
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException error) {
            // Writing data must not break a running request.
            LOG.log(System.Logger.Level.WARNING, "Không ghi được {0}: {1}", file, error.getMessage());
        }
    }
}
