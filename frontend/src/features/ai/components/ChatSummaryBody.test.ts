import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import { createI18n } from 'vue-i18n'
import en from '../../../shared/locales/en.json'
import type { ChatSummary } from '../types'
import ChatSummaryBody from './ChatSummaryBody.vue'

function mountBody(summary: ChatSummary) {
  const i18n = createI18n({ legacy: false, locale: 'en', messages: { en } })
  return mount(ChatSummaryBody, { props: { summary, text: 'plain text' }, global: { plugins: [i18n] } })
}

const full: ChatSummary = {
  overview: 'The team discussed progress.',
  topics: ['Progress', 'Next week'],
  decisions: ['Ship on Friday'],
  actionItems: [
    { task: 'Send the report', owner: 'Ann' },
    { task: 'Review the plan', owner: '' },
  ],
  openQuestions: ['Who tests?'],
}

describe('ChatSummaryBody', () => {
  it('should_renderEverySection_when_summaryIsComplete', () => {
    const wrapper = mountBody(full)

    expect(wrapper.text()).toContain('Overview')
    expect(wrapper.find('[data-testid=chat-summary-overview]').text()).toBe('The team discussed progress.')
    expect(wrapper.text()).toContain('Main topics')
    expect(wrapper.text()).toContain('Ship on Friday')
    expect(wrapper.text()).toContain('Open questions')
    expect(wrapper.findAll('[data-testid=chat-summary-action]')).toHaveLength(2)
  })

  it('should_showOwnerOrUnassigned_when_actionItemHasNoOwner', () => {
    const actions = mountBody(full).findAll('[data-testid=chat-summary-action]')

    expect(actions[0].text()).toContain('Ann')
    expect(actions[1].text()).toContain('Unassigned')
  })

  it('should_hideEmptySections_when_modelLeavesThemEmpty', () => {
    const wrapper = mountBody({ overview: 'Only overview', topics: [], decisions: [], actionItems: [], openQuestions: [] })

    expect(wrapper.text()).toContain('Only overview')
    expect(wrapper.text()).not.toContain('Decisions')
    expect(wrapper.text()).not.toContain('Action items')
    expect(wrapper.text()).not.toContain('Nothing to report')
  })

  it('should_showEmptyMessage_when_nothingToReport', () => {
    const wrapper = mountBody({ overview: '', topics: [], decisions: [], actionItems: [], openQuestions: [] })

    expect(wrapper.text()).toContain('Nothing to report')
  })

  it('should_renderModelTextAsPlainText_when_itContainsHtml', () => {
    const wrapper = mountBody({ ...full, overview: '<img src=x onerror=alert(1)>' })

    expect(wrapper.find('img').exists()).toBe(false)
    expect(wrapper.find('[data-testid=chat-summary-overview]').text()).toContain('<img')
  })
})
