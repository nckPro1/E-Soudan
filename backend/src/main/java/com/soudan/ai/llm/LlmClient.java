package com.soudan.ai.llm;

import java.util.List;
import java.util.function.Consumer;

/** Cổng gọi mô hình ngôn ngữ. Test thay bằng bản giả; chạy thật dùng {@link LangChainLlmClient} hoặc {@link AnthropicLlmClient}. */
public interface LlmClient {

	/** Một lượt hội thoại: role là "user" hoặc "assistant". */
	record Turn(String role, String content) {
	}

	/** Gọi mô hình và trả về phần chữ của câu trả lời. Lỗi thì ném {@code BusinessException} có mã AI_*. */
	String complete(String system, List<Turn> turns, int maxTokens);

	/**
	 * Gọi mô hình và đẩy từng đoạn chữ cho {@code onToken} ngay khi mô hình sinh ra (streaming). Hàm chỉ trả về khi mô
	 * hình đã trả lời xong. Mặc định (nhà cung cấp không hỗ trợ streaming) là gọi một lần rồi đẩy cả câu trả lời.
	 */
	default void stream(String system, List<Turn> turns, int maxTokens, Consumer<String> onToken) {
		onToken.accept(complete(system, turns, maxTokens));
	}

	/**
	 * Structured output: trả về đối tượng {@code type} (record) thay vì chữ tự do. Mặc định là bắt mô hình trả JSON
	 * theo mô tả trong prompt rồi parse; bản LangChain4j ép theo schema bằng tool use nên không phụ thuộc vào việc
	 * mô hình có chịu viết JSON đúng không. Parse thất bại thì ném {@code AI_UPSTREAM_ERROR}.
	 */
	default <T> T completeJson(String system, List<Turn> turns, int maxTokens, Class<T> type) {
		String rule = "\nChỉ trả về MỘT đối tượng JSON hợp lệ đúng theo cấu trúc được mô tả, không kèm lời dẫn hay ```.";
		return JsonOutput.parse(complete(system + rule, turns, maxTokens), type);
	}
}
