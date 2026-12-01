import { beforeEach, describe, expect, it, vi } from 'vitest'

const { request } = vi.hoisted(() => ({
  request: vi.fn(() => Promise.resolve({}))
}))
vi.mock('../http', () => ({ request }))

import {
  getConsumerStatus,
  pagePoison,
  retryPoison,
  discardPoison,
  batchRetryPoison,
  batchDiscardPoison
} from '../kafkaMonitor.js'

describe('Kafka 监控 API 契约', () => {
  beforeEach(() => vi.clearAllMocks())

  it('状态与死信列表走 GET 且携带分页/过滤参数', () => {
    getConsumerStatus()
    pagePoison({ page: 2, size: 20, key: 'k-1' })

    expect(request.mock.calls[0][0]).toMatchObject({
      method: 'GET',
      url: '/api/kafka/consumer/status'
    })
    expect(request.mock.calls[1][0]).toMatchObject({
      method: 'GET',
      url: '/api/kafka/consumer/poison',
      params: { page: 2, size: 20, key: 'k-1' }
    })
  })

  it('单条补偿走路径参数且对 ID 做 URI 编码', () => {
    retryPoison('a/b')
    discardPoison('p 1')

    expect(request.mock.calls[0][0]).toMatchObject({
      method: 'POST',
      url: '/api/kafka/consumer/poison/a%2Fb/retry'
    })
    expect(request.mock.calls[1][0]).toMatchObject({
      method: 'POST',
      url: '/api/kafka/consumer/poison/p%201/discard'
    })
  })

  it('批量补偿走显式 body 且路径为 batch-*', () => {
    batchRetryPoison(['a', 'b'])
    batchDiscardPoison(['c'])

    expect(request.mock.calls[0][0]).toMatchObject({
      method: 'POST',
      url: '/api/kafka/consumer/poison/batch-retry',
      data: { ids: ['a', 'b'] }
    })
    expect(request.mock.calls[1][0]).toMatchObject({
      method: 'POST',
      url: '/api/kafka/consumer/poison/batch-discard',
      data: { ids: ['c'] }
    })
  })
})
