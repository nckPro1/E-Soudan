package com.soudan.ai.llm;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.soudan.common.api.ErrorCode;
import com.soudan.common.exception.BusinessException;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Đọc JSON mà mô hình trả về thành record. Chịu được lời dẫn thừa hoặc hàng rào ``` quanh JSON. */
final class JsonOutput {

	private static final Logger log = LoggerFactory.getLogger(JsonOutput.class);
	private static final JsonMapper MAPPER = JsonMapper.builder().build();

	private JsonOutput() {
	}

	static <T> T parse(String raw, Class<T> type) {
		String json = extract(raw);
		try {
			return MAPPER.readValue(json, type);
		} catch (JacksonException e) {
			// Chỉ ghi loại lỗi, không ghi nội dung (có thể chứa dữ liệu công ty)
			log.warn("Mô hình trả JSON không đọc được: {}", e.getClass().getSimpleName());
			throw new BusinessException(ErrorCode.AI_UPSTREAM_ERROR);
		}
	}

	/** Lấy đoạn từ dấu '{' đầu tiên đến dấu '}' cuối cùng. */
	static String extract(String raw) {
		if (raw == null) {
			return "";
		}
		int start = raw.indexOf('{');
		int end = raw.lastIndexOf('}');
		return start >= 0 && end > start ? raw.substring(start, end + 1) : raw.strip();
	}
}
