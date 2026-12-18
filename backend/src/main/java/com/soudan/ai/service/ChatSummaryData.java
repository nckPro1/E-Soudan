package com.soudan.ai.service;

import java.util.List;

/**
 * Kết quả tóm tắt cuộc trò chuyện ở dạng có cấu trúc (structured output) để giao diện hiển thị từng mục thay vì một khối
 * chữ. Trường nào mô hình bỏ trống sẽ là danh sách rỗng hoặc chuỗi rỗng.
 */
public record ChatSummaryData(String overview, List<String> topics, List<String> decisions, List<ActionItem> actionItems,
		List<String> openQuestions) {

	/** Một việc cần làm; owner rỗng nếu cuộc trò chuyện không nói ai phụ trách. */
	public record ActionItem(String task, String owner) {
	}

	public ChatSummaryData {
		overview = overview == null ? "" : overview.strip();
		topics = clean(topics);
		decisions = clean(decisions);
		actionItems = actionItems == null ? List.of()
				: actionItems.stream().filter(a -> a != null && a.task() != null && !a.task().isBlank())
						.map(a -> new ActionItem(a.task().strip(), a.owner() == null ? "" : a.owner().strip())).toList();
		openQuestions = clean(openQuestions);
	}

	private static List<String> clean(List<String> values) {
		return values == null ? List.of()
				: values.stream().filter(v -> v != null && !v.isBlank()).map(String::strip).toList();
	}

	/** Bản chữ thuần của cùng nội dung (dùng làm {@code text} để giao diện cũ và nút sao chép vẫn chạy). */
	public String toText(String lang) {
		String[] label = switch (lang == null ? "vi" : lang) {
			case "ja" -> new String[] { "概要", "主なトピック", "決定事項", "やるべきこと", "未解決の質問" };
			case "en" -> new String[] { "Overview", "Main topics", "Decisions", "Action items", "Open questions" };
			default -> new String[] { "Tổng quan", "Chủ đề chính", "Quyết định", "Việc cần làm", "Câu hỏi còn bỏ ngỏ" };
		};
		StringBuilder out = new StringBuilder();
		if (!overview.isEmpty()) {
			out.append(label[0]).append(": ").append(overview).append('\n');
		}
		section(out, label[1], topics);
		section(out, label[2], decisions);
		section(out, label[3], actionItems.stream().map(a -> a.owner().isEmpty() ? a.task() : a.task() + " (" + a.owner() + ")").toList());
		section(out, label[4], openQuestions);
		return out.toString().strip();
	}

	private static void section(StringBuilder out, String title, List<String> items) {
		if (items.isEmpty()) {
			return;
		}
		out.append('\n').append(title).append(":\n");
		items.forEach(i -> out.append("- ").append(i).append('\n'));
	}
}
