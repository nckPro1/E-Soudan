package com.soudan.ai.llm;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.soudan.ai.service.AiProperties;
import com.soudan.common.api.ErrorCode;
import com.soudan.common.exception.BusinessException;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.anthropic.AnthropicChatModel;
import dev.langchain4j.model.anthropic.AnthropicStreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ToolChoice;
import dev.langchain4j.model.chat.request.json.JsonArraySchema;
import dev.langchain4j.model.chat.request.json.JsonBooleanSchema;
import dev.langchain4j.model.chat.request.json.JsonIntegerSchema;
import dev.langchain4j.model.chat.request.json.JsonNumberSchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonSchemaElement;
import dev.langchain4j.model.chat.request.json.JsonStringSchema;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;

/**
 * Gọi Claude qua LangChain4j (chỉ dùng thư viện lõi, không dùng starter Spring). Ngoài trả lời một lần còn hỗ trợ:
 * <ul>
 * <li><b>streaming</b>: từng đoạn chữ được đẩy ra ngay khi mô hình sinh;</li>
 * <li><b>structured output</b>: schema được dựng từ record rồi ép mô hình trả đúng cấu trúc bằng tool use
 * ({@code tool_choice} bắt buộc), nên không phải đoán JSON trong chữ tự do.</li>
 * </ul>
 * Khoá lấy từ cấu hình, không bao giờ ghi vào log; lỗi chỉ ghi loại lỗi, không ghi nội dung (có dữ liệu công ty).
 */
public class LangChainLlmClient implements LlmClient {

	private static final Logger log = LoggerFactory.getLogger(LangChainLlmClient.class);
	private static final String TOOL_NAME = "return_result";

	private final AnthropicChatModel chat;
	private final AnthropicStreamingChatModel streaming;
	private final AiProperties props;

	public LangChainLlmClient(AiProperties props) {
		this.props = props;
		String baseUrl = apiBase(props.baseUrl());
		this.chat = AnthropicChatModel.builder().apiKey(props.apiKey()).baseUrl(baseUrl).modelName(props.model())
				.maxTokens(props.maxTokens()).timeout(props.timeout()).maxRetries(1).build();
		this.streaming = AnthropicStreamingChatModel.builder().apiKey(props.apiKey()).baseUrl(baseUrl)
				.modelName(props.model()).maxTokens(props.maxTokens()).timeout(props.timeout()).build();
	}

	/**
	 * LangChain4j nối thẳng "messages" vào địa chỉ gốc nên địa chỉ phải kết thúc bằng "/v1/". Cấu hình của dự án chỉ ghi
	 * máy chủ (https://api.anthropic.com, dùng chung với bản REST tự viết) nên bổ sung phần còn thiếu ở đây.
	 */
	static String apiBase(String configured) {
		String base = configured.strip();
		while (base.endsWith("/")) {
			base = base.substring(0, base.length() - 1);
		}
		return (base.endsWith("/v1") ? base : base + "/v1") + "/";
	}

	@Override
	public String complete(String system, List<Turn> turns, int maxTokens) {
		try {
			ChatResponse response = chat.chat(request(system, turns, maxTokens).build());
			String text = response.aiMessage() == null ? null : response.aiMessage().text();
			if (text == null || text.isBlank()) {
				throw new BusinessException(ErrorCode.AI_UPSTREAM_ERROR);
			}
			return text.strip();
		} catch (RuntimeException e) {
			throw upstream(e);
		}
	}

	@Override
	public void stream(String system, List<Turn> turns, int maxTokens, Consumer<String> onToken) {
		CompletableFuture<Void> done = new CompletableFuture<>();
		try {
			streaming.chat(request(system, turns, maxTokens).build(), new StreamingChatResponseHandler() {
				@Override
				public void onPartialResponse(String partial) {
					if (partial == null || partial.isEmpty() || done.isCompletedExceptionally()) {
						return;
					}
					try {
						onToken.accept(partial);
					} catch (RuntimeException e) {
						// Người nhận đã ngắt kết nối: dừng chờ
						done.completeExceptionally(e);
					}
				}

				@Override
				public void onCompleteResponse(ChatResponse response) {
					done.complete(null);
				}

				@Override
				public void onError(Throwable error) {
					done.completeExceptionally(error);
				}
			});
			done.get(props.timeout().toMillis() + 5_000, TimeUnit.MILLISECONDS);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new BusinessException(ErrorCode.AI_UPSTREAM_ERROR);
		} catch (ExecutionException e) {
			throw upstream(e.getCause() == null ? e : e.getCause());
		} catch (TimeoutException e) {
			throw upstream(e);
		} catch (RuntimeException e) {
			throw upstream(e);
		}
	}

	@Override
	public <T> T completeJson(String system, List<Turn> turns, int maxTokens, Class<T> type) {
		try {
			ToolSpecification tool = ToolSpecification.builder().name(TOOL_NAME)
					.description("Trả kết quả cuối cùng theo đúng cấu trúc đã định").parameters(schemaOf(type)).build();
			ChatResponse response = chat.chat(request(system, turns, maxTokens).toolSpecifications(tool)
					.toolChoice(ToolChoice.REQUIRED).build());
			AiMessage message = response.aiMessage();
			if (message != null && message.hasToolExecutionRequests()) {
				ToolExecutionRequest call = message.toolExecutionRequests().get(0);
				return JsonOutput.parse(call.arguments(), type);
			}
			// Mô hình không gọi tool (hiếm): thử đọc JSON trong chữ
			String text = message == null ? null : message.text();
			if (text == null || text.isBlank()) {
				throw new BusinessException(ErrorCode.AI_UPSTREAM_ERROR);
			}
			return JsonOutput.parse(text, type);
		} catch (RuntimeException e) {
			throw upstream(e);
		}
	}

	private static ChatRequest.Builder request(String system, List<Turn> turns, int maxTokens) {
		List<ChatMessage> messages = new ArrayList<>();
		messages.add(SystemMessage.from(system));
		for (Turn t : turns) {
			messages.add("assistant".equals(t.role()) ? AiMessage.from(t.content()) : UserMessage.from(t.content()));
		}
		return ChatRequest.builder().messages(messages).maxOutputTokens(maxTokens);
	}

	private static BusinessException upstream(Throwable e) {
		if (e instanceof BusinessException b) {
			return b;
		}
		// Chỉ ghi loại lỗi, không ghi nội dung yêu cầu hay khoá
		log.warn("Gọi mô hình thất bại: {}", e.getClass().getSimpleName());
		return new BusinessException(ErrorCode.AI_UPSTREAM_ERROR);
	}

	// ---- dựng JSON schema từ record ----

	/** Schema của một record: mọi thành phần đều bắt buộc; List&lt;X&gt; thành mảng; record lồng nhau thành đối tượng. */
	static JsonObjectSchema schemaOf(Class<?> type) {
		if (!type.isRecord()) {
			throw new IllegalArgumentException("Structured output chỉ hỗ trợ record: " + type.getName());
		}
		JsonObjectSchema.Builder builder = JsonObjectSchema.builder();
		List<String> required = new ArrayList<>();
		for (RecordComponent c : type.getRecordComponents()) {
			builder.addProperty(c.getName(), elementOf(c.getGenericType()));
			required.add(c.getName());
		}
		return builder.required(required).build();
	}

	private static JsonSchemaElement elementOf(Type type) {
		if (type instanceof ParameterizedType p && p.getRawType() instanceof Class<?> raw && List.class.isAssignableFrom(raw)) {
			return JsonArraySchema.builder().items(elementOf(p.getActualTypeArguments()[0])).build();
		}
		if (type instanceof Class<?> c) {
			if (c == String.class) {
				return JsonStringSchema.builder().build();
			}
			if (c == int.class || c == Integer.class || c == long.class || c == Long.class) {
				return JsonIntegerSchema.builder().build();
			}
			if (c == double.class || c == Double.class || c == float.class || c == Float.class) {
				return JsonNumberSchema.builder().build();
			}
			if (c == boolean.class || c == Boolean.class) {
				return JsonBooleanSchema.builder().build();
			}
			if (c.isRecord()) {
				return schemaOf(c);
			}
		}
		throw new IllegalArgumentException("Kiểu chưa hỗ trợ trong structured output: " + type.getTypeName());
	}
}
