<script setup lang="ts">
import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import type { ChatSummary } from '../types'

/**
 * Tóm tắt cuộc trò chuyện có cấu trúc (structured output): hiển thị từng mục (tổng quan, chủ đề, quyết định, việc cần làm,
 * câu hỏi bỏ ngỏ) thay vì một khối chữ. Mục nào trống thì ẩn. Nội dung là văn bản thuần, Vue tự escape.
 */
const props = defineProps<{ summary: ChatSummary; text: string }>()

const { t } = useI18n()
const copied = ref(false)

const lists = computed(() =>
  [
    { key: 'topics', items: props.summary.topics },
    { key: 'decisions', items: props.summary.decisions },
    { key: 'openQuestions', items: props.summary.openQuestions },
  ].filter((section) => section.items.length > 0),
)

const isEmpty = computed(
  () => !props.summary.overview && lists.value.length === 0 && props.summary.actionItems.length === 0,
)

async function copy() {
  try {
    await navigator.clipboard.writeText(props.text)
    copied.value = true
    setTimeout(() => (copied.value = false), 1500)
  } catch {
    // Trình duyệt chặn clipboard: người dùng vẫn bôi đen sao chép tay được
  }
}
</script>

<template>
  <div
    class="space-y-3 text-[0.8125rem] leading-relaxed text-[#242424]"
    data-testid="chat-summary"
  >
    <p
      v-if="isEmpty"
      class="text-[#616161]"
    >
      {{ t('ai.chatSummary.empty') }}
    </p>

    <section v-if="summary.overview">
      <h4 class="mb-1 text-xs font-semibold uppercase tracking-wide text-[#4f52b2]">
        {{ t('ai.chatSummary.overview') }}
      </h4>
      <p
        class="whitespace-pre-wrap break-words"
        data-testid="chat-summary-overview"
      >
        {{ summary.overview }}
      </p>
    </section>

    <section
      v-for="section in lists"
      :key="section.key"
    >
      <h4 class="mb-1 text-xs font-semibold uppercase tracking-wide text-[#4f52b2]">
        {{ t(`ai.chatSummary.${section.key}`) }}
      </h4>
      <ul class="list-disc space-y-0.5 pl-5">
        <li
          v-for="(item, index) in section.items"
          :key="index"
          class="break-words"
        >
          {{ item }}
        </li>
      </ul>
    </section>

    <section v-if="summary.actionItems.length > 0">
      <h4 class="mb-1 text-xs font-semibold uppercase tracking-wide text-[#4f52b2]">
        {{ t('ai.chatSummary.actionItems') }}
      </h4>
      <ul class="space-y-1">
        <li
          v-for="(item, index) in summary.actionItems"
          :key="index"
          class="flex flex-wrap items-baseline gap-2 break-words"
          data-testid="chat-summary-action"
        >
          <span>{{ item.task }}</span>
          <span
            class="shrink-0 rounded border border-[#e1dfdd] px-1.5 text-[0.6875rem]"
            :class="item.owner ? 'text-[#4f52b2]' : 'text-[#616161]'"
          >{{ item.owner || t('ai.chatSummary.unassigned') }}</span>
        </li>
      </ul>
    </section>

    <button
      type="button"
      class="btn"
      data-testid="ai-copy"
      @click="copy"
    >
      {{ copied ? t('ai.copied') : t('ai.copy') }}
    </button>
  </div>
</template>
