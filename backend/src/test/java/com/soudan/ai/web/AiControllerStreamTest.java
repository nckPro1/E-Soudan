package com.soudan.ai.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.soudan.ai.service.AiService;
import com.soudan.ai.service.AiService.Answer;
import com.soudan.ai.service.AiService.PreparedAsk;
import com.soudan.common.api.ErrorCode;
import com.soudan.common.exception.BusinessException;

/** Định dạng luồng SSE của {@code /ai/ask/stream}: token, done, error. Không cần CSDL; AiService được giả. */
class AiControllerStreamTest {

	private AiService service;
	private MockMvc mvc;
	private final PreparedAsk prepared = new PreparedAsk("sys", List.of(), List.of());

	@BeforeEach
	void setUp() {
		service = mock(AiService.class);
		mvc = MockMvcBuilders.standaloneSetup(new AiController(service)).build();
		when(service.prepareAsk(any(), any(), any())).thenReturn(prepared);
	}

	private String run() throws Exception {
		MvcResult started = mvc.perform(post("/api/v1/ai/ask/stream").contentType(MediaType.APPLICATION_JSON)
				.content("{\"question\":\"hi\",\"lang\":\"vi\"}")).andExpect(request().asyncStarted()).andReturn();
		for (int i = 0; i < 100; i++) {
			String body = started.getResponse().getContentAsString(StandardCharsets.UTF_8);
			if (body.contains("event:done") || body.contains("event:error")) {
				return body;
			}
			Thread.sleep(50);
		}
		return started.getResponse().getContentAsString(StandardCharsets.UTF_8);
	}

	@Test
	void should_sendTokensInOrderThenDone_when_modelStreams() throws Exception {
		when(service.streamAsk(any(), any())).thenAnswer(call -> {
			Consumer<String> onToken = call.getArgument(1);
			onToken.accept("Xin ");
			onToken.accept("chào");
			return new Answer("Xin chào", List.of());
		});

		String body = run();

		assertThat(body.indexOf("\"t\":\"Xin \"")).isPositive().isLessThan(body.indexOf("\"t\":\"chào\""));
		assertThat(body).contains("event:token").contains("event:done").contains("\"text\":\"Xin chào\"")
				.doesNotContain("event:error").doesNotContain("\"structured\"");
	}

	@Test
	void should_escapeNewlinesAndQuotesInsideTokens_when_textHasThem() throws Exception {
		when(service.streamAsk(any(), any())).thenAnswer(call -> {
			Consumer<String> onToken = call.getArgument(1);
			onToken.accept("dòng 1\n- \"ý 2\"");
			return new Answer("x", List.of());
		});

		String body = run();

		// Xuống dòng và dấu nháy phải được escape trong JSON để không làm vỡ khung "data:" của SSE
		assertThat(body).contains("\"t\":\"dòng 1\\n- \\\"ý 2\\\"\"");
	}

	@Test
	void should_sendErrorEventWithCode_when_modelFails() throws Exception {
		when(service.streamAsk(any(), any())).thenThrow(new BusinessException(ErrorCode.AI_UPSTREAM_ERROR));

		String body = run();

		assertThat(body).contains("event:error").contains("AI_UPSTREAM_ERROR").doesNotContain("event:done");
	}

	@Test
	void should_notLeakInternalDetail_when_unexpectedErrorOccurs() throws Exception {
		when(service.streamAsk(any(), any())).thenThrow(new IllegalStateException("mật khẩu db=hunter2"));

		String body = run();

		assertThat(body).contains("event:error").contains("AI_UPSTREAM_ERROR").doesNotContain("hunter2");
	}
}
