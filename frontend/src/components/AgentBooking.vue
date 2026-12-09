<template>
  <section class="booking">
    <div class="thread" ref="thread" aria-live="polite">
      <p>想挂哪个科室或哪位医生的号？可以试试“帮我挂这周内科的号”。</p>
      <article v-for="turn in turns" :key="turn.key">
        <p class="question">{{ turn.question }}</p>
        <p><ReplyText :content="turn.reply" /></p>
        <ul v-if="turn.doctors?.length" aria-label="医生列表">
          <li v-for="doctor in turn.doctors" :key="doctor.doctorId" class="doctor-card">
            <details>
              <summary><strong>{{ doctor.doctorName }}</strong> {{ doctor.title }} · {{ doctor.deptName }}</summary>
              <p>{{ doctor.bio || '暂无公开简介。' }}</p>
            </details>
            <RouterLink class="doctor-book" :aria-label="'挂' + doctor.doctorName + '医生的号'"
              :to="{ name: 'doctorSchedule', query: { from: 'consultation', doctorId: doctor.doctorId, doctorName: doctor.doctorName,
                doctorTitle: doctor.title, deptId: doctor.deptId, deptName: doctor.deptName } }">挂号</RouterLink>
          </li>
        </ul>
        <div v-if="turn.categories?.length" aria-label="全部预约按状态统计">
          <button v-for="item in turn.categories" :key="item.status" :disabled="busy"
            @click="send('查看全部' + item.label + '的预约', turn.context)">{{ item.label }}（{{ item.count }}）</button>
        </div>
        <button v-for="answer in turn.answers" :key="answer" :disabled="busy"
          @click="send(answer, turn.context)">{{ answer }}</button>
        <button v-if="turn.schedules" :disabled="busy" @click="picker = turn">选择号源</button>
        <ul v-if="turn.rows.length">
          <li v-for="(row, index) in turn.rows" :key="row.scheduleId || index">
            <strong>{{ row.deptName }} {{ row.doctorName }} {{ row.doctorTitle || row.title }}</strong>
            <button v-if="row.deptId && row.deptName && !row.doctorId && !row.appointmentId && !row.scheduleId"
              class="choose-department" type="button" :disabled="busy" :aria-label="'挂' + row.deptName + '的号'"
              @click="send('帮我挂' + row.deptName + '的号', turn.context)">挂号</button>
            <template v-if="row.appointmentId && !row.scheduleId">
              <span>{{ row.appointmentTime }} {{ row.visitWeekday }}</span>
              <small>{{ statusLabels[row.status] || row.status }}</small>
              <details v-if="row.building || row.roomName || row.typeName || row.bookingTime || row.feeFinal != null">
                <summary>查看预约详情</summary>
                <div v-if="row.building || row.roomName">就诊地点 · {{ row.building }} {{ row.roomName }}</div>
                <div v-if="row.typeName">号别 · {{ row.typeName }}</div>
                <div v-if="row.feeFinal != null">挂号费 · ¥{{ row.feeFinal }}</div>
                <div v-if="row.bookingTime">下单时间 · {{ row.bookingTime }}</div>
              </details>
            </template>
            <span v-else>{{ row.workDate || row.appointmentTime }} {{ row.timeSlotName }} {{ row.appointmentTypeName }} {{ row.roomName || row.room }}</span>
            <template v-if="row.scheduleId">
              <span>余 {{ row.availableSlots }} 个号<span v-if="row.fee != null"> · 挂号费 ¥{{ row.fee }}</span></span>
              <button v-if="row.appointmentId && !row.paid" @click="openPayment(row)">继续支付</button>
              <small v-else-if="row.paid">支付成功</small>
              <RouterLink v-else-if="!loggedIn()" to="/login/patient">登录后预约</RouterLink>
            </template>
            <small v-if="row.notice" role="status">{{ row.notice }}</small>
          </li>
        </ul>
      </article>
    </div>
    <form @submit.prevent="send()">
      <input v-model="question" aria-label="预约查询" placeholder="输入科室、医生或就诊日期" />
      <button :disabled="busy || !question.trim()">发送</button>
    </form>
    <SchedulePicker v-if="picker" :rows="picker.schedules" :busy="busy" :logged-in="loggedIn()"
      @close="picker = null" @confirm="confirm" />
    <Payment :visible="!!paying" :appointment-id="paying?.appointmentId" @close="paying = null"
      @payment-success="paid" />
  </section>
</template>

<script setup>
import { ref, nextTick } from 'vue'
import axios from 'axios'
import Payment from './Payment.vue'
import SchedulePicker from './SchedulePicker.vue'
import ReplyText from './ReplyText.vue'

const statusLabels = { booked: '挂号成功', pending: '待支付', no_show: '未到诊', pending_patient_confirm: '待患者确认',
  waiting_patient_action: '待患者处理', completed: '已完成', cancelled: '已取消', refunded: '已退款', converted: '已改约' }
const question = ref('')
const turns = ref([])
const busy = ref(false)
const paying = ref(null)
const picker = ref(null)
const thread = ref(null)
const context = ref(null)
function loggedIn() { return !!localStorage.getItem('token') }
function options() {
  const token = localStorage.getItem('token')
  return { headers: token ? { Authorization: 'Bearer ' + token } : {} }
}
async function send(answer, previous = context.value) {
  const message = (answer ?? question.value).trim()
  if (!message || busy.value) return
  question.value = ''
  busy.value = true
  turns.value.push({ key: turns.value.length, question: message, reply: '正在查询…', rows: [] })
  const turn = turns.value.at(-1)
  try {
    const { data } = await axios.post('/api/agent/chat', { message, context: previous }, options())
    turn.reply = data.reply
    const parts = [...(data.related || []), data]
    const doctors = new Map()
    for (const part of parts.filter(item => item.intent === 'query_doctors')) {
      for (const row of [...part.data, ...part.candidates]) {
        if (row.doctorId) doctors.set(row.doctorId, row)
      }
    }
    const recommended = data.parameters.recommendedDoctorIds
    turn.doctors = Array.isArray(recommended)
      ? recommended.map(id => doctors.get(id)).filter(Boolean)
      : data.parameters.doctorView === 'directory' ? [...doctors.values()] : []
    turn.rows = parts.flatMap(part => part.status === 'needs_clarification' ? part.candidates
      : part.intent === 'query_available_schedules' ? [] : part.data)
      .filter(row => !doctors.has(row.doctorId) || row.appointmentId || row.scheduleId)
    const params = data.parameters
    const counts = parts.filter(part => part.intent === 'query_appointment_records').at(-1)?.parameters?.statusCounts || {}
    turn.categories = [...new Set([...Object.keys(statusLabels), ...Object.keys(counts)])]
      .filter(status => counts[status] > 0).map(status => ({ status, label: statusLabels[status] || status, count: counts[status] }))
    const choices = data.candidates.map(row => row.doctorName || row.deptName).filter(Boolean).slice(0, 64)
    turn.context = { intent: data.intent, recentQuestions: [...(previous?.recentQuestions || []), message.slice(0, 500)].slice(-4),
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
    turn.reply = e.response?.data?.message || '查询失败，请稍后重试。'
  } finally {
    busy.value = false
    await nextTick()
    thread.value?.lastElementChild?.scrollIntoView({ block: 'start' })
  }
}

// 点击只消费当前号源的一次性凭证，返回订单后直接打开医院支付组件。
async function confirm(row) {
  if (busy.value || row.used || !row.confirmToken) return
  const turn = picker.value
  busy.value = true
  row.used = true
  try {
    const { data } = await axios.post('/api/agent/appointments/confirm', { confirmToken: row.confirmToken }, options())
    if (!data.appointmentId) throw new Error('missing appointment')
    row.appointmentId = data.appointmentId
    turn.rows.push(row)
    picker.value = null
    openPayment(row)
  } catch (e) {
    row.notice = e.response?.data?.message || '预约结果待核实，请查看我的预约。'
  } finally { busy.value = false }
}
function openPayment(row) { paying.value = row }
function paid() {
  paying.value.paid = true
  paying.value = null
}
</script>

<style scoped>
.booking { flex: 1; min-height: 0; display: flex; flex-direction: column; }
.thread { flex: 1; overflow: auto; background: #f8fafc; padding: 1rem 1.5rem; }
article { margin: 1.5rem 0; }
.question { background: #e4f1ff; width: fit-content; margin-left: auto; padding: .6rem 1rem; border-radius: 12px; }
ul { padding: 0; list-style: none; }
li { display: grid; gap: .4rem; background: white; border: 1px solid #dae3eb; border-radius: 10px; padding: .85rem; margin-bottom: .5rem; }
.choose-department { grid-column: 2; grid-row: 1 / span 2; align-self: center; justify-self: end; white-space: nowrap; }
.doctor-card { grid-template-columns: minmax(0, 1fr) auto; align-items: start; }
.doctor-card summary { padding: .5rem 0; cursor: pointer; }
.doctor-card p { margin: .35rem 0; white-space: pre-line; line-height: 1.6; }
.doctor-book { background: #155895; color: white; padding: .5rem .9rem; border-radius: 8px; text-decoration: none; }
form { display: flex; gap: .6rem; padding: 1rem; }
input { flex: 1; min-width: 0; padding: .7rem; border: 1px solid #a6b7c5; border-radius: 8px; }
button { width: fit-content; border: 0; border-radius: 8px; padding: .55rem .9rem; background: #155895; color: white; cursor: pointer; }
button:disabled { opacity: .55; }
</style>
