import { expect, test } from 'bun:test'
import { createProjectBindingEntry } from '@/lib/centerIsolation'
import { createBoundHubTask, syncHubSessionToDaemon } from '@/lib/transparentHubLedger'

const binding = createProjectBindingEntry({centerId:'hub-a', tenantId:'t1', projectId:'repo', centerUrl:'https://hub.test', workspacePath:'D:/project'})
const profile = {id:'hub-a', name:'Hub', tenantId:'t1', baseUrl:'https://hub.test', basePath:'/api/harness', accessToken:'test-only'}
const input = {title:' Task ',goal:' Deliver ',idempotencyKey:'idem_test'}

test('only the bound tenant and project receive the task and retries preserve the request key', async () => {
  const original = globalThis.fetch
  const calls: string[] = []
  globalThis.fetch = (async (url, init) => {
    calls.push(String(url))
    const headers = new Headers(init?.headers)
    expect(headers.get('Idempotency-Key')).toBe(input.idempotencyKey)
    expect(headers.get('X-Ai4j-Tenant-Id')).toBe('t1')
    expect(init?.method).toBe('POST')
    expect(JSON.parse(String(init?.body))).toEqual({scopeKey:'repo',title:'Task',goal:'Deliver'})
    return Response.json({task:{taskId:'server-id',scopeKey:calls.length === 1 ? 'other' : 'repo'}})
  }) as typeof fetch
  try {
    await expect(createBoundHubTask(binding,input,[profile])).rejects.toThrow('HUB_TASK_UNCONFIRMED')
    expect((await createBoundHubTask(binding,input,[profile])).taskId).toBe('server-id')
    expect(calls).toEqual(Array(2).fill('https://hub.test/api/harness/tasks'))
  } finally { globalThis.fetch = original }
})

test('never submit through a stale profile, tenant, local binding or unsigned client', async () => {
  for (const change of [{id:'hub-b'}, {tenantId:'other'}, {baseUrl:'https://other.test'}]) {
    await expect(createBoundHubTask(binding,input,[{...profile,...change}])).rejects.toThrow('HUB_BINDING_MISMATCH')
  }
  await expect(createBoundHubTask({...binding,authority:'LOCAL_PERSONAL'},input,[profile])).rejects.toThrow('HUB_BINDING_MISMATCH')
  await expect(createBoundHubTask(binding,input,[])).rejects.toThrow('HUB_AUTH_REQUIRED')
})

test('syncHubSessionToDaemon pushes in-memory session on sign-in and clears on discovery-only or sign-out', () => {
  const calls: Array<{ method: string; path: string; body: unknown }> = []
  const daemon = { request: async (method: string, path: string, body?: unknown) => { calls.push({ method, path, body }); return {} } }
  syncHubSessionToDaemon(daemon, { ...profile, principal: { tenantId: 't1', principalId: 'u1', displayName: 'U1', roles: [], scopes: [] } })
  syncHubSessionToDaemon(daemon, profile, { discoveryOnly: true })
  syncHubSessionToDaemon(daemon, { ...profile, accessToken: undefined })
  expect(calls).toEqual([
    { method: 'POST', path: '/harness/center/session', body: { centerId: 'hub-a', baseUrl: 'https://hub.test', basePath: '/api/harness', tenantId: 't1', accessToken: 'test-only', principalId: 'u1' } },
    { method: 'POST', path: '/harness/center/session', body: { centerId: 'hub-a' } },
    { method: 'POST', path: '/harness/center/session', body: { centerId: 'hub-a' } },
  ])
})
