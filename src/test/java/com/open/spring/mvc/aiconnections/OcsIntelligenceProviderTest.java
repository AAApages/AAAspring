package com.open.spring.mvc.aiconnections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Flow;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.open.spring.mvc.person.Person;

/** OCS Intelligence as a provider: the OpenAI chat API at its own base URL. The HTTP client is mocked. */
class OcsIntelligenceProviderTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private HttpClient http;
    private HttpResponse<String> response;
    private AiProviderClient client;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() throws Exception {
        http = mock(HttpClient.class);
        response = mock(HttpResponse.class);
        client = new AiProviderClient(mapper, http, "https://example.test/generate", "https://example.test/models",
                new AiProviderClient.ChatEndpoint("https://groq.test/models", "https://groq.test/chat/completions", "groq-model"),
                AiProviderClient.ChatEndpoint.fromBase("https://ai.example.test/v1/", "qwen-test"));
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);
        when(response.statusCode()).thenReturn(200);
    }

    private static String body(HttpRequest request) {
        List<ByteBuffer> parts = new ArrayList<>();
        request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<>() {
            public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
            public void onNext(ByteBuffer item) { parts.add(item); }
            public void onError(Throwable throwable) { }
            public void onComplete() { }
        });
        StringBuilder text = new StringBuilder();
        parts.forEach(part -> text.append(StandardCharsets.UTF_8.decode(part)));
        return text.toString();
    }

    @Test
    void defaultsPointAtOcsIntelligence() throws Exception {
        var properties = new org.springframework.core.io.support.ResourcePropertySource("classpath:application.properties");
        var environment = new org.springframework.mock.env.MockEnvironment();
        environment.getPropertySources().addLast(properties);
        assertEquals("https://ai.opencodingsociety.com/v1", environment.getProperty("ocs.api.url"));
        assertEquals("qwen3.8:27b", environment.getProperty("ocs.api.model"));
        assertEquals("0.3", environment.getProperty("similarity.prefilter-threshold"));
        assertEquals("40", environment.getProperty("similarity.max-ai-pairs"));
    }

    @Test
    void parseKnowsOcsAndTheErrorListsIt() {
        assertEquals(AiProvider.ocs, AiProvider.parse("ocs"));
        var error = assertThrows(AiConnectionException.class, () -> AiProvider.parse("openai"));
        assertTrue(error.getMessage().contains("OCS Intelligence"));
        assertTrue(AiProvider.ocs.openAiCompatible());
        assertFalse(AiProvider.GRADING.contains(AiProvider.ocs));
    }

    @Test
    void validatesAKeyByListingModelsWithBearerAuth() throws Exception {
        when(response.body()).thenReturn("{\"object\":\"list\",\"data\":[{\"id\":\"qwen-test\"}]}");
        client.validate(AiProvider.ocs, "ocs-key");
        ArgumentCaptor<HttpRequest> request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http).send(request.capture(), any());
        assertEquals("https://ai.example.test/v1/models", request.getValue().uri().toString());
        assertEquals("GET", request.getValue().method());
        assertEquals("Bearer ocs-key", request.getValue().headers().firstValue("Authorization").orElseThrow());
    }

    @Test
    void aRejectedKeyIsNotSaved() {
        when(response.statusCode()).thenReturn(401);
        when(response.body()).thenReturn("{\"error\":\"bad key ocs-key\"}");
        var error = assertThrows(AiConnectionException.class, () -> client.validate(AiProvider.ocs, "ocs-key"));
        assertEquals("AI_KEY_VALIDATION_FAILED", error.getCode());
        assertFalse(error.getMessage().contains("ocs-key"));
    }

    @Test
    void generatesWithTheConfiguredModelALongerTimeoutAndNoThinking() throws Exception {
        when(response.body()).thenReturn(
                "{\"choices\":[{\"message\":{\"content\":\"<think>hmm</think>\\n{\\\"similar\\\":false}\"},\"finish_reason\":\"stop\"}]}");
        assertEquals("{\"similar\":false}", client.generate(AiProvider.ocs, "ocs-key", "prompt"));
        ArgumentCaptor<HttpRequest> request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http).send(request.capture(), any());
        assertEquals("https://ai.example.test/v1/chat/completions", request.getValue().uri().toString());
        assertEquals(120, request.getValue().timeout().orElseThrow().toSeconds());
        JsonNode sent = mapper.readTree(body(request.getValue()));
        assertEquals("qwen-test", sent.path("model").asText());
        assertEquals("json_object", sent.path("response_format").path("type").asText());
        assertTrue(sent.path("max_tokens").asInt() >= AiProviderClient.OCS_MIN_OUTPUT_TOKENS);
    }

    @Test
    void aBlankModelOrUrlMeansNotConfigured() {
        var blank = new AiProviderClient(mapper, http, "https://example.test/generate", "https://example.test/models",
                new AiProviderClient.ChatEndpoint("https://groq.test/models", "https://groq.test/chat/completions", "groq-model"),
                AiProviderClient.ChatEndpoint.fromBase("", "qwen-test"));
        assertFalse(blank.isConfigured(AiProvider.ocs));
        assertTrue(blank.isConfigured(AiProvider.groq));
        assertTrue(client.isConfigured(AiProvider.ocs));
    }

    @Test
    void gradingNeverUsesAnOcsKey() throws Exception {
        AiConnectionService connections = mock(AiConnectionService.class);
        when(connections.credential(anyLong(), any())).thenReturn(Optional.empty());
        when(connections.credential(42L, AiProvider.ocs)).thenReturn(Optional.of("ocs-key"));
        Person author = mock(Person.class);
        when(author.getId()).thenReturn(42L);
        var router = new AiGradingRouter(connections, client, "", "");
        assertThrows(AiProviderFailure.class, () -> router.generate("prompt", author));
        verify(connections, never()).credential(eq(42L), eq(AiProvider.ocs));
        verify(connections, times(1)).credential(42L, AiProvider.gemini);
        verify(http, never()).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
    }
}
