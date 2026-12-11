<template>
  <Navigation />
  <main class="password-page">
    <section class="password-card">
      <RouterLink class="back-link" :to="returnTarget">返回上一页</RouterLink>
      <h1>修改密码</h1>
      <p class="description">验证当前密码后设置新密码，修改后继续使用当前登录状态。</p>

      <form class="password-form" @submit.prevent="submit">
        <label>
          当前密码
          <input v-model="form.oldPassword" type="password" autocomplete="current-password"
            required :disabled="submitting" />
        </label>
        <label>
          新密码
          <input v-model="form.newPassword" type="password" autocomplete="new-password"
            minlength="6" required :disabled="submitting" />
        </label>
        <label>
          确认新密码
          <input v-model="confirmPassword" type="password" autocomplete="new-password"
            minlength="6" required :disabled="submitting" />
        </label>
        <p v-if="errorMessage" class="feedback error" role="alert">{{ errorMessage }}</p>
        <p v-if="successMessage" class="feedback success" role="status">{{ successMessage }}</p>
        <button type="submit" :disabled="submitting">
          {{ submitting ? '正在提交…' : '确认修改' }}
        </button>
      </form>
    </section>
  </main>
</template>

<script setup>
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import axios from 'axios'
import Navigation from '@/components/Navigation.vue'

const router = useRouter()
const returnTarget = { name: 'AIConsultation' }
const form = reactive({ oldPassword: '', newPassword: '' })
const confirmPassword = ref('')
const submitting = ref(false)
const errorMessage = ref('')
const successMessage = ref('')

/** 使用当前登录凭证修改密码，表单不接收目标用户 ID。 */
async function submit() {
  errorMessage.value = ''
  successMessage.value = ''
  if (form.newPassword.length < 6) {
    errorMessage.value = '新密码至少需要 6 位。'
    return
  }
  if (form.newPassword !== confirmPassword.value) {
    errorMessage.value = '两次输入的新密码不一致。'
    return
  }

  submitting.value = true
  try {
    const { data } = await axios.put('/api/user/changePassword', {
      oldPassword: form.oldPassword,
      newPassword: form.newPassword,
    })
    if (data.code !== 200) {
      errorMessage.value = data.message || '密码修改失败，请检查当前密码。'
      return
    }
    form.oldPassword = ''
    form.newPassword = ''
    confirmPassword.value = ''
    successMessage.value = '密码已修改，当前登录状态仍然有效。'
  } catch (error) {
    errorMessage.value = error.response?.data?.message || '密码修改失败，请稍后重试。'
  } finally {
    submitting.value = false
  }
}
</script>

<style scoped>
.password-page { min-height: 100vh; display: grid; place-items: center; padding: 140px 1rem 3rem; background: #f3f7fb; }
.password-card { width: min(100%, 32rem); padding: 2rem; border: 1px solid #dce5ee; border-radius: 16px; background: white; box-shadow: 0 16px 44px rgb(24 53 82 / 9%); }
.back-link { color: #155895; text-decoration: none; }
h1 { margin: 1.25rem 0 .5rem; color: #18344d; }
.description { margin: 0; color: #617487; line-height: 1.6; }
.password-form { display: grid; gap: 1rem; margin-top: 1.5rem; }
label { display: grid; gap: .45rem; color: #263b4e; font-weight: 600; }
input { width: 100%; padding: .75rem; border: 1px solid #bdcbd8; border-radius: 8px; font: inherit; }
button { justify-self: start; padding: .7rem 1.1rem; border: 0; border-radius: 8px; background: #155895; color: white; font: inherit; cursor: pointer; }
button:disabled { opacity: .6; cursor: wait; }
.feedback { margin: 0; }
.error { color: #b42318; }
.success { color: #167044; }
</style>
