import { describe, expect, it, vi } from 'vitest'

const req = vi.hoisted(() => ({ request: vi.fn(), requestRaw: vi.fn() }))
vi.mock('../http', () => ({ request: req.request, requestRaw: req.requestRaw }))

import { approvalDetail } from '../approval'
import { uploadImportFile, uploadImportFileRaw } from '../import'
import { revokeToken } from '../oauth2Token'
import { definitionVersions, getPublishedDefinition } from '../workflow'

describe('字符串路径段 URL 编码', () => {
  it('processKey/jti/导入编码/流程实例 ID 中的斜杠与问号不会破坏路由', () => {
    const special = 'a/b?c#d'
    const encoded = encodeURIComponent(special)

    approvalDetail(special)
    expect(req.request).toHaveBeenLastCalledWith(expect.objectContaining({
      url: `/api/approval/portal/detail/${encoded}`
    }))

    getPublishedDefinition(special)
    expect(req.request).toHaveBeenLastCalledWith(expect.objectContaining({
      url: `/api/workflow/definitions/published/${encoded}`
    }))

    definitionVersions(special)
    expect(req.request).toHaveBeenLastCalledWith(expect.objectContaining({
      url: `/api/workflow/monitor/definition-versions/${encoded}`
    }))

    revokeToken(special)
    expect(req.request).toHaveBeenLastCalledWith(expect.objectContaining({
      url: `/api/system/oauth2-tokens/${encoded}/revoke`
    }))

    uploadImportFile(special, new Blob())
    expect(req.request).toHaveBeenLastCalledWith(expect.objectContaining({
      url: `/api/system/import/${encoded}`
    }))

    uploadImportFileRaw(special, new Blob())
    expect(req.requestRaw).toHaveBeenLastCalledWith(expect.objectContaining({
      url: `/api/system/import/${encoded}`
    }))
  })
})
