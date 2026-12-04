package com.aid.media.provider.impl;

import com.aid.common.oss.entity.UploadResult;
import com.aid.common.oss.factory.OssFactory;
import com.aid.domain.vo.AiModelConfigVo;
import com.aid.media.dto.MediaImageGenerateRequest;
import com.aid.media.provider.ProviderSubmitResult;
import com.aid.media.provider.TextExecutionTransportScope;
import com.aid.newapi.NewApiImageProviderClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class MinimaxH3ImageSubmissionTest {
    private static final String MODEL = "MiniMax-H3-Image";
    private static final String URL = "https://images.example/result.jpg";
    private static final String PARTIAL = """
            {"data":[{"error":{"code":"1027","message":"Output withheld"}},{"url":"%s"}],
             "output_format":"jpeg","usage":{"generated_images":1,"total_tokens":25}}
            """.formatted(URL);
    private static final String FAILED = """
            {"type":"error","error":{"http_code":"422","message":"All outputs withheld"},
             "data":[{"error":{"code":"1027","message":"Output withheld"}},
                     {"error":{"code":"1027","message":"Output withheld"}}],
             "usage":{"generated_images":0,"total_tokens":0}}
            """;

    @ParameterizedTest
    @ValueSource(strings = {MODEL, "MiniMax-H3-Image-Highspeed"})
    void allowsTenMinutesAndKeepsSuccessfulOutputs(String model) throws Exception {
        var result = submit(model, 10, 200, PARTIAL);
        assertEquals(Duration.ofMinutes(10), result.timeout());
        assertEquals(List.of(URL), result.receipt().getResultUrls());
        assertEquals(1, result.receipt().getResultCount());
        assertEquals(25, result.receipt().getUsage().get("total_tokens"));
    }

    @Test
    void persistsBase64UsingTheReturnedFormat() throws Exception {
        var storage = mock(OssFactory.MediaOssClient.class);
        var uploaded = UploadResult.builder().url("/media/fixture.jpg").build();
        when(storage.uploadSuffix(any(byte[].class), eq(".jpg"), eq("image/jpeg"))).thenReturn(uploaded);
        try (var factory = mockStatic(OssFactory.class)) {
            factory.when(OssFactory::instance).thenReturn(storage);
            var body = """
                    {"data":[{"b64_json":"AQID"},{"error":{"code":"1000","message":"Generation failed"}}],
                     "output_format":"jpeg","usage":{"generated_images":1}}
                    """;
            var result = submit(MODEL, 600, 200, body, "b64_json");
            assertEquals("/media/fixture.jpg", result.receipt().getOssUrl());
            assertEquals(1, result.receipt().getResultCount());
        }
    }

    @Test
    void honorsLongerTimeoutAndRecognizesExplicitZeroOutputFailure() throws Exception {
        var result = submit(MODEL, 900, 422, FAILED);
        assertEquals(Duration.ofMinutes(15), result.timeout());
        assertEquals("PROVIDER_REPORTED_FAILURE", result.receipt().getConfirmedFailureCode());
        assertEquals(422, result.receipt().getSubmissionHttpStatus());
        assertTrue(result.receipt().getSubmissionErrorMessage().contains("All outputs withheld"));
    }

    @Test
    void conflictingUsageRemainsUnconfirmed() throws Exception {
        var contradictory = new ObjectMapper().readTree(FAILED);
        ((ObjectNode) contradictory.get("usage")).put("generated_images", 1);
        var result = submit(MODEL, 600, 422, contradictory.toString());
        assertNull(result.receipt().getConfirmedFailureCode());
    }

    @Test
    void ambiguousServerFailureRemainsUnconfirmed() throws Exception {
        var result = submit(MODEL, 600, 500, "upstream timed out");
        assertNull(result.receipt().getConfirmedFailureCode());
        assertEquals(500, result.receipt().getSubmissionHttpStatus());
    }

    @Test
    void otherModelKeepsConfiguredTimeoutAndFailureHandling() throws Exception {
        var result = submit("custom-image", 20, 422, FAILED);
        assertEquals(Duration.ofSeconds(20), result.timeout());
        assertNull(result.receipt().getConfirmedFailureCode());
    }

    private record Submission(Duration timeout, ProviderSubmitResult receipt) {}

    private Submission submit(String model, int seconds, int status, String body) throws Exception {
        return submit(model, seconds, status, body, null);
    }

    private Submission submit(String model, int seconds, int status, String body, String responseFormat) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var requests = new AtomicInteger();
        var payload = new AtomicReference<JsonNode>();
        server.createContext("/v1/images/generations", exchange -> {
            requests.incrementAndGet();
            payload.set(new ObjectMapper().readTree(exchange.getRequestBody()));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            try (var out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        try (var transport = mockStatic(TextExecutionTransportScope.class, CALLS_REAL_METHODS)) {
            var config = new AiModelConfigVo();
            config.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            config.setApiSuffix("/v1/images/generations");
            config.setApiKey("test");
            config.setRealModelCode(model);
            if (responseFormat != null) {
                config.setCapabilityCode("text_to_image");
                config.setModelExtraBodyJson(new ObjectMapper().writeValueAsString(
                        java.util.Map.of("response_format", responseFormat)));
            }
            config.setCapabilityJson("{\"submitTimeoutSeconds\":" + seconds + "}");
            var request = new MediaImageGenerateRequest();
            request.setPrompt("A blue bowl");
            request.setExpectedImageCount(2);
            var receipt = new NewApiImageProviderClient().submit(config, request);
            var sent = ArgumentCaptor.forClass(HttpRequest.class);
            transport.verify(() -> TextExecutionTransportScope.send(any(), sent.capture(), any()));
            assertEquals(1, requests.get());
            assertEquals("POST", sent.getValue().method());
            assertEquals(model, payload.get().path("model").asText());
            assertEquals("A blue bowl", payload.get().path("prompt").asText());
            assertEquals("1024x1024", payload.get().path("size").asText());
            assertEquals(2, payload.get().path("n").asInt());
            assertEquals(responseFormat, payload.get().path("response_format").asText(null));
            return new Submission(sent.getValue().timeout().orElseThrow(), receipt);
        } finally {
            server.stop(0);
        }
    }
}
