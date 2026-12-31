import test from 'node:test'
import assert from 'node:assert/strict'
import { effectScope, reactive } from 'vue'
import {
  parseSseChunk,
  streamSse,
  listTools,
  listSessions,
  createSession,
  updateSession,
  deleteSession,
  listMessages,
  cancelRun,
  uploadAttachment,
  streamChat,
  streamDecision,
} from '../src/agent/agent-api.js'
import {
  reportPageContext,
  clearPageContext,
  getPageContext,
  usePageContext,
  onUiAction,
  emitUiAction,
} from '../src/agent/agent-bridge.js'

function createSseStream(chunks) {
  const encoder = new TextEncoder()
  return new ReadableStream({
    start(controller) {
      for (const chunk of chunks) {
        controller.enqueue(encoder.encode(chunk))
      }
      controller.close()
    },
  })
}

function withMockedFetch(handler, fn) {
  const originalFetch = globalThis.fetch
  globalThis.fetch = handler
  return Promise.resolve()
    .then(fn)
    .finally(() => {
      globalThis.fetch = originalFetch
    })
}

function withMockedWindow(fn) {
  const originalWindow = globalThis.window
  const events = []
  globalThis.window = { dispatchEvent: event => events.push(event) }
  return Promise.resolve()
    .then(() => fn(events))
    .finally(() => {
      if (originalWindow === undefined) {
        delete globalThis.window
      } else {
        globalThis.window = originalWindow
      }
    })
}

function jsonResponse(body, status = 200, headers = {}) {
  const text = body === undefined ? '' : JSON.stringify(body)
  return new Response(text, {
    status,
    headers: { 'Content-Type': 'application/json', ...headers },
  })
}

test('parseSseChunk parses event and json data accurately', () => {
  const { events, remainder } = parseSseChunk(
    'event: tool_start\ndata: {"toolName":"dict.search"}\n\nevent: content_delta\ndata: {"delta":"你'
  )
  assert.equal(events.length, 1)
  assert.equal(events[0].event, 'tool_start')
  assert.deepEqual(events[0].data, { toolName: 'dict.search' })
  assert.ok(remainder.startsWith('event: content_delta'))
})

test('parseSseChunk handles CRLF, multiline data, comments, non-JSON, and default event', () => {
  const input = [
    ': ping heartbeat',
    '',
    'event: content_delta',
    'data: line 1',
    'data: line 2',
    '',
    'data: {"ok":true}',
    '',
    'event: notice',
    'data: plain text payload',
    '',
    ': only comment line',
    'event: partial',
    'data: {"cut":',
  ].join('\r\n')

  const { events, remainder } = parseSseChunk(input)
  assert.equal(events.length, 3)
  assert.deepEqual(events[0], { event: 'content_delta', data: 'line 1\nline 2' })
  assert.deepEqual(events[1], { event: 'message', data: { ok: true } })
  assert.deepEqual(events[2], { event: 'notice', data: 'plain text payload' })
  assert.equal(remainder, ': only comment line\nevent: partial\ndata: {"cut":')
})

test('parseSseChunk keeps split CRLF delimiter in remainder across chunks', () => {
  const first = parseSseChunk('event: done\r\ndata: {"ok":true}\r\n\r')
  assert.equal(first.events.length, 0)
  const second = parseSseChunk(`${first.remainder}\n`)
  assert.equal(second.events.length, 1)
  assert.deepEqual(second.events[0], { event: 'done', data: { ok: true } })
  assert.equal(second.remainder, '')
})

test('parseSseChunk returns empty result for empty or nullish input', () => {
  assert.deepEqual(parseSseChunk(''), { events: [], remainder: '' })
  assert.deepEqual(parseSseChunk(null), { events: [], remainder: '' })
  assert.deepEqual(parseSseChunk(undefined), { events: [], remainder: '' })
})

test('streamSse sends CSRF header, decodes split UTF-8 chunks, and dispatches handlers', async () => {
  const requests = []
  const byHandler = []
  const byOnEvent = []

  // Split a multi-byte UTF-8 character across two chunks
  const fullBytes = new TextEncoder().encode(
    'event: content_delta\ndata: {"delta":"你好"}\n\nevent: run_completed\ndata: {"runId":7}'
  )
  const splitPoint = fullBytes.indexOf(0xe4) + 1
  const chunk1 = fullBytes.slice(0, splitPoint)
  const chunk2 = fullBytes.slice(splitPoint)
  const stream = new ReadableStream({
    start(controller) {
      controller.enqueue(chunk1)
      controller.enqueue(chunk2)
      controller.close()
    },
  })

  await withMockedFetch(async (url, options) => {
    requests.push([url, options])
    if (url === '/api/csrf') {
      return jsonResponse({ headerName: 'X-CSRF-TOKEN', token: 'csrf-123' })
    }
    return new Response(stream, {
      status: 200,
      headers: { 'Content-Type': 'text/event-stream' },
    })
  }, async () => {
    await streamSse(
      '/api/agent/sessions/9/chat/stream',
      { message: 'hi' },
      {
        content_delta: data => byHandler.push(['content_delta', data]),
        run_completed: data => byHandler.push(['run_completed', data]),
        onEvent: (event, data) => byOnEvent.push([event, data]),
      }
    )
  })

  assert.equal(requests.length, 2)
  assert.equal(requests[1][0], '/api/agent/sessions/9/chat/stream')
  assert.equal(requests[1][1].method, 'POST')
  assert.equal(requests[1][1].headers['X-CSRF-TOKEN'], 'csrf-123')
  assert.equal(requests[1][1].headers.Accept, 'text/event-stream')
  assert.equal(requests[1][1].headers['Content-Type'], 'application/json')
  assert.deepEqual(byHandler, [
    ['content_delta', { delta: '你好' }],
    ['run_completed', { runId: 7 }],
  ])
  assert.deepEqual(byOnEvent, byHandler)
})

test('streamSse triggers sessionExpired on 401 and throws Error with status on non-2xx', async () => {
  await withMockedWindow(async events => {
    await withMockedFetch(async url => {
      if (url === '/api/csrf') {
        return jsonResponse({ headerName: 'X-CSRF-TOKEN', token: 't1' })
      }
      return jsonResponse({ error: '未登录' }, 401)
    }, async () => {
      await assert.rejects(
        () => streamSse('/api/agent/sessions/1/chat/stream', { message: 'x' }, {}),
        err => {
          assert.equal(err.status, 401)
          assert.equal(err.message, '未登录')
          return true
        }
      )
    })
    assert.equal(events.length, 1)
    assert.equal(events[0].type, 'governance:session-expired')
  })

  await withMockedFetch(async url => {
    if (url === '/api/csrf') {
      return jsonResponse({ headerName: 'X-CSRF-TOKEN', token: 't2' })
    }
    return jsonResponse({ error: '当前会话已有正在运行的任务' }, 409)
  }, async () => {
    await assert.rejects(
      () => streamSse('/api/agent/sessions/1/chat/stream', { message: 'x' }, {}),
      err => {
        assert.equal(err.status, 409)
        assert.equal(err.message, '当前会话已有正在运行的任务')
        return true
      }
    )
  })
})

test('streamSse forwards AbortSignal to fetch', async () => {
  const controller = new AbortController()
  let capturedSignal = null

  await withMockedFetch(async (url, options) => {
    if (url === '/api/csrf') {
      return jsonResponse({ headerName: 'X-CSRF-TOKEN', token: 't3' })
    }
    capturedSignal = options.signal
    return new Response(createSseStream([]), {
      status: 200,
      headers: { 'Content-Type': 'text/event-stream' },
    })
  }, async () => {
    await streamSse('/api/agent/sessions/2/chat/stream', { message: 'test' }, {}, controller.signal)
  })

  assert.equal(capturedSignal, controller.signal)
})

test('streamSse rejects non-SSE Content-Type and cancels response body', async () => {
  let cancelled = false
  const fakeResponse = {
    ok: true,
    status: 200,
    headers: { get: name => (name.toLowerCase() === 'content-type' ? 'text/html; charset=utf-8' : null) },
    body: {
      cancel: async () => {
        cancelled = true
      },
      getReader: () => {
        throw new Error('should not read non-SSE body')
      },
    },
  }

  await withMockedFetch(async url => {
    if (url === '/api/csrf') {
      return jsonResponse({ headerName: 'X-CSRF-TOKEN', token: 't-html' })
    }
    return fakeResponse
  }, async () => {
    await assert.rejects(
      () => streamSse('/api/agent/sessions/1/chat/stream', { message: 'x' }, {}),
      err => err.message.includes('Content-Type')
    )
  })

  assert.equal(cancelled, true)
})

test('streamSse cancels reader when handler throws or stream aborts', async () => {
  let cancelCount = 0
  let releaseCount = 0

  const makeStreamResponse = chunks => {
    let idx = 0
    return {
      ok: true,
      status: 200,
      headers: { get: name => (name.toLowerCase() === 'content-type' ? 'text/event-stream' : null) },
      body: {
        getReader: () => ({
          read: async () => {
            if (idx < chunks.length) {
              const value = new TextEncoder().encode(chunks[idx])
              idx += 1
              return { value, done: false }
            }
            return { value: undefined, done: true }
          },
          cancel: async () => {
            cancelCount += 1
          },
          releaseLock: () => {
            releaseCount += 1
          },
        }),
      },
    }
  }

  await withMockedFetch(async url => {
    if (url === '/api/csrf') {
      return jsonResponse({ headerName: 'X-CSRF-TOKEN', token: 't-cancel' })
    }
    return makeStreamResponse(['event: content_delta\ndata: {"delta":"a"}\n\n'])
  }, async () => {
    await assert.rejects(
      () => streamSse('/api/agent/sessions/1/chat/stream', { message: 'x' }, {
        content_delta: () => {
          throw new Error('handler failure')
        },
      }),
      /handler failure/
    )
  })

  assert.equal(cancelCount, 1)
  assert.equal(releaseCount, 1)

  const abortError = new DOMException('Aborted', 'AbortError')
  await withMockedFetch(async url => {
    if (url === '/api/csrf') {
      return jsonResponse({ headerName: 'X-CSRF-TOKEN', token: 't-abort' })
    }
    return {
      ok: true,
      status: 200,
      headers: { get: name => (name.toLowerCase() === 'content-type' ? 'text/event-stream' : null) },
      body: {
        getReader: () => ({
          read: async () => {
            throw abortError
          },
          cancel: async () => {
            cancelCount += 1
          },
          releaseLock: () => {
            releaseCount += 1
          },
        }),
      },
    }
  }, async () => {
    await assert.rejects(
      () => streamSse('/api/agent/sessions/1/chat/stream', { message: 'x' }, {}),
      err => err.name === 'AbortError'
    )
  })

  assert.equal(cancelCount, 2)
  assert.equal(releaseCount, 2)
})

test('streamSse prevents onEvent double trigger and ignores prototype keys', async () => {
  const onEventCalls = []
  const sseBody = [
    'event: onEvent',
    'data: {"ok":1}',
    '',
    'event: constructor',
    'data: {"ok":2}',
    '',
    'event: toString',
    'data: {"ok":3}',
    '',
  ].join('\n')

  await withMockedFetch(async url => {
    if (url === '/api/csrf') {
      return jsonResponse({ headerName: 'X-CSRF-TOKEN', token: 't-proto' })
    }
    return new Response(createSseStream([sseBody]), {
      status: 200,
      headers: { 'Content-Type': 'text/event-stream' },
    })
  }, async () => {
    await streamSse('/api/agent/sessions/1/chat/stream', { message: 'x' }, {
      onEvent: (event, data) => onEventCalls.push([event, data]),
    })
  })

  assert.deepEqual(onEventCalls, [
    ['onEvent', { ok: 1 }],
    ['constructor', { ok: 2 }],
    ['toString', { ok: 3 }],
  ])
})

test('parseSseChunk preserves extra leading spaces on event and data lines', () => {
  const { events } = parseSseChunk('event:  custom\ndata:  two\n\nevent: trimmed\ndata: one\n\n')
  assert.deepEqual(events, [
    { event: ' custom', data: ' two' },
    { event: 'trimmed', data: 'one' },
  ])
})

test('streamSse strips leading BOM and drops truncated JSON at EOF', async () => {
  const received = []
  const payload = '\uFEFFevent: ok\r\ndata: {"v":1}\r\n\r\nevent: content_delta\ndata: {"delta":"半截'

  await withMockedFetch(async url => {
    if (url === '/api/csrf') {
      return jsonResponse({ headerName: 'X-CSRF-TOKEN', token: 't-eof' })
    }
    return new Response(createSseStream([payload]), {
      status: 200,
      headers: { 'Content-Type': 'text/event-stream' },
    })
  }, async () => {
    await streamSse('/api/agent/sessions/1/chat/stream', { message: 'x' }, {
      onEvent: (event, data) => received.push([event, data]),
    })
  })

  assert.deepEqual(received, [['ok', { v: 1 }]])
})

test('GET 401 triggers sessionExpired', async () => {
  await withMockedWindow(async events => {
    await withMockedFetch(async () => jsonResponse({ error: '登录已过期' }, 401), async () => {
      await assert.rejects(
        () => listTools(),
        err => err.status === 401 && err.message === '登录已过期'
      )
    })
    assert.equal(events.length, 1)
    assert.equal(events[0].type, 'governance:session-expired')
  })
})

test('agent-api REST and SSE wrappers call exact backend routes', async () => {
  const calls = []

  await withMockedFetch(async (url, options) => {
    calls.push([options?.method || 'GET', url, options])
    if (url === '/api/csrf') {
      return jsonResponse({ headerName: 'X-CSRF-TOKEN', token: 'tok' })
    }
    if (url.endsWith('/chat/stream') || url.endsWith('/decision')) {
      return new Response(createSseStream(['event: run_completed\ndata: {"ok":true}\n\n']), {
        status: 200,
        headers: { 'Content-Type': 'text/event-stream' },
      })
    }
    if (options?.method === 'DELETE') {
      return new Response(null, { status: 204 })
    }
    return jsonResponse({ ok: true })
  }, async () => {
    await listTools()
    await listSessions({ keyword: '工厂', page: 2, size: 10 })
    await createSession({ title: '新会话', modelId: 3, context: { page: 'home' } })
    await updateSession(5, { title: '改名', pinned: true })
    assert.equal(await deleteSession(5), null)
    await listMessages(5, { beforeId: 99, limit: 20 })
    await cancelRun(42)

    const blob = new Blob(['a,b\n1,2'], { type: 'text/csv' })
    await uploadAttachment(new File([blob], 'demo.csv', { type: 'text/csv' }), 5)

    await streamChat(5, { message: 'hello' }, {})
    await streamDecision(12, 'APPROVE', {})
  })

  const nonCsrf = calls.filter(([, url]) => url !== '/api/csrf')
  assert.deepEqual(
    nonCsrf.map(([method, url]) => [method, url]),
    [
      ['GET', '/api/agent/tools'],
      ['GET', '/api/agent/sessions?keyword=%E5%B7%A5%E5%8E%82&page=2&size=10'],
      ['POST', '/api/agent/sessions'],
      ['PATCH', '/api/agent/sessions/5'],
      ['DELETE', '/api/agent/sessions/5'],
      ['GET', '/api/agent/sessions/5/messages?beforeId=99&limit=20'],
      ['POST', '/api/agent/runs/42/cancel'],
      ['POST', '/api/agent/attachments'],
      ['POST', '/api/agent/sessions/5/chat/stream'],
      ['POST', '/api/agent/pending-actions/12/decision'],
    ]
  )

  const uploadCall = nonCsrf.find(([, url]) => url === '/api/agent/attachments')
  assert.ok(uploadCall[2].body instanceof FormData)
  assert.equal(uploadCall[2].body.get('sessionId'), '5')
  assert.equal(uploadCall[2].body.get('file')?.name, 'demo.csv')
  assert.equal(uploadCall[2].headers['Content-Type'], undefined)

  const decisionCall = nonCsrf.find(([, url]) => url === '/api/agent/pending-actions/12/decision')
  assert.deepEqual(JSON.parse(decisionCall[2].body), { decision: 'APPROVE' })
})

test('agent-bridge reports page context and dispatches ui actions', () => {
  reportPageContext({ page: 'bi-screens', screenId: 4, label: '智慧工厂监测中心' })
  assert.equal(getPageContext().screenId, 4)
  const received = []
  const off = onUiAction(action => received.push(action))
  emitUiAction({ type: 'refresh', target: 'bi-screen', id: 4 })
  off()
  emitUiAction({ type: 'refresh', target: 'bi-screen', id: 5 })
  assert.equal(received.length, 1)
  assert.equal(received[0].id, 4)
})

test('agent-bridge protects context immutability, clears safely, and isolates listener errors', () => {
  const ctxRef = usePageContext()
  const source = { page: 'datasources', id: 1 }
  reportPageContext(source)
  source.id = 999
  assert.equal(getPageContext().id, 1)
  assert.equal(ctxRef.value.id, 1)

  const snapshot = getPageContext()
  snapshot.id = 888
  assert.equal(getPageContext().id, 1)

  clearPageContext()
  assert.equal(getPageContext(), null)
  assert.equal(ctxRef.value, null)

  reportPageContext(null)
  assert.equal(getPageContext(), null)
  reportPageContext(['not-an-object'])
  assert.equal(getPageContext(), null)

  const seen = []
  const off1 = onUiAction(() => {
    throw new Error('listener boom')
  })
  const off2 = onUiAction(action => seen.push(action))
  const offNoop = onUiAction('not-a-fn')

  emitUiAction(null)
  emitUiAction('bad')
  emitUiAction(['bad'])
  emitUiAction({ type: 'navigate', target: 'dict' })

  off1()
  off2()
  offNoop()

  assert.equal(seen.length, 1)
  assert.deepEqual(seen[0], { type: 'navigate', target: 'dict' })
})

test('agent-bridge deep clones nested objects/proxies, guards clearPageContext, and auto-disposes in scope', () => {
  const source = reactive({ page: 'bi-screens', meta: { filters: ['a', 'b'] } })
  reportPageContext(source)
  source.meta.filters.push('c')
  assert.deepEqual(getPageContext().meta.filters, ['a', 'b'])

  const snap = getPageContext()
  snap.meta.filters.push('d')
  assert.deepEqual(getPageContext().meta.filters, ['a', 'b'])

  clearPageContext('other-page')
  assert.equal(getPageContext().page, 'bi-screens')
  clearPageContext('bi-screens')
  assert.equal(getPageContext(), null)

  // usePageContext returns the cached readonly ref
  assert.equal(usePageContext(), usePageContext())

  // Each listener receives an independent deep copy
  const secondReceived = []
  const off1 = onUiAction(action => {
    action.meta.tags.push('mutated')
  })
  const off2 = onUiAction(action => {
    secondReceived.push(action)
  })
  emitUiAction(reactive({ type: 'refresh', meta: { tags: ['orig'] } }))
  off1()
  off2()
  assert.deepEqual(secondReceived[0].meta.tags, ['orig'])

  // Auto-unsubscribe inside Vue effectScope
  const scoped = []
  const scope = effectScope()
  scope.run(() => {
    onUiAction(action => scoped.push(action))
  })
  emitUiAction({ type: 'ping', step: 1 })
  scope.stop()
  emitUiAction({ type: 'ping', step: 2 })
  assert.deepEqual(scoped, [{ type: 'ping', step: 1 }])
})
