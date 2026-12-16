package com.org.dos.support.triage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.org.dos.support.admin.service.DynamicConfigService;
import com.org.dos.support.common.error.BusinessException;
import com.org.dos.support.common.error.ErrorCode;
import com.org.dos.support.ticket.model.Ticket;
import com.org.dos.support.ticket.model.TicketPriority;
import com.org.dos.support.ticket.model.TicketType;
import com.org.dos.support.triage.client.ClaudeTriageClient;
import com.org.dos.support.triage.client.GeminiTriageClient;
import com.org.dos.support.triage.client.LocalFallbackTriageClient;
import com.org.dos.support.triage.client.RoutingTriageClient;
import com.org.dos.support.triage.dto.TriageClassificationResult;
import com.org.dos.support.triage.model.Department;
import com.org.dos.support.triage.safety.PromptSanitizer;
import com.org.dos.support.triage.safety.TriageOutputValidator;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;
import org.springframework.mock.env.MockEnvironment;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Unit & WireMock tests for {@link GeminiTriageClient} and {@link RoutingTriageClient}.
 */
class GeminiTriageClientTest {

    private static WireMockServer wireMockServer;
    private ObjectMapper objectMapper;
    private PromptSanitizer promptSanitizer;
    private TriageOutputValidator outputValidator;
    private LocalFallbackTriageClient fallbackClient;
    private List<Department> departments;
    private Ticket sampleTicket;

    @BeforeAll
    static void startWireMock() {
        wireMockServer = new WireMockServer(WireMockConfiguration.wireMockConfig().dynamicPort());
        wireMockServer.start();
    }

    @AfterAll
    static void stopWireMock() {
        if (wireMockServer != null) {
            wireMockServer.stop();
        }
    }

    @BeforeEach
    void setUp() {
        wireMockServer.resetAll();
        objectMapper = new ObjectMapper();
        promptSanitizer = new PromptSanitizer();
        outputValidator = new TriageOutputValidator(objectMapper);
        fallbackClient = new LocalFallbackTriageClient();

        Department infosec = new Department("INFOSEC", "Information Security", "Security & VPN");
        Department itSupport = new Department("IT_SUPPORT", "IT Support", "Desktop support");
        departments = List.of(infosec, itSupport);

        sampleTicket = new Ticket();
        sampleTicket.setTicketNumber("DOS-20261205-0001");
        sampleTicket.setTitle("SSO Gateway returning 503 for all EMEA offices");
        sampleTicket.setDescription("All EMEA employees unable to log into enterprise SSO portal.");
        sampleTicket.setRequesterDepartment("Engineering");
        sampleTicket.setSubmissionType(TicketType.INCIDENT);
    }

    @Test
    @DisplayName("Parses Gemini JSON response skipping thought parts, sends x-goog-api-key header only, and includes responseJsonSchema")
    void shouldCallGeminiWithHeaderKeySchemaAndSkipThoughtParts() throws Exception {
        String triageJson = """
                {
                  "submission_type": "INCIDENT",
                  "category": "Authentication",
                  "affected_service": "Enterprise SSO",
                  "recommended_department": "INFOSEC",
                  "recommended_priority": "P1",
                  "confidence_score": 0.94,
                  "rationale": "Matched SLA Policy P1 rule for enterprise SSO outage.",
                  "extracted_symptoms": ["503 on SSO login"],
                  "urgency_indicators": ["All EMEA offices impacted"],
                  "keywords": ["sso", "503"]
                }
                """;

        String geminiResponse = objectMapper.writeValueAsString(java.util.Map.of(
                "candidates", List.of(java.util.Map.of(
                        "content", java.util.Map.of(
                                "parts", List.of(
                                        java.util.Map.of("thought", true, "text", "internal reasoning ignore me"),
                                        java.util.Map.of("text", triageJson)
                                )
                        )
                ))
        ));

        wireMockServer.stubFor(post(urlPathEqualTo("/v1beta/models/gemini-3.5-flash-lite:generateContent"))
                .withHeader("x-goog-api-key", equalTo("test-gemini-secret"))
                .willReturn(aResponse()
                        .withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody(geminiResponse)));

        GeminiTriageClient client = new GeminiTriageClient(
                promptSanitizer,
                outputValidator,
                fallbackClient,
                objectMapper,
                new MockEnvironment(),
                HttpClient.newHttpClient(),
                "test-gemini-secret",
                "gemini-3.5-flash-lite",
                wireMockServer.baseUrl(),
                10
        );

        assertEquals("gemini:gemini-3.5-flash-lite", client.getModelVersion());

        String sysPrompt = promptSanitizer.buildSystemPrompt(departments, List.of(), null, "P1: Enterprise SSO outage.");
        TriageClassificationResult result = client.classify(sampleTicket, departments, sysPrompt);

        assertEquals(TicketPriority.P1, result.recommendedPriority());
        assertEquals("INFOSEC", result.recommendedDepartmentCode());
        assertEquals(new BigDecimal("0.9400"), result.confidenceScore());

        // Verify request contract
        var requests = wireMockServer.findAll(postRequestedFor(urlPathEqualTo("/v1beta/models/gemini-3.5-flash-lite:generateContent")));
        assertEquals(1, requests.size());
        assertFalse(requests.get(0).getUrl().contains("key="));

        JsonNode reqBody = objectMapper.readTree(requests.get(0).getBodyAsString());
        assertEquals("application/json", reqBody.path("generationConfig").path("responseMimeType").asText());
        assertTrue(reqBody.path("generationConfig").path("responseJsonSchema").path("properties").has("recommended_priority"));
        JsonNode deptEnum = reqBody.path("generationConfig").path("responseJsonSchema")
                .path("properties").path("recommended_department").path("enum");
        assertTrue(deptEnum.isArray());
        assertEquals(2, deptEnum.size());
        assertEquals("INFOSEC", deptEnum.get(0).asText());
        assertEquals("IT_SUPPORT", deptEnum.get(1).asText());
        assertTrue(reqBody.path("generationConfig").path("thinkingConfig").isMissingNode());
        assertTrue(reqBody.path("systemInstruction").path("parts").get(0).path("text").asText().contains("<sla_policy_document>"));
        assertTrue(reqBody.path("systemInstruction").path("parts").get(0).path("text").asText().contains("Security & VPN"));
    }

    @Test
    @DisplayName("Throws strict AI_TRIAGE_FAILED on HTTP 500, blocked/empty candidates, or invalid JSON when API key is configured")
    void shouldThrowStrictAiTriageFailedOnErrorsWhenConfigured() {
        GeminiTriageClient client = new GeminiTriageClient(
                promptSanitizer,
                outputValidator,
                fallbackClient,
                objectMapper,
                new MockEnvironment(),
                HttpClient.newHttpClient(),
                "test-gemini-secret",
                "gemini-3.5-flash-lite",
                wireMockServer.baseUrl(),
                10
        );

        // 1. HTTP 500
        wireMockServer.stubFor(post(urlPathEqualTo("/v1beta/models/gemini-3.5-flash-lite:generateContent"))
                .willReturn(aResponse().withStatus(500).withBody("{\"error\":\"upstream\"}")));

        BusinessException httpEx = assertThrows(BusinessException.class,
                () -> client.classify(sampleTicket, departments));
        assertEquals(ErrorCode.AI_TRIAGE_FAILED, httpEx.getErrorCode());

        // 2. Empty/blocked candidates
        wireMockServer.resetAll();
        wireMockServer.stubFor(post(urlPathEqualTo("/v1beta/models/gemini-3.5-flash-lite:generateContent"))
                .willReturn(aResponse().withStatus(200).withBody("{\"candidates\":[]}")));

        BusinessException blockedEx = assertThrows(BusinessException.class,
                () -> client.classify(sampleTicket, departments));
        assertEquals(ErrorCode.AI_TRIAGE_FAILED, blockedEx.getErrorCode());

        // 3. Invalid JSON text part
        wireMockServer.resetAll();
        wireMockServer.stubFor(post(urlPathEqualTo("/v1beta/models/gemini-3.5-flash-lite:generateContent"))
                .willReturn(aResponse().withStatus(200).withBody(
                        "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"not-json\"}]}}]}")));

        BusinessException parseEx = assertThrows(BusinessException.class,
                () -> client.classify(sampleTicket, departments));
        assertEquals(ErrorCode.AI_TRIAGE_FAILED, parseEx.getErrorCode());

        // 4. HTTP 404 surfaces Gemini error.message in exception
        wireMockServer.resetAll();
        wireMockServer.stubFor(post(urlPathEqualTo("/v1beta/models/gemini-3.5-flash-lite:generateContent"))
                .willReturn(aResponse().withStatus(404).withBody(
                        "{\"error\":{\"code\":404,\"message\":\"This model models/gemini-2.5-flash-lite is no longer available to new users.\"}}")));

        BusinessException notFoundEx = assertThrows(BusinessException.class,
                () -> client.classify(sampleTicket, departments));
        assertEquals(ErrorCode.AI_TRIAGE_FAILED, notFoundEx.getErrorCode());
        assertTrue(notFoundEx.getMessage().contains("HTTP 404"));
        assertTrue(notFoundEx.getMessage().contains("no longer available"));

        // 5. Default model slug falls back to gemini-3.5-flash-lite when blank
        GeminiTriageClient defaultModelClient = new GeminiTriageClient(
                promptSanitizer, outputValidator, fallbackClient, objectMapper,
                new MockEnvironment(), HttpClient.newHttpClient(), "test-gemini-secret", "", wireMockServer.baseUrl(), 10);
        assertEquals("gemini:gemini-3.5-flash-lite", defaultModelClient.getModelVersion());

        // 6. Blank key in prod fails fast
        Environment prodEnv = new MockEnvironment().withProperty("spring.profiles.active", "prod");
        ((MockEnvironment) prodEnv).setActiveProfiles("prod");
        GeminiTriageClient prodClient = new GeminiTriageClient(
                promptSanitizer, outputValidator, fallbackClient, objectMapper,
                prodEnv, HttpClient.newHttpClient(), "", "gemini-3.5-flash-lite", wireMockServer.baseUrl(), 10);
        BusinessException prodEx = assertThrows(BusinessException.class,
                () -> prodClient.classify(sampleTicket, departments));
        assertEquals(ErrorCode.AI_TRIAGE_FAILED, prodEx.getErrorCode());
    }

    @Test
    @DisplayName("RoutingTriageClient switches dynamically between CLAUDE and GEMINI via DynamicConfigService")
    void shouldRouteBetweenClaudeAndGeminiDynamically() {
        ClaudeTriageClient claudeMock = mock(ClaudeTriageClient.class);
        GeminiTriageClient geminiMock = mock(GeminiTriageClient.class);
        DynamicConfigService configMock = mock(DynamicConfigService.class);

        when(claudeMock.getModelVersion()).thenReturn("claude-3-5-sonnet-20241022");
        when(geminiMock.getModelVersion()).thenReturn("gemini:gemini-3.5-flash-lite");

        RoutingTriageClient router = new RoutingTriageClient(claudeMock, geminiMock, configMock, "CLAUDE");

        when(configMock.getString("ai.triage.provider", "CLAUDE")).thenReturn("CLAUDE");
        assertEquals("CLAUDE", router.getActiveProviderName());
        assertEquals("claude-3-5-sonnet-20241022", router.getModelVersion());
        router.classify(sampleTicket, departments, "sys-prompt");
        verify(claudeMock).classify(sampleTicket, departments, "sys-prompt");

        when(configMock.getString("ai.triage.provider", "CLAUDE")).thenReturn("GEMINI");
        assertEquals("GEMINI", router.getActiveProviderName());
        assertEquals("gemini:gemini-3.5-flash-lite", router.getModelVersion());
        router.classify(sampleTicket, departments, "sys-prompt");
        verify(geminiMock).classify(sampleTicket, departments, "sys-prompt");
    }
}
