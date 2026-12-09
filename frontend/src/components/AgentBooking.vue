<template>
  <section class="booking">
    <div class="thread" ref="thread" aria-live="polite">
      <p>想挂哪个科室或哪位医生的号？可以试试“帮我挂这周内科的号”。</p>
      <article v-for="turn in turns" :key="turn.key">
        <p class="question">{{ turn.question }}</p>
        <p>{{ turn.reply }}</p>
        <button v-if="turn.schedules" :disabled="busy" @click="picker = turn">选择号源</button>
        <ul v-if="turn.rows.length">
          <li v-for="(row, index) in turn.rows" :key="row.scheduleId || index">
            <strong>{{ row.deptName }} {{ row.doctorName }} {{ row.doctorTitle || row.title }}</strong>
            <span>{{ row.workDate || row.appointmentTime }} {{ row.timeSlotName }} {{ row.appointmentTypeName }} {{ row.roomName || row.room }}</span>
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
    <form @submit.prevent="send">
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

const question = ref('')
const turns = ref([])
const busy = ref(false)
const paying = ref(null)
const picker = ref(null)
const thread = ref(null)
function loggedIn() { return !!localStorage.getItem('token') }
function options() {
  const token = localStorage.getItem('token')
  return { headers: token ? { Authorization: 'Bearer ' + token } : {} }
}
async function send() {
  const message = question.value.trim()
  if (!message || busy.value) return
  question.value = ''
  busy.value = true
  turns.value.push({ key: turns.value.length, question: message, reply: '正在查询…', rows: [] })
  const turn = turns.value.at(-1)
  try {
    const { data } = await axios.post('/api/agent/chat', { message }, options())
    turn.reply = data.reply.replace('，详情见 data', '')
    turn.rows = data.status === 'needs_clarification' ? data.candidates : data.data
    if (data.intent === 'query_available_schedules' && data.status === 'completed' && turn.rows.length) {
      turn.schedules = turn.rows
      turn.rows = []
      turn.reply = `共找到 ${turn.schedules.length} 条可预约排班。`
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
form { display: flex; gap: .6rem; padding: 1rem; }
input { flex: 1; min-width: 0; padding: .7rem; border: 1px solid #a6b7c5; border-radius: 8px; }
button { width: fit-content; border: 0; border-radius: 8px; padding: .55rem .9rem; background: #155895; color: white; cursor: pointer; }
button:disabled { opacity: .55; }
</style>
