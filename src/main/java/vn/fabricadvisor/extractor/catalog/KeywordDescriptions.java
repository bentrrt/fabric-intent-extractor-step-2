package vn.fabricadvisor.extractor.catalog;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
  * Short description for each catalog code. The AI uses these descriptions when translating an unknown phrase to a code.
  * At startup each code must have exactly one description, so this file does not drift from the keyword catalog.
 */
public final class KeywordDescriptions {
    private final Map<String, Map<String, String>> descriptions;

    public KeywordDescriptions(ObjectMapper mapper, InputStream input, KeywordCatalog catalog) throws IOException {
        descriptions = mapper.readValue(input, new TypeReference<>() {});
        if (descriptions == null || !descriptions.keySet().equals(catalog.groups())) {
            throw new IOException("File mô tả phải có đúng các nhóm của danh mục từ khóa.");
        }
        for (String group : catalog.groups()) {
            Map<String, String> byId = descriptions.get(group);
            Set<String> missing = new LinkedHashSet<>(catalog.ids(group));
            missing.removeAll(byId.keySet());
            Set<String> extra = new LinkedHashSet<>(byId.keySet());
            extra.removeAll(catalog.ids(group));
            if (!missing.isEmpty() || !extra.isEmpty()) {
                throw new IOException("Mô tả không khớp danh mục ở nhóm " + group
                        + ". Thiếu: " + missing + ". Thừa: " + extra + ".");
            }
            if (byId.values().stream().anyMatch(text -> text == null || text.isBlank())) {
                throw new IOException("Có mô tả rỗng ở nhóm " + group + ".");
            }
        }
    }

    public String describe(String group, String id) {
        return descriptions.getOrDefault(group, Map.of()).getOrDefault(id, "");
    }
}
