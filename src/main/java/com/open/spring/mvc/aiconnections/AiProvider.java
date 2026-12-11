package com.open.spring.mvc.aiconnections;

import java.util.List;

/**
 * AI services a person can connect a key for. groq and ocs (OCS Intelligence, the school's
 * self-hosted models) both speak the OpenAI chat API.
 */
public enum AiProvider {
    gemini, groq, ocs;

    /**
     * The providers submission grading tries, in order. OCS Intelligence keys are used by the
     * similarity scan only; grading with them is a separate change.
     */
    public static final List<AiProvider> GRADING = List.of(gemini, groq);

    public static AiProvider parse(String value) {
        try { return valueOf(value); }
        catch (IllegalArgumentException | NullPointerException e) {
            throw new AiConnectionException(400, "AI_PROVIDER_INVALID", "Choose Gemini, Groq or OCS Intelligence (ocs).");
        }
    }

    /** Whether the provider is called through the OpenAI chat API (/models and /chat/completions). */
    public boolean openAiCompatible() {
        return this != gemini;
    }
}
