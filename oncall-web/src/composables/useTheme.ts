import { computed, ref } from 'vue'

type Theme = 'light' | 'dark'

const storageKey = 'oncall-theme'
const current = ref<Theme>('light')
const isDark = computed(() => current.value === 'dark')
let preference: Theme | undefined
let system: MediaQueryList | undefined

function parseTheme(value: string | null): Theme | undefined {
  return value === 'light' || value === 'dark' ? value : undefined
}

function applyTheme(): void {
  current.value = preference ?? (system?.matches ? 'dark' : 'light')
  document.documentElement.classList.toggle('dark', isDark.value)
  document.querySelector('meta[name="theme-color"]')?.setAttribute(
    'content', isDark.value ? '#16181d' : '#ffffff',
  )
}

/** 应用启动时只初始化一次；未手动选择时，随系统配色变化。 */
export function initTheme(): void {
  system = window.matchMedia('(prefers-color-scheme: dark)')
  try {
    preference = parseTheme(window.localStorage.getItem(storageKey))
  } catch {
    // 隐私模式下仍可切换，只是不跨页面保存。
  }
  applyTheme()
  system.addEventListener('change', applyTheme)
  window.addEventListener('storage', (event) => {
    if (event.key !== storageKey && event.key !== null) return
    preference = parseTheme(event.newValue)
    applyTheme()
  })
}

function toggleTheme(): void {
  preference = isDark.value ? 'light' : 'dark'
  applyTheme()
  try {
    window.localStorage.setItem(storageKey, preference)
  } catch {
    // 不影响本次切换。
  }
}

export function useTheme() {
  return { isDark, toggleTheme }
}
