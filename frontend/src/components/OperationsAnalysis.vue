<template>
  <section id="operations-analysis" class="analysis" aria-labelledby="analysis-title">
    <header class="analysis-header">
      <h2 id="analysis-title">运营数据分析助手</h2>
      <button v-if="report" type="button" class="secondary" :disabled="busy" @click="downloadReport">下载 HTML 报告</button>
    </header>
    <form class="analysis-form" @submit.prevent="analyze">
      <label>开始日期<input v-model="from" type="date" :max="to || undefined" :disabled="busy" /></label>
      <label>结束日期<input v-model="to" type="date" :min="from || undefined" :disabled="busy" /></label>
      <label class="question">分析问题
        <input v-model.trim="question" maxlength="300" placeholder="例如：查看每天的号源利用率趋势" :disabled="busy" />
      </label>
      <button :disabled="busy">{{ busy ? '正在分析…' : '开始分析' }}</button>
    </form>
    <p class="muted">日期留空使用上一完整自然周。问题留空自动生成指标概览。</p>
    <p v-if="error" role="alert" class="error">{{ error }}</p>

    <article v-if="report" ref="reportContent" aria-live="polite">
      <h3>{{ report.method }}</h3>
      <p>{{ report.from }} 至 {{ report.to }} · {{ report.scope }} · {{ report.selection }}</p>
      <p v-if="report.question">{{ report.question }}</p>
      <p v-if="report.method === '前后期比较'">对照期间 {{ report.previousFrom }} 至 {{ report.previousTo }}</p>
      <p class="conclusion">{{ report.conclusion }}</p>

      <div v-if="report.chart.points.some(point => point.value != null)" ref="chartHost" data-chart class="chart"
        role="img" :aria-label="report.chart.title + '。数据见下方统计结果。'" />
      <div v-if="report.rows.length" class="table-wrap">
        <table>
          <caption>统计结果</caption>
          <thead><tr><th scope="col">项目</th><th scope="col">数值</th></tr></thead>
          <tbody><tr v-for="row in report.rows" :key="row.label">
            <th scope="row">{{ row.label }}</th><td>{{ row.value == null ? '—' : row.value + ' ' + row.unit }}</td>
          </tr></tbody>
        </table>
      </div>

      <h3>数据质量与字段</h3>
      <p class="muted">检查所选期间和等长前期的院内数据。统计结果仅纳入通过检查的记录。</p>
      <details v-for="source in report.quality" :key="source.source" class="quality">
        <summary>{{ source.source }} · 读取 {{ source.rows }} 行，纳入 {{ source.accepted }} 行，
          缺失 {{ source.missingRows }} 行，重复 {{ source.duplicates }} 行，异常 {{ source.anomalies }} 行</summary>
        <ul v-if="Object.keys(source.reasons).length">
          <li v-for="(count, reason) in source.reasons" :key="reason">{{ reason }}（{{ count }} 行）</li>
        </ul>
        <div class="table-wrap">
          <table>
            <caption>{{ source.source }}字段</caption>
            <thead><tr><th scope="col">字段</th><th scope="col">数据类型</th><th scope="col">缺失值</th></tr></thead>
            <tbody><tr v-for="field in source.fields" :key="field.name">
              <th scope="row">{{ field.name }}</th><td>{{ field.sqlType }}</td><td>{{ field.missing }}</td>
            </tr></tbody>
          </table>
        </div>
      </details>
    </article>
  </section>
</template>

<script setup>
import { nextTick, onBeforeUnmount, ref } from 'vue'
import axios from 'axios'
import { init, use } from 'echarts/core'
import { BarChart, LineChart } from 'echarts/charts'
import { GridComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'

use([BarChart, LineChart, GridComponent, TooltipComponent, CanvasRenderer])
const from = ref('')
const to = ref('')
const question = ref('')
const report = ref(null)
const busy = ref(false)
const error = ref('')
const chartHost = ref(null)
const reportContent = ref(null)
let chart
let observer
let pendingRequest

// The exported image and the browser chart use the same server-computed values.
function drawChart() {
  if (!chartHost.value) return
  const data = report.value.chart
  chart = init(chartHost.value)
  chart.setOption({
    animation: false,
    color: ['#2165a5'],
    grid: { top: 40, left: 55, right: 20, bottom: data.points.length > 7 ? 85 : 64 },
    tooltip: { trigger: 'axis', renderMode: 'richText', valueFormatter: value => value == null ? '—' : value + ' ' + data.unit },
    xAxis: { type: 'category', data: data.points.map(point => point.label),
      axisLabel: { rotate: data.points.length > 7 ? 40 : 0, overflow: 'truncate', width: 130 } },
    yAxis: { type: 'value', name: data.title + '（' + data.unit + '）', max: data.unit === '%' ? 100 : null },
    series: [{ type: data.kind, data: data.points.map(point => point.value), barMaxWidth: 50, connectNulls: false }],
  })
  observer = new ResizeObserver(() => chart?.resize())
  observer.observe(chartHost.value)
}

function disposeChart() {
  observer?.disconnect()
  chart?.dispose()
  observer = null
  chart = null
}

async function analyze() {
  if (busy.value) return
  if (Boolean(from.value) !== Boolean(to.value)) {
    error.value = '请同时填写开始和结束日期。'
    return
  }
  busy.value = true
  error.value = ''
  pendingRequest = new AbortController()
  try {
    const { data } = await axios.post('/api/agent/operations-analysis', {
      question: question.value, from: from.value || null, to: to.value || null,
    }, { signal: pendingRequest.signal })
    disposeChart()
    report.value = data
    await nextTick()
    drawChart()
  } catch (e) {
    if (!axios.isCancel(e)) error.value = e.response?.data?.detail || e.response?.data?.message || '分析失败，请重试。'
  } finally {
    busy.value = false
  }
}

// Export a self-contained report with the chart embedded as a PNG.
function downloadReport() {
  const copy = reportContent.value.cloneNode(true)
  const chartNode = copy.querySelector('[data-chart]')
  if (chart && chartNode) {
    const image = document.createElement('img')
    image.src = chart.getDataURL({ type: 'png', pixelRatio: 2, backgroundColor: '#fff' })
    image.alt = report.value.chart.title
    chartNode.replaceWith(image)
  }
  for (const section of copy.querySelectorAll('details')) section.open = true
  const documentText = '<!doctype html><html lang="zh-CN"><meta charset="utf-8"><title>运营数据分析报告</title>'
    + '<style>body{font:16px/1.65 system-ui,sans-serif;max-width:960px;margin:2rem auto;padding:0 1rem;color:#163047}'
    + 'table{border-collapse:collapse;margin:1rem 0;width:100%}th,td{text-align:left;border-bottom:1px solid #d8e3ec;padding:.4rem}'
    + 'caption{text-align:left;font-weight:700}img{max-width:100%;height:auto}details{margin:1rem 0}</style>'
    + '<body><h1>运营数据分析报告</h1>' + copy.outerHTML + '</body></html>'
  const url = URL.createObjectURL(new Blob([documentText], { type: 'text/html;charset=utf-8' }))
  const link = document.createElement('a')
  link.href = url
  link.download = '运营数据分析-' + report.value.from + '-' + report.value.to + '.html'
  link.click()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}

onBeforeUnmount(() => {
  pendingRequest?.abort()
  disposeChart()
})
</script>

<style scoped>
.analysis { background: #fff; border: 1px solid #dce5ef; border-radius: 16px; padding: 1.25rem; margin-bottom: 1.25rem; scroll-margin-top: 120px; }
.analysis-header, .analysis-form { display: flex; flex-wrap: wrap; align-items: center; gap: .75rem; }
.analysis-header { justify-content: space-between; }
.analysis-form { align-items: flex-end; margin-top: 1rem; }
h2 { margin: 0; }
label { display: grid; gap: .35rem; }
input { font: inherit; min-width: 0; padding: .5rem .65rem; border: 1px solid #aebfd3; border-radius: 7px; }
button { font: inherit; padding: .55rem .75rem; border: 1px solid #215993; border-radius: 7px; background: #215993; color: white; cursor: pointer; }
button:disabled { opacity: .55; }
.secondary { background: white; color: #215993; }
.question { flex: 1 1 22rem; }
.error { color: #9c2828; }
.conclusion { padding: .75rem; background: #eff6ff; border-radius: 8px; }
.muted { color: #53657a; font-size: .875rem; }
.chart { height: 330px; width: 100%; }
.table-wrap { overflow-x: auto; }
table { width: 100%; border-collapse: collapse; font-variant-numeric: tabular-nums; }
caption, th, td { text-align: left; }
caption { font-weight: 600; margin: .75rem 0 .25rem; }
th, td { border-bottom: 1px solid #dce5ef; padding: .5rem; }
.quality { margin: .55rem 0; }
summary { cursor: pointer; color: #215993; }
</style>
