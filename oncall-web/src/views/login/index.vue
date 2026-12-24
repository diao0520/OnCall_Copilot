<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElAlert, ElButton, ElForm, ElFormItem, ElIcon, ElInput } from 'element-plus'
import { storeToRefs } from 'pinia'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { useSessionStore } from '@/stores/session'
import AppBrand from '@/components/AppBrand.vue'
import ThemeToggle from '@/components/ThemeToggle.vue'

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
    <header class="login-topbar">
      <AppBrand />
      <ThemeToggle />
    </header>
    <main class="login-panel">
      <el-form class="login-card" label-position="top" @submit.prevent="submit">
        <h1>进入值班工作台</h1>
        <el-form-item label="用户名" for="login-username">
          <el-input
            id="login-username"
            v-model="name"
            name="username"
            autocomplete="username"
            maxlength="120"
            placeholder="请输入用户名"
          >
            <template #prefix>
              <el-icon><el-icon-user /></el-icon>
            </template>
          </el-input>
        </el-form-item>
        <el-form-item label="密码" for="login-password">
          <el-input
            id="login-password"
            v-model="password"
            name="password"
            type="password"
            autocomplete="current-password"
            maxlength="256"
            placeholder="请输入密码"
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
        >
          {{ loggingIn ? '正在验证…' : '登录工作台' }}
        </el-button>
        <p class="login-footnote">会话令牌仅保留在当前页面内存中，刷新后需重新登录。</p>
      </el-form>
    </main>
  </div>
</template>
