<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElAlert, ElButton, ElForm, ElFormItem, ElIcon, ElInput } from 'element-plus'
import { storeToRefs } from 'pinia'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { useSessionStore } from '@/stores/session'

const route = useRoute()
const router = useRouter()
const session = useSessionStore()
const { loginError, loggingIn, username } = storeToRefs(session)
const auth = useAuthStore()

const name = ref(username.value)
const password = ref('')

const redirect = computed(() => {
  const value = route.query.redirect
  return typeof value === 'string' && value.startsWith('/') ? value : '/incidents'
})

async function submit(): Promise<void> {
  if (await auth.login(name.value, password.value)) {
    password.value = ''
    await router.replace(redirect.value)
  }
}
</script>

<template>
  <div class="login-page">
    <div class="login-backdrop" aria-hidden="true"></div>
    <main class="login-panel">
      <header class="login-brand">
        <span class="brand-mark">O<span></span></span>
        <div class="login-brand__text">
          <strong>OnCall<span>Copilot</span></strong>
          <small>INCIDENT RESPONSE WORKSPACE</small>
        </div>
      </header>
      <el-form class="login-card" label-position="top" @submit.prevent="submit">
        <h1>进入值班工作台</h1>
        <p class="muted">使用服务端配置的运维账号登录。</p>
        <el-form-item label="用户名">
          <el-input
            id="login-username"
            v-model="name"
            name="username"
            autocomplete="username"
            maxlength="120"
            placeholder="请输入用户名"
            size="large"
          >
            <template #prefix>
              <el-icon><el-icon-user /></el-icon>
            </template>
          </el-input>
        </el-form-item>
        <el-form-item label="密码">
          <el-input
            id="login-password"
            v-model="password"
            name="password"
            type="password"
            autocomplete="current-password"
            maxlength="256"
            placeholder="请输入密码"
            size="large"
            show-password
          >
            <template #prefix>
              <el-icon><el-icon-lock /></el-icon>
            </template>
          </el-input>
        </el-form-item>
        <el-alert
          v-if="loginError"
          class="login-error"
          type="error"
          :title="loginError"
          :closable="false"
          show-icon
        />
        <el-button
          type="primary"
          class="full-width"
          native-type="submit"
          :disabled="loggingIn"
          size="large"
        >
          {{ loggingIn ? '正在验证…' : '登录工作台 →' }}
        </el-button>
        <p class="login-footnote">会话令牌仅保留在当前页面内存中，刷新后需重新登录。</p>
      </el-form>
      <footer class="login-meta">第一阶段 · 告警接入与事件管理</footer>
    </main>
  </div>
</template>

<style scoped>
/* 只调整图标与标签的间距这类布局细节；字号、高度、配色一律走 Element Plus
   默认值（输入框与按钮用 size="large" 统一到 40px）。 */
.login-card :deep(.el-form-item__label) {
  padding-bottom: 4px;
}
.login-card :deep(.el-icon) {
  color: #a3aec0;
}
</style>
