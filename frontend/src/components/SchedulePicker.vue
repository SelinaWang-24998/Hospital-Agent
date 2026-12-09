<template>
  <dialog ref="dialog" aria-labelledby="schedule-title" @cancel.prevent="close">
    <header>
      <h2 id="schedule-title">选择号源</h2>
      <button type="button" :disabled="busy" @click="close">关闭</button>
    </header>
    <div class="filters">
      <label v-for="field in fields" :key="field.key">{{ field.label }}
        <select v-model="filters[field.key]" :aria-label="field.label" :disabled="busy" @change="selectedId = ''">
          <option value="">不限</option>
          <option v-for="option in choices(field)" :key="option.value" :value="option.value">{{ option.label }}</option>
        </select>
      </label>
    </div>
    <p aria-live="polite">符合条件的排班共 {{ matches.length }} 条。</p>
    <label v-if="matches.length > 1 && (matches.length <= 8 || narrowed)" class="specific">具体排班
      <select v-model="selectedId" :disabled="busy">
        <option value="">请选择</option>
        <option v-for="row in matches" :key="row.scheduleId" :value="row.scheduleId">{{ describe(row) }}</option>
      </select>
    </label>
    <p v-else-if="matches.length > 8">可先选择日期、时段、号别或医生来缩小范围。</p>
    <section v-if="selected">
      <strong>{{ selected.deptName }} · {{ selected.doctorName }} {{ selected.doctorTitle }}</strong>
      <p>{{ describe(selected) }}</p>
      <p>余 {{ selected.availableSlots }} 个号<span v-if="selected.fee != null"> · 挂号原价 ¥{{ selected.fee }}</span></p>
      <p v-if="selected.notice" role="alert">{{ selected.notice }}</p>
      <RouterLink v-if="!loggedIn" to="/login/patient">登录后预约</RouterLink>
      <button v-else class="confirm" :disabled="busy || selected.used || !selected.confirmToken" @click="$emit('confirm', selected)">
        {{ busy ? '正在确认…' : selected.used ? '请重新查询号源' : '确认预约并去支付' }}
      </button>
    </section>
  </dialog>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
const props = defineProps({ rows: { type: Array, required: true }, busy: Boolean, loggedIn: Boolean })
const emit = defineEmits(['close', 'confirm'])
const dialog = ref(null)
const selectedId = ref('')
const fields = [
  { key: 'workDate', label: '就诊日期', name: r => r.workDate },
  { key: 'timeSlot', label: '时段', name: r => r.timeSlotName },
  { key: 'appointmentTypeId', label: '号别', name: r => r.appointmentTypeName },
  { key: 'doctorId', label: '医生', name: r => [r.doctorName, r.doctorTitle, r.deptName].filter(Boolean).join(' · ') }
]
const filters = reactive(Object.fromEntries(fields.map(f => [f.key, ''])))
const narrowed = computed(() => Object.values(filters).some(Boolean))

// 每个筛选项只展示与其他已选条件相容的真实排班值，可从任一条件开始选。
function fits(row, except) {
  return fields.every(({ key }) => key === except || !filters[key] || String(row[key]) === filters[key])
}
function choices(field) {
  const unique = new Map()
  for (const row of props.rows) {
    if (!row.appointmentId && row[field.key] != null && fits(row, field.key)) {
      const value = String(row[field.key])
      unique.set(value, { value, label: field.name(row) || value })
    }
  }
  return [...unique.values()].sort((a, b) => field.key === 'timeSlot'
    ? Number(a.value) - Number(b.value) : a.label.localeCompare(b.label, 'zh-CN'))
}
const matches = computed(() => props.rows.filter(row => !row.appointmentId && fits(row)))
const selected = computed(() => matches.value.length === 1 ? matches.value[0]
  : matches.value.find(row => row.scheduleId === selectedId.value))
function describe(row) {
  return [row.workDate, row.timeSlotName, row.appointmentTypeName, row.doctorName, row.roomName].filter(Boolean).join(' · ')
}
function close() { if (!props.busy) emit('close') }
onMounted(() => dialog.value.showModal())
</script>

<style scoped>
dialog { width: min(32rem, calc(100% - 2rem)); max-height: 85dvh; box-sizing: border-box; overflow: auto; border: 0; border-radius: 14px; padding: 1.3rem; color: #203246; }
dialog::backdrop { background: #15263970; }
header { display: flex; align-items: center; justify-content: space-between; gap: 1rem; margin-bottom: 1rem; }
h2 { font-size: 1.2rem; margin: 0; }
.filters { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: .8rem; }
label { display: grid; gap: .3rem; font-weight: 600; }
select, button { border: 1px solid #abbac7; padding: .6rem; border-radius: 7px; background: white; font: inherit; }
select { width: 100%; }
section { margin-top: 1rem; border-top: 1px solid #dae3eb; padding-top: 1rem; }
.confirm { background: #155895; color: white; width: 100%; }
button:disabled { opacity: .55; }
</style>
