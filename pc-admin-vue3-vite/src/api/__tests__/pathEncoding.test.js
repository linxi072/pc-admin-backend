import { describe, expect, it, vi } from 'vitest'

const req = vi.hoisted(() => ({ request: vi.fn(), requestRaw: vi.fn() }))
vi.mock('../http', () => ({ request: req.request, requestRaw: req.requestRaw }))

import { approvalDetail } from '../approval'
import { uploadImportFile, uploadImportFileRaw } from '../import'
import { revokeToken } from '../oauth2Token'
import { approvalClaim } from '../approvalActions'
import {
  definitionVersions, deleteDefinition, getDefinition, getDefinitionBpmn,
  getPublishedDefinition, instanceRecords, migrateInstance, publishDefinition,
  reassignInstance, remindTask, resumeInstance, saveDefinition, suspendInstance,
  unpublishDefinition
} from '../workflow'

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

  it('工作流定义/实例/监控与审批动作的动态路径段全部编码', () => {
    const special = 'a/b?c#d'
    const encoded = encodeURIComponent(special)
    const expectUrl = (url) => expect(req.request).toHaveBeenLastCalledWith(expect.objectContaining({ url }))

    instanceRecords(special)
    expectUrl(`/api/workflow/instances/${encoded}/records`)
    saveDefinition(special, {})
    expectUrl(`/api/workflow/definitions/${encoded}`)
    getDefinition(special)
    expectUrl(`/api/workflow/definitions/${encoded}`)
    deleteDefinition(special)
    expectUrl(`/api/workflow/definitions/${encoded}`)
    publishDefinition(special)
    expectUrl(`/api/workflow/definitions/${encoded}/publish`)
    unpublishDefinition(special)
    expectUrl(`/api/workflow/definitions/${encoded}/unpublish`)
    getDefinitionBpmn(special)
    expectUrl(`/api/workflow/definitions/${encoded}/bpmn`)
    remindTask(special)
    expectUrl(`/api/workflow/monitor/tasks/${encoded}/remind`)
    reassignInstance(special, '1')
    expectUrl(`/api/workflow/admin/instances/${encoded}/reassign`)
    suspendInstance(special)
    expectUrl(`/api/workflow/admin/instances/${encoded}/suspend`)
    resumeInstance(special)
    expectUrl(`/api/workflow/admin/instances/${encoded}/resume`)
    migrateInstance(special, '2')
    expectUrl(`/api/workflow/admin/instances/${encoded}/migrate`)
    approvalClaim(special)
    expectUrl(`/api/approval/actions/${encoded}/claim`)
  })
})
