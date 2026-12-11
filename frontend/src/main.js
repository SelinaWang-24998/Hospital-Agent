
import { createApp } from 'vue'
import { createPinia } from 'pinia'
import axios from 'axios'
import App from './App.vue'
import router from './router'

const app = createApp(App)
let authExpiredHandled = false

// Keep the existing API contract (Authorization: Bearer <token>) while the
// backend changes from Redis UUID tokens to signed JWT access tokens.
axios.interceptors.request.use((config) => {
  const token = localStorage.getItem('token')
  if (token && !config.headers.has('Authorization')) {
    config.headers = config.headers || {}
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

axios.interceptors.response.use(
  (response) => response,
  (error) => {
    if (error.response?.status === 401) {
      const currentToken = localStorage.getItem('token')
      const requestAuthorization = error.config?.headers?.get('Authorization')
      if (currentToken && requestAuthorization !== `Bearer ${currentToken}`) return Promise.reject(error)
      // Several requests can fail together when an access token expires.
      // Show one message and perform one redirect for the whole application.
      if (!authExpiredHandled) {
        authExpiredHandled = true
        localStorage.removeItem('token')
        localStorage.removeItem('role')
        localStorage.removeItem('patientId')
        localStorage.removeItem('doctorId')
        alert('登录已过期，请重新登录')
        if (!router.currentRoute.value.path.startsWith('/login/')) {
          router.replace('/welcome')
        }
      }
    }
    return Promise.reject(error)
  }
)

app.use(createPinia())
app.use(router)
app.mount('#app')
