import { authState, nextRealtimeEpoch } from '@/store/auth'
import {
  REALTIME_STATE,
  CONNECT_ACTION,
  resolveConnectAction,
  reconnectDelay,
  nextState,
  RESET_ATTEMPT
} from './realtimePolicy'

/**
 * 实时消息客户端（单例）。
 *
 * 设计：连接同源 /ws?token=<JWT>，与后端 GatewayNode 的 wg 二进制协议对齐：
 * <ul>
 *   <li>数据帧（魔数 0x57）：magic | version | type | flags | varint(payLen) | zigzag(seq)
 *       | varint(msgIdLen) msgId | varint(keyLen) key | zigzag(ts) | [traceId] | payload；</li>
 *   <li>控制帧（魔数 0x41）：magic | version | type | flags | [zigzag(seq)]。</li>
 * </ul>
 * 业务负载为 RealtimeMessage JSON（{ type, payload, ts }），解码后按原契约转发订阅者；
 * 心跳为二进制 PING 帧（30s），收到 PONG 即视为链路存活；
 * 断线 / token 暂缺 / 构造失败统一走指数退避重连（1s→30s，见 realtimePolicy.js）。
 *
 * 业务侧只需在布局初始化时 initRealtime() + onRealtime(handler) 订阅即可。
 * 未读角标等权威值一律以后端接口为准。
 */

// ---- wg 二进制协议（与 scaffold-common FrameCodec / ControlCodec 线格式一致） ----

const FRAME_MAGIC = 0x57 // 'W' 数据帧
const CONTROL_MAGIC = 0x41 // 'A' 控制帧
const VERSION = 0x01
const FLAG_HAS_TRACE_ID = 0x01
const MAX_PAYLOAD = 1 << 20

const TYPE = { DATA: 0x01, ACK: 0x02, PING: 0x03, PONG: 0x04, CLOSE: 0x05, RESUME: 0x06 }

const textDecoder = new TextDecoder('utf-8')

/** 读无符号 varint（LEB128，小端 7-bit/组）；返回 [值, 下一偏移]。 */
function readVarint(view, pos) {
  let result = 0
  let shift = 0
  let bytes = 0
  for (;;) {
    if (pos >= view.byteLength || bytes >= 10) throw new Error('varint 越界')
    const b = view.getUint8(pos++)
    bytes++
    result += (b & 0x7f) * Math.pow(2, shift)
    if ((b & 0x80) === 0) break
    shift += 7
  }
  return [result, pos]
}

/** 读 zigzag64（协议内时序/序号均小于 2^53，Number 精确表示）。 */
function readZigZag(view, pos) {
  const [raw, next] = readVarint(view, pos)
  return [raw % 2 === 1 ? -(raw + 1) / 2 : raw / 2, next]
}

function writeVarint(buf, pos, value) {
  while (value > 0x7f) {
    buf[pos++] = (value & 0x7f) | 0x80
    value = Math.floor(value / 128)
  }
  buf[pos++] = value
  return pos
}

function writeZigZag(buf, pos, value) {
  const raw = value >= 0 ? value * 2 : -value * 2 - 1
  return writeVarint(buf, pos, raw)
}

/** 编码一帧数据信封（seq=0 表示上行未分配，由网关补齐）。 */
function encodeEnvelope(type, payloadBytes, msgId, key) {
  const enc = new TextEncoder()
  const msgIdBytes = enc.encode(msgId)
  const keyBytes = enc.encode(key)
  const payload = payloadBytes || new Uint8Array(0)
  const size = 4 // 头四字节
    + writeVarintSize(payload.length) // payLen
    + writeZigZagSize(0) // seq
    + writeVarintSize(msgIdBytes.length) + msgIdBytes.length
    + writeVarintSize(keyBytes.length) + keyBytes.length
    + writeZigZagSize(Date.now()) // ts
    + payload.length
  const buf = new Uint8Array(size)
  let pos = 0
  buf[pos++] = FRAME_MAGIC
  buf[pos++] = VERSION
  buf[pos++] = type
  buf[pos++] = 0
  pos = writeVarint(buf, pos, payload.length)
  pos = writeZigZag(buf, pos, 0)
  pos = writeVarint(buf, pos, msgIdBytes.length)
  buf.set(msgIdBytes, pos)
  pos += msgIdBytes.length
  pos = writeVarint(buf, pos, keyBytes.length)
  buf.set(keyBytes, pos)
  pos += keyBytes.length
  pos = writeZigZag(buf, pos, Date.now())
  buf.set(payload, pos)
  return buf
}

function writeVarintSize(value) {
  let n = 1
  while (value > 0x7f) {
    value = Math.floor(value / 128)
    n++
  }
  return n
}

function writeZigZagSize(value) {
  return writeVarintSize(value >= 0 ? value * 2 : -value * 2 - 1)
}

/** 构造二进制 PING 帧（数据信封形态，msgId/key 非空以满足 Envelope 校验）。 */
function encodePing() {
  return encodeEnvelope(TYPE.PING, new Uint8Array(0), 'ping-' + Date.now(), 'hb')
}

/** 构造控制帧（0x41）：PONG / ACK（ACK 携带 zigzag seq）。 */
function encodeControl(type, seq) {
  const parts = [CONTROL_MAGIC, VERSION, type, type === TYPE.ACK ? 0x01 : 0]
  if (type === TYPE.ACK) {
    // zigzag(seq) 按实际宽度追加（固定 9 字节会残留未消费尾字节，Java expectEnd 拒绝）
    const raw = seq >= 0 ? seq * 2 : -seq * 2 - 1
    const tail = []
    let v = raw
    while (v > 0x7f) {
      tail.push((v & 0x7f) | 0x80)
      v = Math.floor(v / 128)
    }
    tail.push(v)
    return new Uint8Array([...parts, ...tail])
  }
  return new Uint8Array(parts)
}

/**
 * 解码一帧（数据帧或控制帧）。
 * @returns {{kind:'data'|'control', type:number, seq:number, msgId:string, key:string, ts:number, payload:Uint8Array}|null}
 */
function decodeFrame(arrayBuffer) {
  const view = new DataView(arrayBuffer)
  if (view.byteLength < 4) return null
  const magic = view.getUint8(0)
  let pos = 2
  if (magic === CONTROL_MAGIC) {
    const type = view.getUint8(2)
    const flags = view.getUint8(3)
    let seq = 0
    pos = 4
    if ((flags & 0x01) !== 0) {
      const decoded = readZigZag(view, pos)
      seq = decoded[0]
      pos = decoded[1]
    }
    if (pos !== view.byteLength) return null // 控制帧无尾字节
    return { kind: 'control', type, seq, msgId: '', key: '', ts: 0, payload: new Uint8Array(0) }
  }
  if (magic !== FRAME_MAGIC) return null
  const type = view.getUint8(2)
  const flags = view.getUint8(3)
  pos = 4
  const [payLen, p1] = readVarint(view, pos)
  if (payLen < 0 || payLen > MAX_PAYLOAD) return null
  const [seq, p2] = readZigZag(view, p1)
  const [msgIdLen, p3] = readVarint(view, p2)
  const msgId = textDecoder.decode(new Uint8Array(arrayBuffer, p3, msgIdLen))
  const [keyLen, p4] = readVarint(view, p3 + msgIdLen)
  const key = textDecoder.decode(new Uint8Array(arrayBuffer, p4, keyLen))
  const [ts, p5] = readZigZag(view, p4 + keyLen)
  let traceId = ''
  if ((flags & FLAG_HAS_TRACE_ID) !== 0) {
    const [traceLen, p6] = readVarint(view, p5)
    traceId = textDecoder.decode(new Uint8Array(arrayBuffer, p6, traceLen))
    pos = p6 + traceLen
  } else {
    pos = p5
  }
  const payload = new Uint8Array(arrayBuffer, pos, payLen)
  if (pos + payLen !== view.byteLength) return null // 帧尾必须对齐
  return { kind: 'data', type, seq, msgId, key, ts, traceId, payload }
}

// ---- 连接管理（单例） ----

const listeners = new Set()
const stateListeners = new Set()
let started = false
let realtimeEpoch = 0
let ws = null
let heartbeatTimer = null
let reconnectTimer = null
let retryAttempt = 0
let state = REALTIME_STATE.IDLE

function dispatch(msg) {
  listeners.forEach((cb) => {
    try {
      cb(msg)
    } catch (e) {
      // 单个订阅者异常不应影响其余订阅者
    }
  })
}

/** 发布状态快照；状态未变时不重复通知。 */
function setState(next) {
  if (state === next) return
  state = next
  const snapshot = getRealtimeState()
  stateListeners.forEach((cb) => {
    try {
      cb(snapshot)
    } catch (e) {
      // 单个订阅者异常不应影响其余订阅者
    }
  })
}

/**
 * 当前连接状态快照（只读，供铃铛/顶栏展示连接质量与诊断）。
 * @returns {{state:string, started:boolean, connected:boolean, retryAttempt:number}}
 */
export function getRealtimeState() {
  return {
    state,
    started,
    connected: state === REALTIME_STATE.OPEN,
    retryAttempt
  }
}

/** 订阅连接状态变化；立即回调一次当前状态，返回取消订阅函数。 */
export function onRealtimeState(cb) {
  if (typeof cb !== 'function') return () => {}
  stateListeners.add(cb)
  try {
    cb(getRealtimeState())
  } catch (e) {
    // ignore
  }
  return () => stateListeners.delete(cb)
}

function wsBase() {
  const proto = window.location.protocol === 'https:' ? 'wss:' : 'ws:'
  return `${proto}//${window.location.host}/ws`
}

/** 收帧处理：控制帧（pong/ack 忽略，ping 回应）与数据帧（业务 JSON 分发）。 */
function onFrame(arrayBuffer) {
  let frame = null
  try {
    frame = decodeFrame(arrayBuffer)
  } catch (e) {
    return // 坏帧静默丢弃：协议由服务端 4003 断链兜底
  }
  if (!frame) return
  if (frame.kind === 'control') {
    if (frame.type === TYPE.PING) {
      // 服务端探测：回控制帧 PONG（与 ControlCodec 形态一致）
      if (ws && ws.readyState === WebSocket.OPEN) ws.send(encodeControl(TYPE.PONG))
    }
    // PONG / ACK / CLOSE：无需业务动作（CLOSE 由 onclose 走重连）
    return
  }
  if (frame.type !== TYPE.DATA) return
  try {
    const msg = JSON.parse(textDecoder.decode(frame.payload))
    dispatch(msg)
  } catch (e) {
    // 非 JSON 负载（协议演进期的兼容帧）静默忽略
  }
}

/**
 * 统一调度一次重连（指数退避 1s→30s）。
 * 铁律：只要 started=true 且当前没有活跃 socket，就必须存在一个待触发的 reconnectTimer；
 * token 暂缺 / 构造失败 / 断线三条路径全部收敛到这里，杜绝「永久停摆」。
 */
function scheduleReconnect() {
  if (!started) return
  if (reconnectTimer) return // 已有待触发的重连，不叠加定时器
  const delay = reconnectDelay(retryAttempt)
  retryAttempt += 1
  setState(nextState('close'))
  reconnectTimer = setTimeout(() => {
    reconnectTimer = null
    connectReal()
  }, delay)
}

function connectReal() {
  const action = resolveConnectAction({
    started,
    token: authState.token,
    // CONNECTING(0) / OPEN(1) 视为活跃连接，避免重复建连
    hasActiveSocket: Boolean(ws && (ws.readyState === WebSocket.CONNECTING || ws.readyState === WebSocket.OPEN))
  })
  if (action === CONNECT_ACTION.STOP || action === CONNECT_ACTION.SKIP) return
  if (action === CONNECT_ACTION.WAIT_TOKEN) {
    // 关键修复（E2E F-10）：token 尚未写入 authState（布局挂载早于登录态恢复）时，
    // 旧实现直接 return，而 initRealtime() 已置 started=true，从此再无任何定时器，
    // 实时通道永久停摆。此处改为安排退避重试，token 就绪后自动恢复连接。
    scheduleReconnect()
    return
  }
  // 重连前先清掉上一轮遗留的定时器，否则每次重连都会叠加一个心跳定时器
  if (heartbeatTimer) {
    clearInterval(heartbeatTimer)
    heartbeatTimer = null
  }
  if (reconnectTimer) {
    clearTimeout(reconnectTimer)
    reconnectTimer = null
  }
  const url = `${wsBase()}?token=${encodeURIComponent(authState.token)}`
  let socket
  try {
    socket = new WebSocket(url)
  } catch (e) {
    // 构造失败（非法 URL / 环境无 WebSocket）：同样必须安排重试，不得静默放弃。
    ws = null
    setState(nextState('connect-error'))
    scheduleReconnect()
    return
  }
  ws = socket
  setState(nextState('start'))
  socket.binaryType = 'arraybuffer'
  // 所有回调绑定到本次连接实例并校验 ws === socket：
  // 会话切换/重连后，旧连接的迟到 open/message/close 不得清空或操作新 socket
  socket.onopen = () => {
    if (ws !== socket) return
    retryAttempt = RESET_ATTEMPT // 连接成功，退避计数复位
    setState(nextState('open'))
    if (heartbeatTimer) clearInterval(heartbeatTimer)
    heartbeatTimer = setInterval(() => {
      if (ws === socket && socket.readyState === WebSocket.OPEN) {
        socket.send(encodePing())
      }
    }, 30000)
  }
  socket.onmessage = (ev) => {
    if (ws !== socket) return
    const raw = ev.data
    if (typeof raw === 'string') {
      // 兼容旧服务端文本语义：'pong' 为心跳回应，其余按 JSON 业务消息处理
      if (raw === 'pong' || raw === '"pong"') return
      try {
        const msg = JSON.parse(raw)
        if (msg && msg.type === 'PONG') return
        dispatch(msg)
      } catch (e) {
        // 忽略其他非 JSON 帧
      }
      return
    }
    if (raw instanceof ArrayBuffer) {
      onFrame(raw)
    }
    // Blob（binaryType 未生效的极端情况）忽略
  }
  socket.onclose = () => {
    if (ws !== socket) return
    ws = null
    if (heartbeatTimer) {
      clearInterval(heartbeatTimer)
      heartbeatTimer = null
    }
    scheduleReconnect() // 断线按退避重连（内部判断 started）
  }
  socket.onerror = () => {
    if (ws !== socket) return
    try {
      socket.close() // 交给 onclose 统一走重连
    } catch (e) {
      // ignore
    }
  }
}

export function initRealtime() {
  if (started) return
  realtimeEpoch = nextRealtimeEpoch()
  started = true
  retryAttempt = RESET_ATTEMPT
  connectReal()
}

/** 仅当会话代次未被更新会话取代时才复位，避免迟到的动态 import 关闭新会话 WebSocket。 */
export function closeIfEpoch(epoch) {
  if (epoch < realtimeEpoch) return
  realtimeEpoch = Math.max(realtimeEpoch, epoch)
  closeRealtime()
}

export function onRealtime(cb) {
  listeners.add(cb)
  return () => listeners.delete(cb)
}

export function closeRealtime() {
  realtimeEpoch = nextRealtimeEpoch()
  started = false
  if (ws) {
    // 主动关闭时移除了 onclose 之外的处理：摘掉回调，避免触发一次无意义的重连
    ws.onclose = null
    try {
      ws.close()
    } catch (e) {
      // ignore
    }
    ws = null
  }
  if (heartbeatTimer) {
    clearInterval(heartbeatTimer)
    heartbeatTimer = null
  }
  if (reconnectTimer) {
    clearTimeout(reconnectTimer)
    reconnectTimer = null
  }
  retryAttempt = RESET_ATTEMPT
  setState(nextState('stop'))
  listeners.clear()
  stateListeners.clear()
}

// ---- 实时推送管理（M29）：运维侧只读查询 + 手动推送 REST 入口 ----
// 后端 RealtimeController（/api/realtime）契约：
//   GET  /sessions        -> List<RealtimeSessionView(userId, sessionCount)>
//   GET  /online-count    -> Integer
//   POST /push/broadcast  -> RealtimePushResultView(delivered)  { type, payload }
//   POST /push/user       -> RealtimePushResultView(delivered)  { userIds, type, payload }
// 权限：read 端点需 system:realtime:read；push 端点需 system:realtime:push。

import { request } from './http'

/**
 * GET /api/realtime/sessions -> List<RealtimeSessionView>
 * 在线会话列表：userId 与其当前活跃 WebSocket 会话数（同一用户多端登录累加）。
 */
export const listRealtimeSessions = () =>
  request({ method: 'GET', url: '/api/realtime/sessions' })

/**
 * GET /api/realtime/online-count -> Integer
 * 在线会话总数（所有在线用户的活跃连接数之和）。
 */
export const realtimeOnlineCount = () =>
  request({ method: 'GET', url: '/api/realtime/online-count' })

/**
 * POST /api/realtime/push/broadcast -> RealtimePushResultView
 * 向所有在线会话广播实时消息。type 必填（UNREAD_MESSAGE / TODO_REMINDER / NOTIFICATION / PONG），
 * payload 透传业务负载（字符串或 JSON 均可）。
 *
 * M30 模板化：可选 templateCode + variables 复用通知模板中心（WEBSOCKET 渠道）渲染实时通知负载；
 * 指定后 type 由服务端按 NOTIFICATION 处理、payload 被忽略；二者为空时走原始 type/payload 路径。
 * @param {string} type 推送类型
 * @param {*} payload 业务负载（模板模式传 null）
 * @param {string|null} templateCode 模板编码（可选）
 * @param {Object|null} variables 变量名 → 取值（可选）
 */
export const realtimeBroadcast = (type, payload, templateCode = null, variables = null) =>
  request({ method: 'POST', url: '/api/realtime/push/broadcast', data: { type, payload, templateCode, variables } })

/**
 * POST /api/realtime/push/user -> RealtimePushResultView
 * 向指定用户集合定向推送实时消息。userIds 必填且非空。
 * @param {Array<number>} userIds 目标用户 ID 列表
 * @param {string} type 推送类型
 * @param {*} payload 业务负载（模板模式传 null）
 * @param {string|null} templateCode 模板编码（可选）
 * @param {Object|null} variables 变量名 → 取值（可选）
 */
export const realtimePushToUser = (userIds, type, payload, templateCode = null, variables = null) =>
  request({
    method: 'POST',
    url: '/api/realtime/push/user',
    data: { userIds, type, payload, templateCode, variables }
  })
