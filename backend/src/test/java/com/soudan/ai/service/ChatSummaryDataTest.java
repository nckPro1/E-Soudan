package com.soudan.ai.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.soudan.ai.service.ChatSummaryData.ActionItem;

class ChatSummaryDataTest {

	@Test
	void should_dropBlankAndNullEntries_when_modelLeavesGaps() {
		ChatSummaryData data = new ChatSummaryData("  Tổng quan  ", Arrays.asList("A", " ", null, "B"), null,
				Arrays.asList(new ActionItem("Việc 1", null), new ActionItem(" ", "Ann"), null), List.of());

		assertThat(data.overview()).isEqualTo("Tổng quan");
		assertThat(data.topics()).containsExactly("A", "B");
		assertThat(data.decisions()).isEmpty();
		assertThat(data.actionItems()).containsExactly(new ActionItem("Việc 1", ""));
	}

	@Test
	void should_useEmptyDefaults_when_everythingMissing() {
		ChatSummaryData data = new ChatSummaryData(null, null, null, null, null);

		assertThat(data.overview()).isEmpty();
		assertThat(data.topics()).isEmpty();
		assertThat(data.toText("vi")).isEmpty();
	}

	@Test
	void should_renderOnlyNonEmptySectionsInRequestedLanguage_when_toText() {
		ChatSummaryData data = new ChatSummaryData("Bàn tiến độ", List.of("Tiến độ"), List.of(),
				List.of(new ActionItem("Gửi báo cáo", "Ann")), List.of());

		String vi = data.toText("vi");
		assertThat(vi).contains("Tổng quan: Bàn tiến độ").contains("Chủ đề chính:").contains("- Tiến độ")
				.contains("- Gửi báo cáo (Ann)").doesNotContain("Quyết định").doesNotContain("Câu hỏi còn bỏ ngỏ");
		assertThat(data.toText("en")).contains("Overview: Bàn tiến độ").contains("Action items:");
		assertThat(data.toText("ja")).contains("概要:");
	}
}
