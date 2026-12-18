import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter } from 'vue-router'
import { ApiError } from '../../../shared/types/api'
import en from '../../../shared/locales/en.json'
import * as aiApi from '../api'
import type { AiAnswer } from '../types'
import AskPanel from './AskPanel.vue'

vi.mock('../api')

function mountPanel() {
  const i18n = createI18n({ legacy: false, locale: 'en', messages: { en } })
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/:p(.*)*', component: { render: () => null } }] })
  return mount(AskPanel, { global: { plugins: [i18n, router] }, attachTo: document.body })
}

const withOptions = expect.objectContaining({ onToken: expect.any(Function) })

describe('AskPanel', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    document.body.innerHTML = ''
  })

  it('should_askAndShowAnswerWithSources_when_submitted', async () => {
    vi.mocked(aiApi.askStream).mockResolvedValue({
      text: 'Payment is done [1].',
      sources: [{ n: 1, kind: 'TASK', title: 'Công việc: Thanh toán', path: '/tasks/5', at: null }],
    })
    const wrapper = mountPanel()

    await wrapper.find('[data-testid=ask-input]').setValue('How is payment?')
    await wrapper.find('form').trigger('submit')
    await flushPromises()

    expect(aiApi.askStream).toHaveBeenCalledWith('How is payment?', [], 'en', withOptions)
    expect(wrapper.text()).toContain('How is payment?')
    expect(wrapper.text()).toContain('Payment is done')
    expect(wrapper.find('[data-testid=ai-cite]').exists()).toBe(true)
  })

  it('should_showTextProgressively_then_replaceWithAnswer_when_streaming', async () => {
    let finish: (answer: AiAnswer) => void = () => {}
    vi.mocked(aiApi.askStream).mockImplementation((_q, _h, _l, options) => {
      options.onToken('Payment ')
      options.onToken('is ')
      return new Promise<AiAnswer>((resolve) => {
        finish = resolve
      })
    })
    const wrapper = mountPanel()

    await wrapper.find('[data-testid=ask-input]').setValue('How is payment?')
    await wrapper.find('form').trigger('submit')
    await flushPromises()

    // Đang trả lời: chữ đã nhận hiện ra, chưa có nguồn
    expect(wrapper.find('[data-testid=ai-partial]').text()).toBe('Payment is')
    expect(wrapper.find('[data-testid=ai-answer]').exists()).toBe(false)

    finish({ text: 'Payment is done [1].', sources: [{ n: 1, kind: 'TASK', title: 'T', path: '/tasks/5', at: null }] })
    await flushPromises()

    expect(wrapper.find('[data-testid=ai-partial]').exists()).toBe(false)
    expect(wrapper.find('[data-testid=ai-answer]').text()).toContain('Payment is done')
    expect(wrapper.find('[data-testid=ai-cite]').exists()).toBe(true)
  })

  it('should_sendPreviousTurnsAsHistory_when_askingFollowUp', async () => {
    vi.mocked(aiApi.askStream).mockResolvedValue({ text: 'First answer.', sources: [] })
    const wrapper = mountPanel()
    await wrapper.find('[data-testid=ask-input]').setValue('First?')
    await wrapper.find('form').trigger('submit')
    await flushPromises()

    await wrapper.find('[data-testid=ask-input]').setValue('And then?')
    await wrapper.find('form').trigger('submit')
    await flushPromises()

    expect(aiApi.askStream).toHaveBeenLastCalledWith(
      'And then?',
      [
        { role: 'user', text: 'First?' },
        { role: 'assistant', text: 'First answer.' },
      ],
      'en',
      withOptions,
    )
  })

  it('should_showTranslatedError_when_aiFails', async () => {
    vi.mocked(aiApi.askStream).mockRejectedValue(new ApiError('AI_RATE_LIMITED', 429, 'limit'))
    const wrapper = mountPanel()

    await wrapper.find('[data-testid=ask-input]').setValue('Hello')
    await wrapper.find('form').trigger('submit')
    await flushPromises()

    expect(wrapper.text()).toContain('too many times')
  })

  it('should_showErrorInsteadOfPartialText_when_streamFailsMidway', async () => {
    vi.mocked(aiApi.askStream).mockImplementation(async (_q, _h, _l, options) => {
      options.onToken('Half an ans')
      throw new ApiError('AI_UPSTREAM_ERROR', 502, 'upstream')
    })
    const wrapper = mountPanel()

    await wrapper.find('[data-testid=ask-input]').setValue('Hello')
    await wrapper.find('form').trigger('submit')
    await flushPromises()

    expect(wrapper.find('[data-testid=ai-partial]').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('Half an ans')
    expect(wrapper.text()).toContain('Could not reach the AI model')
  })

  it('should_notSend_when_questionBlank', async () => {
    const wrapper = mountPanel()

    await wrapper.find('[data-testid=ask-input]').setValue('   ')
    await wrapper.find('form').trigger('submit')

    expect(aiApi.askStream).not.toHaveBeenCalled()
  })
})
