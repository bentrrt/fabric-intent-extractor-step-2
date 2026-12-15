package vn.fabricadvisor.extractor.service;

/**
  * A customer phrase and the catalog code it was translated to.
 *
  * @param phrase verbatim phrase from the customer sentence
  * @param group  keyword group of the code, or the group the AI guessed when it could not translate
  * @param role   role assigned by the AI: required, excluded, preferred, asked or subject
  * @param id     catalog code, null when no code fits
  * @param source alias (matched an existing phrase), model (translated by AI) or none (could not be translated)
 */
public record Mapping(String phrase, String group, String role, String id, String source) {
    public static final String ALIAS = "alias";
    public static final String MODEL = "model";
    public static final String NONE = "none";

    /** A result a person needs to review in order to extend the catalog. */
    public boolean needsReview() {
        return !ALIAS.equals(source);
    }
}
