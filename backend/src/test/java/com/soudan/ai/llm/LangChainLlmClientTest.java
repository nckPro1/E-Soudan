package com.soudan.ai.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.soudan.ai.llm.LlmClient.Turn;
import com.soudan.ai.service.AiProperties;
import com.soudan.ai.service.ChatSummaryData;
import com.soudan.common.api.ErrorCode;
import com.soudan.common.exception.BusinessException;
import com.sun.net.httpserver.HttpServer;

/**
 * Client LangChain4j nói chuyện với một máy chủ Anthropic giả (đúng định dạng Messages API): trả lời một lần, streaming
 * từng đoạn, structured output qua tool use. Không gọi ra ngoài nên không tốn tiền API.
 */
class LangChainLlmClientTest {

	private HttpServer server;
	private final AtomicReference<String> lastBody = new AtomicReference<>();
	private final AtomicReference<String> lastApiKey = new AtomicReference<>();
	private volatile int failStatus = 0;

	@BeforeEach
	void startServer() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/v1/messages", exchange -> {
			String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			lastBody.set(body);
			lastApiKey.set(exchange.getRequestHeaders().getFirst("x-api-key"));
			if (failStatus != 0) {
				byte[] err = "{\"type\":\"error\",\"error\":{\"type\":\"api_error\",\"message\":\"boom\"}}".getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().add("Content-Type", "application/json");
				exchange.sendResponseHeaders(failStatus, err.length);
				exchange.getResponseBody().write(err);
				exchange.close();
				return;
			}
			boolean stream = body.replace(" ", "").contains("\"stream\":true");
			boolean tools = body.contains("\"tools\"");
			byte[] out;
			if (stream) {
				exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
				out = sse("Xin ", "chào ", "bạn").getBytes(StandardCharsets.UTF_8);
			} else if (tools) {
				exchange.getResponseHeaders().add("Content-Type", "application/json");
				out = message("""
						{"type":"tool_use","id":"toolu_1","name":"return_result","input":{"overview":"Nhóm bàn tiến độ","topics":["Tiến độ"],
						"decisions":["Chốt thứ Sáu"],"actionItems":[{"task":"Gửi báo cáo","owner":"Ann"}],"openQuestions":[]}}""",
						"tool_use").getBytes(StandardCharsets.UTF_8);
			} else {
				exchange.getResponseHeaders().add("Content-Type", "application/json");
				out = message("{\"type\":\"text\",\"text\":\"  Xin chào  \"}", "end_turn").getBytes(StandardCharsets.UTF_8);
			}
			exchange.sendResponseHeaders(200, out.length);
			exchange.getResponseBody().write(out);
			exchange.close();
		});
		server.start();
	}

	@AfterEach
	void stopServer() {
		server.stop(0);
	}

	private LangChainLlmClient client() {
		return new LangChainLlmClient(new AiProperties("anthropic", "sk-test-key", "claude-test",
				"http://127.0.0.1:" + server.getAddress().getPort(), 500, 40, Duration.ofSeconds(10), 60, 8, 24000,
				"langchain4j"));
	}

	private static String message(String block, String stop) {
		return """
				{"id":"msg_1","type":"message","role":"assistant","model":"claude-test","content":[%s],
				"stop_reason":"%s","stop_sequence":null,"usage":{"input_tokens":5,"output_tokens":7}}""".formatted(block, stop);
	}

	private static String sse(String... parts) {
		StringBuilder out = new StringBuilder();
		out.append("event: message_start\ndata: {\"type\":\"message_start\",\"message\":{\"id\":\"msg_1\",\"type\":\"message\","
				+ "\"role\":\"assistant\",\"content\":[],\"model\":\"claude-test\",\"stop_reason\":null,\"stop_sequence\":null,"
				+ "\"usage\":{\"input_tokens\":5,\"output_tokens\":1}}}\n\n");
		out.append("event: content_block_start\ndata: {\"type\":\"content_block_start\",\"index\":0,"
				+ "\"content_block\":{\"type\":\"text\",\"text\":\"\"}}\n\n");
		for (String p : parts) {
			out.append("event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,"
					+ "\"delta\":{\"type\":\"text_delta\",\"text\":\"").append(p).append("\"}}\n\n");
		}
		out.append("event: content_block_stop\ndata: {\"type\":\"content_block_stop\",\"index\":0}\n\n");
		out.append("event: message_delta\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\","
				+ "\"stop_sequence\":null},\"usage\":{\"output_tokens\":3}}\n\n");
		out.append("event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n");
		return out.toString();
	}

	@Test
	void should_returnTrimmedText_and_sendKeyModelAndPrompt_when_complete() {
		String text = client().complete("SYSTEM-RULES", List.of(new Turn("user", "Xin chào?")), 300);

		assertThat(text).isEqualTo("Xin chào");
		assertThat(lastApiKey.get()).isEqualTo("sk-test-key");
		assertThat(lastBody.get()).contains("claude-test").contains("SYSTEM-RULES").contains("Xin chào?").contains("300");
	}

	@Test
	void should_keepConversationOrder_when_historyHasAssistantTurns() {
		client().complete("s", List.of(new Turn("user", "Q1"), new Turn("assistant", "A1"), new Turn("user", "Q2")), 100);

		String body = lastBody.get();
		assertThat(body.indexOf("Q1")).isLessThan(body.indexOf("A1"));
		assertThat(body.indexOf("A1")).isLessThan(body.indexOf("Q2"));
		assertThat(body).contains("\"assistant\"");
	}

	@Test
	void should_pushTokensInOrder_when_streaming() {
		List<String> tokens = new ArrayList<>();

		client().stream("s", List.of(new Turn("user", "hi")), 100, tokens::add);

		assertThat(tokens).containsExactly("Xin ", "chào ", "bạn");
		assertThat(lastBody.get().replace(" ", "")).contains("\"stream\":true");
	}

	@Test
	void should_returnTypedObject_when_modelCallsTool() {
		ChatSummaryData data = client().completeJson("s", List.of(new Turn("user", "tóm tắt")), 500, ChatSummaryData.class);

		assertThat(data.overview()).isEqualTo("Nhóm bàn tiến độ");
		assertThat(data.topics()).containsExactly("Tiến độ");
		assertThat(data.decisions()).containsExactly("Chốt thứ Sáu");
		assertThat(data.actionItems()).extracting(ChatSummaryData.ActionItem::task, ChatSummaryData.ActionItem::owner)
				.containsExactly(org.assertj.core.groups.Tuple.tuple("Gửi báo cáo", "Ann"));
		assertThat(data.openQuestions()).isEmpty();
	}

	@Test
	void should_forceToolUseWithSchemaBuiltFromRecord_when_completeJson() {
		client().completeJson("s", List.of(new Turn("user", "tóm tắt")), 500, ChatSummaryData.class);

		String body = lastBody.get().replace(" ", "");
		// Ép bằng tool use: có tool, bắt buộc gọi, schema dựng từ các thành phần của record (kể cả record lồng nhau)
		assertThat(body).contains("\"name\":\"return_result\"").contains("\"tool_choice\"").contains("\"any\"")
				.contains("\"overview\"").contains("\"topics\"").contains("\"actionItems\"").contains("\"owner\"")
				.contains("\"openQuestions\"");
	}

	@Test
	void should_mapToUpstreamError_when_apiFails() {
		failStatus = 500;

		assertThatThrownBy(() -> client().complete("s", List.of(new Turn("user", "x")), 100))
				.isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(ErrorCode.AI_UPSTREAM_ERROR));
		assertThatThrownBy(() -> client().stream("s", List.of(new Turn("user", "x")), 100, t -> {
		})).isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(ErrorCode.AI_UPSTREAM_ERROR));
		assertThatThrownBy(() -> client().completeJson("s", List.of(new Turn("user", "x")), 100, ChatSummaryData.class))
				.isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(ErrorCode.AI_UPSTREAM_ERROR));
	}

	@Test
	void should_notLeakApiKeyOrPrompt_when_apiFails() {
		failStatus = 500;

		assertThatThrownBy(() -> client().complete("s", List.of(new Turn("user", "BÍ-MẬT-CÔNG-TY")), 100))
				.hasMessageNotContaining("sk-test-key").hasMessageNotContaining("BÍ-MẬT-CÔNG-TY");
	}

	@Test
	void should_appendV1Once_when_normalizingBaseUrl() {
		assertThat(LangChainLlmClient.apiBase("https://api.anthropic.com")).isEqualTo("https://api.anthropic.com/v1/");
		assertThat(LangChainLlmClient.apiBase("https://api.anthropic.com/")).isEqualTo("https://api.anthropic.com/v1/");
		assertThat(LangChainLlmClient.apiBase("https://api.anthropic.com/v1")).isEqualTo("https://api.anthropic.com/v1/");
		assertThat(LangChainLlmClient.apiBase("https://api.anthropic.com/v1/")).isEqualTo("https://api.anthropic.com/v1/");
	}

	@Test
	void should_buildSchemaFromRecordComponents() {
		String schema = LangChainLlmClient.schemaOf(ChatSummaryData.class).toString();

		assertThat(schema).contains("overview").contains("topics").contains("actionItems").contains("owner");
	}
}
