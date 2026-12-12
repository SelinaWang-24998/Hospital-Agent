<template>
  <section id="operations-weekly" class="weekly" aria-labelledby="weekly-title">
    <header class="weekly-header">
      <div>
        <h2 id="weekly-title">院务运营周报</h2>
        <p v-if="report">所选周 {{ report.weekStart }} 至 {{ report.weekEnd }} · 前一周 {{ report.previousStart }} 至 {{ report.previousEnd }}</p>
      </div>
      <a href="#operations-statistics">查看原统计明细</a>
    </header>

    <form class="fields" @submit.prevent="loadReport()">
      <label>自然周的周一 <input v-model="week" type="date" required :disabled="!!busy" /></label>
      <button type="submit" :disabled="!!busy">查看周报</button>
    </form>

    <div v-if="report?.missingDays.length" class="coverage" role="status">
      还有 {{ report.missingDays.length }} 天待汇总。
      <button type="button" :disabled="!!busy" @click="fillReportWeeks">回补这两周</button>
    </div>
    <details class="backfill">
      <summary>按日期回补</summary>
      <form class="fields" @submit.prevent="backfill(from, to)">
        <label>起始日期 <input v-model="from" aria-label="回补起始日期" type="date" required :max="to || undefined" :disabled="!!busy" /></label>
        <label>结束日期 <input v-model="to" aria-label="回补结束日期" type="date" required :min="from || undefined" :disabled="!!busy" /></label>
        <button type="submit" :disabled="!!busy">运行回补</button>
      </form>
    </details>

    <form class="fields question" @submit.prevent="ask()">
      <label>向周报助手提问
        <input v-model.trim="question" type="text" maxlength="300" :placeholder="example" :disabled="!!busy" />
      </label>
      <button type="submit" :disabled="busy || !question">生成简报</button>
      <button type="button" class="secondary" :disabled="!!busy" @click="ask(example)">用示例提问</button>
    </form>
    <p v-if="busy" role="status">{{ busy }}</p>
    <p v-if="feedback" role="status">{{ feedback }}</p>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="reply" class="brief" aria-live="polite">{{ reply }}</p>

    <div v-if="report?.departments.length" class="table-wrap">
      <table>
        <caption>科室指标 · 所选周 / 前一周</caption>
        <thead>
          <tr><th scope="col">科室</th><th scope="col">预约记录数</th><th scope="col">取消率</th><th scope="col">号源利用率</th></tr>
        </thead>
        <tbody>
          <tr v-for="department in report.departments" :key="department.deptId">
            <th scope="row">{{ department.deptName }}</th>
            <td>{{ department.current.appointments }} / {{ department.previous.appointments }}</td>
            <td>{{ percent(department.current.cancellationRate) }} / {{ percent(department.previous.cancellationRate) }}</td>
            <td>{{ percent(department.current.utilizationRate) }} / {{ percent(department.previous.utilizationRate) }}</td>
          </tr>
        </tbody>
      </table>
      <p class="metric-note">按排班就诊日归属科室。取消率按取消记录 ÷ 预约记录计算，利用率按占用号源 ÷ 开放号源容量计算。分母为零时显示「—」。</p>
    </div>
    <p v-else-if="report && !report.missingDays.length">所选两周没有排班或预约数据。</p>
  </section>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import axios from 'axios'

const example = '上周哪些科室的号源利用率最高？和前一周相比有什么变化？'
const week = ref('')
const from = ref('')
const to = ref('')
const question = ref('')
const report = ref(null)
const reply = ref('')
const busy = ref('')
const error = ref('')
const feedback = ref('')

function percent(value) {
  return value == null ? '—' : Number(value).toFixed(2) + '%'
}

function showReport(data) {
  report.value = data
  week.value = data.weekStart
  if (!from.value && !to.value) {
    from.value = data.previousStart
    to.value = data.weekEnd
  }
}

// Keep a single request in flight and preserve the existing report on error.
async function run(status, operation) {
  if (busy.value) return
  busy.value = status
  error.value = ''
  feedback.value = ''
  try {
    await operation()
  } catch (e) {
    error.value = e.response?.data?.message || '操作失败，请稍后重试。'
  } finally {
    busy.value = ''
  }
}

async function fetchReport() {
  const { data } = await axios.get('/api/admin/operations-weekly', { params: { weekStart: week.value || undefined } })
  showReport(data)
}

function loadReport() {
  return run('正在加载周报…', async () => {
    reply.value = ''
    await fetchReport()
  })
}

function fillReportWeeks() {
  return backfill(report.value.previousStart, report.value.weekEnd)
}

function backfill(start, end) {
  return run('正在回补科室日汇总…', async () => {
    const { data } = await axios.post('/api/admin/operations-weekly/backfill', { from: start, to: end })
    feedback.value = '已重算 ' + data.refreshedDays + ' 天。'
    reply.value = ''
    await fetchReport()
  })
}

function ask(text = question.value) {
  question.value = text
  return run('正在生成简报…', async () => {
    reply.value = ''
    const { data } = await axios.post('/api/agent/operations-weekly/chat', {
      question: text, weekStart: week.value || undefined,
    })
    showReport(data.report)
    reply.value = data.reply
  })
}

onMounted(loadReport)
</script>

<style scoped>
.weekly { background: #fff; border: 1px solid #dce5ef; border-radius: 16px; padding: 1.25rem; margin-bottom: 1.25rem; scroll-margin-top: 120px; }
.weekly-header, .fields, .coverage { display: flex; align-items: center; flex-wrap: wrap; gap: .75rem; }
.weekly-header { justify-content: space-between; margin-bottom: 1rem; }
h2 { margin: 0; }
p { margin: .45rem 0; }
.fields { align-items: flex-end; margin: .7rem 0; }
label { display: grid; gap: .35rem; }
input { font: inherit; min-width: 0; padding: .5rem .65rem; border: 1px solid #aebfd3; border-radius: 7px; }
button { font: inherit; padding: .55rem .75rem; border: 1px solid #215993; border-radius: 7px; background: #215993; color: white; cursor: pointer; }
button:disabled { opacity: .55; cursor: default; }
.secondary { background: #fff; color: #215993; }
.question label { flex: 1 1 24rem; }
.coverage, .brief { background: #eff6ff; padding: .75rem; border-radius: 8px; }
.brief { white-space: pre-line; line-height: 1.65; }
.backfill { margin: .75rem 0; }
summary { cursor: pointer; width: fit-content; color: #215993; }
.error { color: #9c2828; }
.table-wrap { overflow-x: auto; }
table { width: 100%; border-collapse: collapse; font-variant-numeric: tabular-nums; }
caption { text-align: left; font-weight: 600; margin: .75rem 0 .25rem; }
th, td { border-bottom: 1px solid #dce5ef; padding: .65rem; text-align: left; white-space: nowrap; }
.metric-note { font-size: .875rem; color: #53657a; }
</style>
