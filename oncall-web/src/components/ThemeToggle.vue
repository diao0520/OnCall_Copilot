<script setup lang="ts">
import { Moon, Sunny } from '@element-plus/icons-vue'
import { useTheme } from '@/composables/useTheme'

const { isDark, toggleTheme } = useTheme()
</script>

<template>
  <button
    class="icon-button theme-toggle"
    type="button"
    aria-label="夜间模式"
    :aria-pressed="isDark"
    :title="isDark ? '切换为浅色模式' : '切换为夜间模式'"
    @click="toggleTheme"
  >
    <Sunny v-if="isDark" aria-hidden="true" />
    <Moon v-else aria-hidden="true" />
  </button>
</template>
