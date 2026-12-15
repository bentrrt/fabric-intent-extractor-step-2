package vn.fabricadvisor.extractor.service;

/** Receives phrases a person needs to review (the AI had to translate or could not translate) to extend the catalog. */
@FunctionalInterface
public interface MappingListener {
    MappingListener NONE = (mapping, sentence) -> {
    };

    void accept(Mapping mapping, String sentence);
}
