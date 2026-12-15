package vn.fabricadvisor.extractor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Reads resources bundled with the application (catalog, prompts, schemas, sample data). */
public final class Resources {
    private Resources() {
    }

    /** Opens a resource. The caller closes the stream. A missing resource is a packaging error, so the name is reported clearly. */
    public static InputStream open(String path) throws IOException {
        InputStream input = Resources.class.getResourceAsStream(path);
        if (input == null) {
            throw new IOException("Thiếu tài nguyên ứng dụng: " + path);
        }
        return input;
    }

    public static String text(String path) throws IOException {
        try (InputStream input = open(path)) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
