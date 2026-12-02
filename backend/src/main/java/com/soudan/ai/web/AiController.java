package com.soudan.ai.web;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.soudan.ai.service.AiService;
import com.soudan.ai.service.AiService.Answer;
import com.soudan.ai.service.AiService.HistoryTurn;
import com.soudan.ai.service.AiService.PreparedAsk;
import com.soudan.ai.service.AiService.RewriteMode;
import com.soudan.ai.service.ChatSummaryData;
import com.soudan.common.api.ApiResponse;
import com.soudan.common.api.ErrorCode;
import com.soudan.common.exception.BusinessException;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Trợ lý AI cho người đang đăng nhập (mọi vai trò trừ Admin). Mọi dữ liệu AI đọc đều đã lọc theo quyền của người hỏi. */
@RestController
@RequestMapping("/api/v1/ai")
public class AiController {

	private static final String LANG = "vi|ja|en";

	public record HistoryItem(@Pattern(regexp = "user|assistant") String role, @Size(max = 4000) String text) {
	}

	public record AskRequest(@Size(max = 1000) String question, @Size(max = 12) List<@Valid HistoryItem> history,
			@Pattern(regexp = LANG) String lang) {
	}

	public record CommunitySummaryRequest(@NotNull Long communityId, LocalDate from, LocalDate to,
			@Pattern(regexp = LANG) String lang) {
	}

	public record ChatSummaryRequest(@NotNull Long conversationId, Integer hours, @Pattern(regexp = LANG) String lang) {
	}

	public record LangRequest(@Pattern(regexp = LANG) String lang) {
	}

	public record RewriteRequest(@Size(max = 4000) String text, @NotNull RewriteMode mode,
			@Pattern(regexp = LANG) String lang) {
	}

	public record PlanRequest(Integer days, @Pattern(regexp = LANG) String lang) {
	}

	public record SourceResponse(int n, String kind, String title, String path, java.time.Instant at) {
	}

	/** {@code structured} chỉ có ở tính năng trả dữ liệu có cấu trúc (tóm tắt chat); các tính năng khác là null và không xuất hiện. */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record AnswerResponse(String text, List<SourceResponse> sources, ChatSummaryData structured) {
		static AnswerResponse of(Answer a) {
			return new AnswerResponse(a.text(),
					a.sources().stream().map(s -> new SourceResponse(s.n(), s.kind(), s.title(), s.path(), s.at())).toList(),
					a.structured());
		}
	}

	/** Thời gian tối đa giữ một kết nối streaming (lớn hơn thời gian chờ mô hình). */
	private static final long STREAM_TIMEOUT_MS = 120_000L;
	private static final ExecutorService STREAMS = Executors.newVirtualThreadPerTaskExecutor();

	private final AiService service;

	public AiController(AiService service) {
		this.service = service;
	}

	/** Trợ lý đã cấu hình chưa (để giao diện báo cho người dùng thay vì để họ thử rồi gặp lỗi). */
	@GetMapping("/status")
	public ApiResponse<Map<String, Boolean>> status() {
		return ApiResponse.ok(Map.of("enabled", service.enabled()));
	}

	@PostMapping("/ask")
	public ApiResponse<AnswerResponse> ask(@Valid @RequestBody AskRequest request) {
		List<HistoryTurn> history = request.history() == null ? List.of()
				: request.history().stream().map(h -> new HistoryTurn(h.role(), h.text())).toList();
		return ApiResponse.ok(AnswerResponse.of(service.ask(request.question(), history, request.lang())));
	}

	/**
	 * Hỏi đáp dạng streaming (Server-Sent Events). Sự kiện: {@code token} (một đoạn chữ), {@code done} (câu trả lời đầy đủ
	 * kèm nguồn) hoặc {@code error} (mã lỗi). Lỗi xảy ra trước khi mô hình trả lời (không có quyền, hết lượt, thiếu
	 * câu hỏi) vẫn trả JSON lỗi bình thường với mã HTTP tương ứng.
	 */
	@PostMapping(value = "/ask/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
	public SseEmitter askStream(@Valid @RequestBody AskRequest request) {
		List<HistoryTurn> history = request.history() == null ? List.of()
				: request.history().stream().map(h -> new HistoryTurn(h.role(), h.text())).toList();
		// Chạy trên luồng của request: cần người dùng đang đăng nhập để lọc quyền dữ liệu
		PreparedAsk prepared = service.prepareAsk(request.question(), history, request.lang());
		SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT_MS);
		STREAMS.execute(() -> {
			try {
				Answer answer = service.streamAsk(prepared, token -> send(emitter, "token", Map.of("t", token)));
				send(emitter, "done", AnswerResponse.of(answer));
				emitter.complete();
			} catch (BusinessException e) {
				sendError(emitter, e.getCode().name(), e.getMessage());
			} catch (RuntimeException e) {
				// Người dùng đóng trang giữa chừng cũng vào đây; không ghi nội dung câu hỏi hay câu trả lời
				sendError(emitter, ErrorCode.AI_UPSTREAM_ERROR.name(), ErrorCode.AI_UPSTREAM_ERROR.defaultMessage());
			}
		});
		return emitter;
	}

	private static void send(SseEmitter emitter, String event, Object data) {
		try {
			emitter.send(SseEmitter.event().name(event).data(data, MediaType.APPLICATION_JSON));
		} catch (IOException e) {
			// Trình duyệt đã ngắt kết nối: ném để dừng việc gọi mô hình
			throw new UncheckedIOException(e);
		}
	}

	private static void sendError(SseEmitter emitter, String code, String message) {
		try {
			emitter.send(SseEmitter.event().name("error").data(Map.of("code", code, "message", message), MediaType.APPLICATION_JSON));
			emitter.complete();
		} catch (IOException | RuntimeException e) {
			emitter.completeWithError(e);
		}
	}

	@PostMapping("/summaries/community")
	public ApiResponse<AnswerResponse> summarizeCommunity(@Valid @RequestBody CommunitySummaryRequest request) {
		return ApiResponse.ok(AnswerResponse.of(
				service.summarizeCommunity(request.communityId(), request.from(), request.to(), request.lang())));
	}

	@PostMapping("/summaries/chat")
	public ApiResponse<AnswerResponse> summarizeChat(@Valid @RequestBody ChatSummaryRequest request) {
		return ApiResponse.ok(AnswerResponse.of(service.summarizeChat(request.conversationId(),
				request.hours() == null ? 24 : request.hours(), request.lang())));
	}

	@PostMapping("/assist/draft-report")
	public ApiResponse<AnswerResponse> draftReport(@Valid @RequestBody LangRequest request) {
		return ApiResponse.ok(AnswerResponse.of(service.draftReport(request.lang())));
	}

	@PostMapping("/assist/rewrite")
	public ApiResponse<AnswerResponse> rewrite(@Valid @RequestBody RewriteRequest request) {
		return ApiResponse.ok(AnswerResponse.of(service.rewrite(request.text(), request.mode(), request.lang())));
	}

	@PostMapping("/plan")
	public ApiResponse<AnswerResponse> plan(@Valid @RequestBody PlanRequest request) {
		return ApiResponse.ok(AnswerResponse.of(service.plan(request.days() == null ? 7 : request.days(), request.lang())));
	}
}
