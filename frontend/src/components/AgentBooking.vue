<template>
  <section class="booking">
    <div class="thread" ref="thread" aria-live="polite">
      <p>可以查号、挂号、处理预约和候补，或查看医院通知。</p>
      <button v-if="historyBefore && !historyError" type="button" :disabled="loadingHistory"
        @click="loadHistory(historyBefore)">加载更早的对话</button>
      <p v-if="loadingHistory" role="status">正在加载对话记录…</p>
      <p v-if="historyError" role="status">
        对话记录加载失败。
        <button type="button" :disabled="busy" @click="loadHistory(historyBefore)">重试</button>
      </p>
      <article v-for="turn in turns" :key="turn.key">
        <time v-if="turn.createdAt" :datetime="turn.createdAt">{{ formatHistoryTime(turn.createdAt) }}</time>
        <p class="question">{{ turn.question }}</p>
        <p><ReplyText :content="turn.reply" /></p>
        <small v-if="turn.historyUnavailable" role="status">这轮问答的保存结果待确认。</small>
        <RouterLink v-for="page in turn.pages" :key="page.label" class="patient-link" :to="page.to">
          {{ page.label }}
        </RouterLink>
        <section v-for="group in turn.doctorGroups || []" :key="group.key" class="doctor-group">
          <h3>{{ group.title }}</h3>
          <ul aria-label="医生列表">
            <li v-for="doctor in group.doctors" :key="doctor.doctorId" class="doctor-card">
              <div class="doctor-card-main">
                <details>
                  <summary><strong>{{ doctor.doctorName }}</strong> {{ doctor.title }} · {{ doctor.deptName }}</summary>
                  <p>{{ doctor.bio || '暂无公开简介。' }}</p>
                </details>
                <RouterLink class="doctor-book" :aria-label="'预约' + doctor.doctorName + '医生'"
                  :to="{ name: 'doctorSchedule', query: { from: 'consultation', doctorId: doctor.doctorId, doctorName: doctor.doctorName,
                    doctorTitle: doctor.title, deptId: doctor.deptId, deptName: doctor.deptName,
                    startDate: doctor.availabilityStart, endDate: doctor.availabilityEnd } }">预约</RouterLink>
              </div>
              <div v-if="doctor.availableSchedules?.length" class="doctor-slots">
                <strong>可预约</strong>
                <span v-for="schedule in doctor.availableSchedules" :key="schedule.scheduleId">
                  {{ schedule.workDate }} {{ schedule.timeSlotName }} · 余 {{ schedule.availableSlots }} 号
                </span>
              </div>
              <div v-if="doctor.fullyBookedSchedules?.length" class="doctor-slots">
                <strong>已约满</strong>
                <div v-for="schedule in doctor.fullyBookedSchedules" :key="schedule.scheduleId" class="waitlist-slot">
                  <span>{{ schedule.workDate }} {{ schedule.timeSlotName }}</span>
                  <button v-if="schedule.canWaitlist && schedule.actionTokens?.join_waitlist"
                    :disabled="busy || actionStatus.has(actionKey(schedule))"
                    @click="openAction(schedule, 'join_waitlist', schedule.actionTokens.join_waitlist)">
                    候补（余 {{ schedule.remainingWaitlistSlots }} 位）
                  </button>
                  <small v-else-if="actionStatus.has(actionKey(schedule))" class="action-status" role="status">
                    {{ actionStatus.get(actionKey(schedule))?.message }}
                  </small>
                  <small v-else-if="schedule.notice" class="action-status" role="status">{{ schedule.notice }}</small>
                  <small v-else-if="!loggedIn()">登录后候补</small>
                  <small v-else-if="schedule.canWaitlist">候补入口暂不可用，请刷新后重试</small>
                  <small v-else-if="schedule.remainingWaitlistSlots === 0">候补队列已满</small>
                  <small v-else>候补信息暂不可用</small>
                </div>
              </div>
              <small v-if="doctor.availabilityChecked && !doctor.availableSchedules?.length
                && !doctor.fullyBookedSchedules?.length" class="schedule-note">未来7天暂无开放排班</small>
              <small v-else-if="!doctor.availabilityChecked" class="schedule-note">排班状态暂未确认，请稍后重试</small>
            </li>
          </ul>
        </section>
        <div v-if="turn.categories?.length" aria-label="全部预约按状态统计">
          <button v-for="item in turn.categories" :key="item.status" :disabled="busy"
            @click="send('查看全部' + item.label + '的预约', turn.context)">{{ item.label }}（{{ item.count }}）</button>
        </div>
        <button v-for="answer in turn.answers" :key="answer" :disabled="busy"
          @click="send(answer, turn.context)">{{ answer }}</button>
        <button v-if="turn.schedules" :disabled="busy" @click="picker = turn">选择号源</button>
        <ul v-if="turn.rows.length">
          <li v-for="(row, index) in turn.rows" :key="index">
            <template v-if="row.subject">
              <strong>{{ row.subject }}</strong>
              <span>{{ (row.sentAt || row.createdAt || '').replace('T', ' ') }}</span>
              <small>{{ notificationLabels[row.status] || row.status }}</small>
            </template>
            <template v-else-if="row.appointmentType">
              <strong>{{ row.appointmentType }}</strong>
              <span>¥{{ row.fee }}</span>
            </template>
            <template v-else>
            <strong>{{ row.deptName }} {{ row.doctorName }} {{ row.doctorTitle || row.title }}</strong>
            <small v-if="actionStatus.has(actionKey(row)) || row.notice" class="action-status" role="status">
              {{ actionStatus.get(actionKey(row))?.message || row.notice }}
            </small>
            <button v-if="row.deptId && row.deptName && !row.doctorId && !row.appointmentId && !row.scheduleId"
              class="choose-department" type="button" :disabled="busy" :aria-label="'挂' + row.deptName + '的号'"
              @click="send('帮我挂' + row.deptName + '的号', turn.context)">挂号</button>
            <template v-if="row.appointmentId && !row.scheduleId">
              <span>{{ row.appointmentTime }} {{ row.visitWeekday }}</span>
              <small>{{ isCancelled(row) ? statusLabels.cancelled : (statusLabels[row.status] || row.status) }}</small>
              <span v-if="row.sourceAppointmentTime">原预约 · {{ row.sourceDoctorName }} {{ row.sourceAppointmentTime }}</span>
              <details v-if="row.building || row.roomName || row.typeName || row.bookingTime || row.feeFinal != null">
                <summary>查看预约详情</summary>
                <div v-if="row.building || row.roomName">就诊地点 · {{ row.building }} {{ row.roomName }}</div>
                <div v-if="row.typeName">号别 · {{ row.typeName }}</div>
                <div v-if="row.feeFinal != null">挂号费 · ¥{{ row.feeFinal }}</div>
                <div v-if="row.bookingTime">下单时间 · {{ row.bookingTime }}</div>
              </details>
            </template>
            <span v-else>{{ row.workDate || row.appointmentTime }} {{ row.timeSlotName }} {{ row.appointmentTypeName }} {{ row.roomName || row.room }}</span>
            <template v-if="row.waitId">
              <small>{{ waitlistLabels[row.status] || row.status }}</small>
              <span v-if="row.status === 'waiting' && row.queuePosition > 0">当前排第 {{ row.queuePosition }} 位</span>
              <button v-if="row.convertedAppointmentId" :disabled="busy"
                @click="send('查看并支付待支付的预约', turn.context)">查看待支付预约</button>
            </template>
            <span v-if="row.remainingWaitlistSlots != null">剩余 {{ row.remainingWaitlistSlots }} 个候补名额</span>
            <template v-if="row.availableSlots != null">
              <span>余 {{ row.availableSlots }} 个号<span v-if="row.fee != null"> · 挂号费 ¥{{ row.fee }}</span></span>
              <button v-if="row.appointmentId && !row.paid && !isCancelled(row)"
                :disabled="actionStatus.has(actionKey(row))" @click="openPayment(row)">继续支付</button>
              <small v-else-if="row.paid && !isCancelled(row)">支付成功</small>
              <RouterLink v-else-if="!loggedIn()" to="/login/patient">登录后预约</RouterLink>
            </template>
            <button v-if="row.operations?.includes('pay') && row.status === 'pending' && !isCancelled(row)"
              :disabled="busy || row.paid || actionStatus.has(actionKey(row))"
              @click="openPayment(row)">支付</button>
            <button v-if="row.operations?.includes('reschedule') && !isCancelled(row)"
              :disabled="busy || row.finished || actionStatus.has(actionKey(row))"
              @click="rescheduling = row">选择改约号源</button>
            <div v-if="row.actionTokens && !row.finished && !isCancelled(row)" class="patient-actions">
              <button v-for="(token, action) in row.actionTokens" :key="token"
                :disabled="busy || !token || actionStatus.has(actionKey(row))"
                @click="openAction(row, action, token)">{{ actionLabels[action] }}</button>
            </div>
            </template>
          </li>
        </ul>
      </article>
    </div>
    <form @submit.prevent="send()">
      <input v-model="question" aria-label="患者服务" placeholder="例如：查看我的候补" />
      <button :disabled="busy || (loadingHistory && !historyBefore) || !question.trim()">发送</button>
    </form>
    <SchedulePicker v-if="picker" :rows="picker.schedules" :busy="busy" :logged-in="loggedIn()"
      @close="picker = null" @confirm="confirm" />
    <Payment :visible="!!paying" :appointment-id="paying?.appointmentId" @close="paying = null"
      @payment-success="paid" />
    <RescheduleModal :visible="!!rescheduling" :appointment-id="rescheduling?.appointmentId"
      :appointment-info="{ currentDoctorName: rescheduling?.doctorName, currentTime: rescheduling?.appointmentTime,
        currentAppointmentTypeName: rescheduling?.typeName }"
      @close="rescheduling = null" @success="rescheduled" />
    <dialog ref="actionDialog" aria-labelledby="agent-action-title" @cancel.prevent="closeAction">
      <form v-if="pendingAction" class="action-form" @submit.prevent="confirmAction">
        <h3 id="agent-action-title">{{ actionLabels[pendingAction.action] }}</h3>
        <div>{{ pendingAction.row.deptName }} {{ pendingAction.row.doctorName }}</div>
        <div>{{ pendingAction.row.appointmentTime || pendingAction.row.workDate }} {{ pendingAction.row.timeSlotName }}</div>
        <p v-if="pendingAction.action === 'join_waitlist'">有号源时，医院将按候补规则自动为您预约。</p>
        <label v-if="pendingAction.action === 'edit_notes'">
          预约备注
          <textarea v-model="actionDetails" maxlength="255" rows="3" :disabled="busy"></textarea>
        </label>
        <div class="patient-actions">
          <button type="button" :disabled="busy" @click="closeAction">返回</button>
          <button :disabled="busy">确认提交</button>
        </div>
      </form>
    </dialog>
  </section>
</template>

<script setup>
import { ref, reactive, nextTick, onMounted, onActivated, onUnmounted } from 'vue'
import axios from 'axios'
import Payment from './Payment.vue'
import SchedulePicker from './SchedulePicker.vue'
import ReplyText from './ReplyText.vue'
import RescheduleModal from './RescheduleModal.vue'

const statusLabels = { booked: '挂号成功', pending: '待支付', no_show: '未到诊', pending_patient_confirm: '待患者确认',
  waiting_patient_action: '待患者处理', completed: '已完成', cancelled: '已取消', refunded: '已退款', converted: '已改约' }
const waitlistLabels = { waiting: '候补中', processing: '转正处理中', failed: '候补失败', converted: '已转正', cancelled: '已取消' }
const notificationLabels = { pending: '待发送', sent: '已发送', failed: '发送失败' }
const actionLabels = { cancel: '取消预约', edit_notes: '修改备注', confirm_reassign: '接受院方改期',
  reject_reassign: '拒绝院方改期', acknowledge_cancel: '确认知悉停诊', join_waitlist: '申请候补', leave_waitlist: '取消候补' }
const patientPages = new Map([
  ['profile', { label: '打开个人资料', to: { name: 'profile' } }],
  ['verification', { label: '前往实名认证', to: { name: 'profile', query: { action: 'verify' } } }],
  ['medical_records', { label: '查看电子病历', to: { name: 'profile', query: { tab: 'medical' } } }],
  ['password', { label: '前往修改密码', to: { name: 'password' } }],
  ['registration_notice', { label: '查看挂号须知', to: { name: 'registrationNotice' } }],
  ['departments', { label: '打开科室导览', to: { name: 'department' } }],
])
const question = ref('')
const turns = ref([])
const busy = ref(false)
const paying = ref(null)
const picker = ref(null)
const rescheduling = ref(null)
const pendingAction = ref(null)
const actionStatus = reactive(new Map())
const actionDetails = ref('')
const actionDialog = ref(null)
const thread = ref(null)
const context = ref(null)
const authToken = ref(null)
const historyBefore = ref(null)
const loadingHistory = ref(false)
const historyError = ref(false)
const historyTime = new Intl.DateTimeFormat('zh-CN', { dateStyle: 'short', timeStyle: 'short', timeZone: 'Asia/Shanghai' })
let accountVersion = 0
let historyRequest = null

function loggedIn() { return !!authToken.value }
function options(token = authToken.value) {
  return { headers: { Authorization: token ? 'Bearer ' + token : null } }
}
function formatHistoryTime(value) { return historyTime.format(new Date(value)) }

// 切换账号时清除页面缓存，并使前一个账号的异步响应失效。
function syncHistoryAccount() {
  const token = localStorage.getItem('token')
  if (token === authToken.value) return
  accountVersion++
  historyRequest?.abort()
  authToken.value = token
  question.value = ''
  turns.value = []
  context.value = null
  busy.value = false
  picker.value = null
  paying.value = null
  rescheduling.value = null
  closeAction()
  actionStatus.clear()
  historyBefore.value = null
  historyError.value = false
  loadingHistory.value = false
  if (token && localStorage.getItem('role') === 'patient') loadHistory()
}

// 还原问答文字，不重发旧问题。加载前页时保留当前阅读位置。
async function loadHistory(before = null) {
  if (!authToken.value || loadingHistory.value) return
  const version = accountVersion
  const request = new AbortController()
  historyRequest = request
  loadingHistory.value = true
  historyError.value = false
  try {
    const { data } = await axios.get('/api/patient/agent-history', {
      ...options(), params: { before }, signal: request.signal,
    })
    if (version !== accountVersion || request.signal.aborted) return
    const previousHeight = thread.value?.scrollHeight ?? 0
    const previousTop = thread.value?.scrollTop ?? 0
    const firstLoad = !before && turns.value.length === 0
    const displayedIds = new Set(turns.value.map(turn => turn.historyId))
    turns.value.unshift(...data.turns.filter(row => !displayedIds.has(String(row.id)))
      .map(row => ({ ...row, historyId: String(row.id), key: 'history-' + row.id, rows: [] })))
    historyBefore.value = data.nextBefore
    loadingHistory.value = false
    await nextTick()
    if (thread.value && version === accountVersion) {
      if (before) thread.value.scrollTop = previousTop + thread.value.scrollHeight - previousHeight
      else if (firstLoad) thread.value.scrollTop = thread.value.scrollHeight
    }
  } catch {
    if (version === accountVersion && !request.signal.aborted) historyError.value = true
  } finally {
    if (historyRequest === request) {
      historyRequest = null
      loadingHistory.value = false
    }
  }
}

onMounted(() => {
  window.addEventListener('storage', syncHistoryAccount)
  syncHistoryAccount()
})
onActivated(syncHistoryAccount)
onUnmounted(() => {
  accountVersion++
  historyRequest?.abort()
  window.removeEventListener('storage', syncHistoryAccount)
})

// 同一轮的查询与操作工具可能返回同一预约，合并详情和可用操作。
function mergeAppointmentRows(rows) {
  const merged = []
  const positions = new Map()
  for (const row of rows) {
    if (row.waitId) {
      const key = 'waitlist:' + row.waitId
      const position = positions.get(key)
      if (position === undefined) {
        positions.set(key, merged.length)
        merged.push(row)
        continue
      }

      const previous = merged[position]
      merged[position] = { ...previous, ...row, actionTokens: { ...previous.actionTokens, ...row.actionTokens } }
      continue
    }

    if (!row.appointmentId || row.scheduleId) {
      merged.push(row)
      continue
    }

    const key = 'appointment:' + row.appointmentId
    const position = positions.get(key)
    if (position === undefined) {
      positions.set(key, merged.length)
      merged.push(row)
      continue
    }

    const previous = merged[position]
    merged[position] = {
      ...previous,
      ...row,
      operations: [...new Set([...(previous.operations ?? []), ...(row.operations ?? [])])],
      actionTokens: { ...previous.actionTokens, ...row.actionTokens },
    }
  }
  return merged
}

async function send(answer, previous = context.value) {
  const message = (answer ?? question.value).trim()
  if (!message || busy.value || (loadingHistory.value && historyBefore.value == null)) return
  const version = accountVersion
  const recentQuestions = previous?.recentQuestions ||
    turns.value.filter(turn => turn.createdAt).slice(-4).map(turn => turn.question.slice(0, 500))
  const requestContext = previous ?? (recentQuestions.length ? { recentQuestions } : null)
  question.value = ''
  busy.value = true
  turns.value.push({ key: 'live-' + turns.value.length, question: message, reply: '正在查询…', rows: [] })
  const turn = turns.value.at(-1)
  try {
    const { data, headers } = await axios.post('/api/agent/chat', { message, context: requestContext }, options())
    if (version !== accountVersion) return
    turn.reply = data.reply
    turn.historyId = headers['x-agent-history-id']
    turn.historyUnavailable = headers['x-agent-history-status'] === 'unavailable'
    const parts = [...(data.related || []), data]
    turn.pages = [...new Set(parts.filter(part => part.intent === 'open_patient_page' && part.status === 'completed')
      .map(part => patientPages.get(part.parameters.page)).filter(Boolean))]
    const doctors = new Map()
    for (const part of parts.filter(item => item.intent === 'query_doctors')) {
      // Preserve schedule-enriched result rows when a later clarification also
      // contains the same doctor as a plain directory candidate.
      for (const row of part.data) if (row.doctorId) doctors.set(row.doctorId, row)
      for (const row of part.candidates) if (row.doctorId && !doctors.has(row.doctorId)) doctors.set(row.doctorId, row)
    }
    const recommended = data.parameters.recommendedDoctorIds
    const selectedDoctors = Array.isArray(recommended)
      ? recommended.map(id => doctors.get(id)).filter(Boolean)
      : []
    const selectedIds = new Set(selectedDoctors.map(doctor => doctor.doctorId))
    const directory = [...doctors.values()]
    const availableOrWaitlist = directory.filter(doctor =>
      doctor.availableSchedules?.length || doctor.fullyBookedSchedules?.length)
    const additionalDoctors = data.parameters.doctorView === 'directory' || !selectedDoctors.length
      ? directory
      : availableOrWaitlist
    turn.doctors = [...selectedDoctors,
      ...additionalDoctors.filter(doctor => !selectedIds.has(doctor.doctorId))]
    turn.doctorGroups = groupDoctors(turn.doctors)
    const rows = parts.flatMap(part => part.status === 'needs_clarification' ? part.candidates
      : part.intent === 'query_available_schedules' ? [] : part.data.map(row => ({
        ...row, operations: part.intent === 'manage_appointments' ? [part.parameters.action] : [],
      })))
      .filter(row => !doctors.has(row.doctorId) || row.appointmentId || row.scheduleId)
    turn.rows = mergeAppointmentRows(rows)
    const params = data.parameters
    const counts = parts.filter(part => part.intent === 'query_appointment_records').at(-1)?.parameters?.statusCounts || {}
    turn.categories = [...new Set([...Object.keys(statusLabels), ...Object.keys(counts)])]
      .filter(status => counts[status] > 0).map(status => ({ status, label: statusLabels[status] || status, count: counts[status] }))
    const choices = data.candidates.map(row => row.doctorName || row.deptName).filter(Boolean).slice(0, 64)
    turn.context = { intent: data.intent, recentQuestions: [...recentQuestions, message.slice(0, 500)].slice(-4),
      departmentKeyword: params.departmentKeyword,
      doctorKeyword: params.doctorKeyword, startDate: params.startDate, endDate: params.endDate,
      recordGroup: params.recordGroup, recordOrder: params.recordOrder,
      choices: data.options?.length ? data.options : choices, limit: params.limit, afterAppointmentId: params.afterAppointmentId }
    context.value = turn.context
    turn.answers = data.options
    const schedules = parts.filter(part => part.intent === 'query_available_schedules' && part.status === 'completed')
      .flatMap(part => part.data)
    if (schedules.length) {
      turn.schedules = [...new Map(schedules.map(row => [row.scheduleId, row])).values()]
      picker.value = turn
    }
  } catch (e) {
    if (version === accountVersion) turn.reply = e.response?.data?.message || '查询失败，请稍后重试。'
  } finally {
    if (version === accountVersion) {
      busy.value = false
      await nextTick()
      if (thread.value && version === accountVersion) thread.value.scrollTop = thread.value.scrollHeight
    }
  }
}

// 按查询范围内能否预约和候补状态分组，优先展示仍有号源的医生。
function groupDoctors(doctors) {
  const groups = [
    { key: 'available', title: '现在可预约', doctors: [] },
    { key: 'waitlist', title: '号源已满，可候补', doctors: [] },
    { key: 'unknown', title: '排班状态待确认', doctors: [] },
    { key: 'no-schedule', title: '暂无排班（未来7天）', doctors: [] },
  ]
  for (const doctor of doctors) {
    const group = doctor.availableSchedules?.length ? groups[0]
      : doctor.fullyBookedSchedules?.length ? groups[1]
        : doctor.availabilityChecked ? groups[3] : groups[2]
    group.doctors.push(doctor)
  }
  return groups.filter(group => group.doctors.length)
}

// 点击只消费当前号源的一次性凭证，返回订单后直接打开医院支付组件。
async function confirm(row) {
  if (busy.value || row.used || !row.confirmToken) return
  const turn = picker.value
  const version = accountVersion
  busy.value = true
  row.used = true
  try {
    const { data } = await axios.post('/api/agent/appointments/confirm', { confirmToken: row.confirmToken }, options())
    if (version !== accountVersion) return
    if (!data.appointmentId) throw new Error('missing appointment')
    row.appointmentId = data.appointmentId
    turn.rows.push(row)
    picker.value = null
    openPayment(row)
  } catch (e) {
    row.notice = e.response?.data?.message || '预约结果待核实，请查看我的预约。'
  } finally { if (version === accountVersion) busy.value = false }
}
function openPayment(row) { paying.value = row }
function paid() {
  if (!paying.value) return
  paying.value.paid = true
  paying.value.status = 'booked'
  paying.value = null
}

function rescheduled() {
  if (!rescheduling.value) return
  rescheduling.value.notice = '已改约，可查询我的预约查看最新时间。'
  rescheduling.value.finished = true
  rescheduling.value = null
}

// 同一业务记录可能出现在多轮对话中，这些卡片共用提交状态。
function actionKey(row) {
  if (row.appointmentId) return 'appointment:' + row.appointmentId
  if (row.waitId) return 'waitlist:' + row.waitId
  if (row.scheduleId) return 'schedule:' + row.scheduleId
}

function isCancelled(row) {
  return row.status === 'cancelled' || actionStatus.get(actionKey(row))?.cancelled
}

function openAction(row, action, token) {
  if (busy.value || row.finished || isCancelled(row) || actionStatus.has(actionKey(row))) return
  pendingAction.value = { row, action, token }
  actionDetails.value = ''
  actionDialog.value.showModal()
}

function closeAction() {
  pendingAction.value = null
  if (actionDialog.value?.open) actionDialog.value.close()
}

// 立即收起确认框，在卡片上展示提交进度和接口结果。
async function confirmAction() {
  if (busy.value || !pendingAction.value) return
  const { row, action, token } = pendingAction.value
  const key = actionKey(row)
  const version = accountVersion
  if (actionStatus.has(key)) return
  const details = action === 'edit_notes' ? actionDetails.value : undefined
  actionStatus.set(key, { message: action === 'cancel' ? '正在取消预约…' : '正在提交…' })
  delete row.actionTokens[action]
  closeAction()
  try {
    const { data } = await axios.post('/api/agent/actions/confirm', { confirmToken: token, details }, options())
    if (version !== accountVersion) return
    if (data?.code !== 200) {
      row.notice = data?.message || '操作结果待核实，请查询最新记录。'
      return
    }
    if (action === 'cancel') {
      actionStatus.set(key, { message: '预约已取消。', cancelled: true })
    } else {
      row.notice = data.message || '操作成功。'
    }
    row.finished = true
  } catch (e) {
    row.notice = e.response?.data?.message || '操作结果待核实，请查询最新记录。'
  } finally {
    if (version === accountVersion && !actionStatus.get(key)?.cancelled) actionStatus.delete(key)
  }
}
</script>

<style scoped>
.booking { flex: 1; min-height: 0; display: flex; flex-direction: column; }
.thread { flex: 1; overflow: auto; background: #f8fafc; padding: 1rem 1.5rem; }
article { margin: 1.5rem 0; }
time { display: block; text-align: right; font-size: .8rem; color: #52657a; }
.question { background: #e4f1ff; width: fit-content; margin-left: auto; padding: .6rem 1rem; border-radius: 12px; }
ul { padding: 0; list-style: none; }
li { display: grid; gap: .4rem; background: white; border: 1px solid #dae3eb; border-radius: 10px; padding: .85rem; margin-bottom: .5rem; }
.choose-department { grid-column: 2; grid-row: 1 / span 2; align-self: center; justify-self: end; white-space: nowrap; }
.doctor-card { grid-template-columns: minmax(0, 1fr) auto; align-items: start; }
.doctor-group { margin-top: 1rem; }
.doctor-group h3 { margin: 0 0 .5rem; }
.doctor-card-main { display: flex; justify-content: space-between; align-items: start; gap: .75rem; }
.doctor-slots { display: grid; gap: .35rem; border-top: 1px solid #e5edf3; padding-top: .55rem; }
.waitlist-slot { display: flex; justify-content: space-between; align-items: center; gap: .5rem; }
.schedule-note { color: #64748b; }
.doctor-card summary { padding: .5rem 0; cursor: pointer; }
.doctor-card p { margin: .35rem 0; white-space: pre-line; line-height: 1.6; }
.doctor-book { background: #155895; color: white; padding: .5rem .9rem; border-radius: 8px; text-decoration: none; }
form { display: flex; gap: .6rem; padding: 1rem; }
input { flex: 1; min-width: 0; padding: .7rem; border: 1px solid #a6b7c5; border-radius: 8px; }
button { width: fit-content; border: 0; border-radius: 8px; padding: .55rem .9rem; background: #155895; color: white; cursor: pointer; }
button:disabled { opacity: .55; }
.patient-link { display: inline-block; margin: 0 .6rem .45rem 0; }
.patient-actions { display: flex; flex-wrap: wrap; gap: .5rem; margin-top: .35rem; }
.action-status { color: #244c70; font-weight: 600; }
dialog { border: 1px solid #dae3eb; border-radius: 12px;  }
dialog::backdrop { background: rgb(15 23 42 / 45%); }
.action-form { display: grid; gap: .6rem; }
.action-form h3, .action-form p { margin: 0; }
.action-form textarea { display: block; width: 100%; }
</style>
