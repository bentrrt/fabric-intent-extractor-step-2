package vn.fabricadvisor.extractor.ai;

import java.util.Locale;

/** One model call's parameters, elapsed time, token usage and throughput. */
public record ModelCallStats(
        String provider,
        String model,
        String endpoint,
        int maxTokens,
        double temperature,
        String thinking,
        long elapsedMillis,
        Integer promptTokens,
        Integer completionTokens,
        Integer totalTokens,
        Integer cacheHitTokens,
        Integer cacheMissTokens) {

    public Double tokensPerSecond() {
        Integer tokens = totalTokens;
        if (tokens == null && promptTokens != null && completionTokens != null) {
            tokens = promptTokens + completionTokens;
        }
        if (tokens == null || tokens <= 0 || elapsedMillis <= 0) {
            return null;
        }
        return tokens * 1000.0 / elapsedMillis;
    }

    public String format() {
        var line = new StringBuilder();
        line.append("[AI] provider=").append(provider)
                .append(" model=").append(model)
                .append(" endpoint=").append(endpoint)
                .append(" max_tokens=").append(maxTokens)
                .append(" temperature=").append(temperature)
                .append(" thinking=").append(thinking == null ? "n/a" : thinking)
                .append(" time=").append(String.format(Locale.ROOT, "%.2fs", elapsedMillis / 1000.0));
        if (promptTokens != null) {
            line.append(" prompt_tokens=").append(promptTokens);
        }
        if (completionTokens != null) {
            line.append(" completion_tokens=").append(completionTokens);
        }
        if (totalTokens != null) {
            line.append(" total_tokens=").append(totalTokens);
        }
        Double tps = tokensPerSecond();
        if (tps != null) {
            line.append(" tokens/s=").append(String.format(Locale.ROOT, "%.1f", tps));
        }
        if (cacheHitTokens != null) {
            line.append(" cache_hit_tokens=").append(cacheHitTokens);
        }
        if (cacheMissTokens != null) {
            line.append(" cache_miss_tokens=").append(cacheMissTokens);
        }
        return line.toString();
    }
}
