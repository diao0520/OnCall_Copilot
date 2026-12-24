<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { ApiError, errorMessage } from '@/api/client'
import { rbacApi } from '@/api/rbac'
import type { MenuNode } from '@/api/rbac'

const props = defineProps<{ authorization: string }>()
const emit = defineEmits<{ unauthorized: [] }>()
const api = rbacApi(props.authorization)
const lifetime = new AbortController()

const nodes = ref<MenuNode[]>([])
const loading = ref(true)
const saving = ref(false)
const error = ref('')
const notice = ref('')
const editing = ref<MenuNode>()
const form = reactive({
  code: '',
  title: '',
  path: '',
  icon: '',
  menuType: 'MENU' as 'MENU' | 'BUTTON',
  permission: '',
  parentId: '',
  sortOrder: 0,
  enabled: true,
})

/** 上级候选：只有 MENU 节点能作为父级，且不能选自己。 */
const parentOptions = computed(() =>
  nodes.value
    .filter((node) => node.menuType === 'MENU' && node.id !== editing.value?.id)
    .map((node) => ({ value: node.id, label: node.title + '（' + node.code + '）' })),
)

/** 列表按父级缩进展示，先按 sortOrder 排序，形成树状阅读顺序。 */
const ordered = computed(() => {
  const byParent = new Map<string, MenuNode[]>()
  for (const node of nodes.value) {
    const key = node.parentId ?? ''
    const bucket = byParent.get(key)
    if (bucket) bucket.push(node)
    else byParent.set(key, [node])
  }
  const sort = (list: MenuNode[]) =>
    list
      .slice()
      .sort((left, right) => left.sortOrder - right.sortOrder || left.code.localeCompare(right.code))
  const result: { node: MenuNode; depth: number }[] = []
  const walk = (parentId: string, depth: number) => {
    for (const node of sort(byParent.get(parentId) ?? [])) {
      result.push({ node, depth })
      if (depth < 8) walk(node.id, depth + 1)
    }
  }
  walk('', 0)
  return result
})

function fail(cause: unknown) {
  if (lifetime.signal.aborted) return
  error.value = errorMessage(cause)
  if (cause instanceof ApiError && cause.status === 401) emit('unauthorized')
}

async function load(selectId?: string) {
  loading.value = true
  error.value = ''
  try {
    const result = await api.menus(lifetime.signal)
    if (lifetime.signal.aborted) return
    nodes.value = result
    const target = selectId ? result.find((node) => node.id === selectId) : undefined
    if (target) select(target)
  } catch (cause) {
    fail(cause)
  } finally {
    loading.value = false
  }
}

function select(node?: MenuNode) {
  editing.value = node
  notice.value = ''
  Object.assign(form, {
    code: node?.code ?? '',
    title: node?.title ?? '',
    path: node?.path ?? '',
    icon: node?.icon ?? '',
    menuType: node?.menuType ?? 'MENU',
    permission: node?.permission ?? '',
    parentId: node?.parentId ?? '',
    sortOrder: node?.sortOrder ?? 0,
    enabled: node?.enabled ?? true,
  })
}

async function save() {
  if (saving.value || loading.value) return
  if (!form.code.trim() || !form.title.trim()) {
    error.value = '菜单编码与标题不能为空'
    return
  }
  if (form.menuType === 'MENU' && !form.permission.trim()) {
    error.value = '页面菜单必须声明页面权限标识，例如 system:carbon:view'
    return
  }
  if (form.menuType === 'BUTTON' && !form.parentId) {
    error.value = '按钮权限必须挂在某个页面菜单下'
    return
  }
  saving.value = true
  error.value = ''
  notice.value = ''
  const id = editing.value?.id ?? newMenuId()
  try {
    const saved = await api.saveMenu(
      id,
      {
        expectedVersion: editing.value?.version ?? -1,
        parentId: form.parentId || null,
        code: form.code.trim(),
        title: form.title.trim(),
        path: form.path.trim() || undefined,
        icon: form.icon.trim() || undefined,
        menuType: form.menuType,
        permission: form.permission.trim() || undefined,
        sortOrder: Number.isFinite(form.sortOrder) ? form.sortOrder : 0,
        enabled: form.enabled,
      },
      lifetime.signal,
    )
    // `load()` 内部会 `select()` 并清空提示，所以提示必须写在重载之后。
    saving.value = false
    await load(saved.id)
    notice.value = '菜单已保存'
  } catch (cause) {
    fail(cause)
    if (cause instanceof ApiError && cause.status === 409) error.value += '；请刷新列表后重新编辑。'
  } finally {
    saving.value = false
  }
}

async function remove(node: MenuNode) {
  if (saving.value || loading.value) return
  saving.value = true
  error.value = ''
  notice.value = ''
  try {
    await api.deleteMenu(node.id, lifetime.signal)
    // `select()` 会清空提示，所以先复位表单再写提示，否则删除成功后用户看不到反馈。
    if (editing.value?.id === node.id) select()
    saving.value = false
    await load()
    notice.value = '菜单已删除'
  } catch (cause) {
    fail(cause)
  } finally {
    saving.value = false
  }
}

function newMenuId(): string {
  const suffix =
    typeof crypto !== 'undefined' && 'randomUUID' in crypto
      ? crypto.randomUUID().replace(/-/g, '').slice(0, 12)
      : Math.random().toString(36).slice(2, 12)
  return 'menu-' + suffix
}

onMounted(() => void load())
onUnmounted(() => lifetime.abort())
</script>

<template>
  <section class="menu-admin">
    <header class="section-heading">
      <h2>菜单与权限标识</h2>
      <p class="muted">
        页面节点（MENU）对应路由入口，按钮节点（BUTTON）对应按钮级权限标识，如
        <code>system:carbon:add</code>。角色勾选这些节点即完成授权。
      </p>
    </header>
    <el-alert v-if="error" type="error" :title="error" :closable="false" show-icon />
    <el-alert v-if="notice" role="status" type="success" :title="notice" :closable="false" show-icon />
    <div class="management-grid">
      <section class="management-list">
        <header>
          <h3>菜单树</h3>
          <el-button :disabled="loading || saving" @click="load()">刷新</el-button>
        </header>
        <div v-if="loading" class="state-block"><el-skeleton :rows="3" animated /></div>
        <el-empty v-else-if="!ordered.length" description="暂无菜单" :image-size="56" />
        <el-space v-else direction="vertical" fill class="record-list">
          <el-button
            v-for="item in ordered"
            :key="item.node.id"
            class="record"
            :class="{ active: editing?.id === item.node.id }"
            :style="{ marginLeft: item.depth * 16 + 'px' }"
            :disabled="saving"
            @click="select(item.node)"
          >
            <span class="record-title">
              {{ item.node.title }}
              <el-tag size="small" :type="item.node.menuType === 'MENU' ? 'primary' : 'info'" effect="plain">
                {{ item.node.menuType === 'MENU' ? '页面' : '按钮' }}
              </el-tag>
            </span>
            <span class="record-meta">
              {{ item.node.code }} · {{ item.node.permission || '无权限标识' }} · 排序
              {{ item.node.sortOrder }}
            </span>
            <span class="record-meta">
              {{ item.node.enabled ? '已启用' : '已停用' }} · v{{ item.node.version }}
            </span>
          </el-button>
        </el-space>
        <el-button v-permission="'system:menu:edit'" :disabled="saving" @click="select()">
          新建菜单
        </el-button>
      </section>
      <el-form class="management-form" label-position="top" @submit.prevent="save">
        <h3>{{ editing ? '编辑菜单' : '新建菜单' }}</h3>
        <el-form-item label="节点类型">
          <el-radio-group v-model="form.menuType" :disabled="saving">
            <el-radio value="MENU">页面菜单</el-radio>
            <el-radio value="BUTTON">按钮权限</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="上级菜单">
          <el-select v-model="form.parentId" clearable placeholder="不选则为顶级菜单" :disabled="saving">
            <el-option
              v-for="option in parentOptions"
              :key="option.value"
              :label="option.label"
              :value="option.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="菜单编码">
          <el-input v-model="form.code" maxlength="80" placeholder="carbon" :disabled="saving" />
        </el-form-item>
        <el-form-item label="菜单标题">
          <el-input v-model="form.title" maxlength="100" placeholder="碳排管理" :disabled="saving" />
        </el-form-item>
        <el-form-item v-if="form.menuType === 'MENU'" label="路由路径">
          <el-input v-model="form.path" maxlength="200" placeholder="/carbon" :disabled="saving" />
        </el-form-item>
        <el-form-item v-if="form.menuType === 'MENU'" label="图标">
          <el-input v-model="form.icon" maxlength="20" placeholder="碳" :disabled="saving" />
        </el-form-item>
        <el-form-item :label="form.menuType === 'MENU' ? '页面权限标识' : '按钮权限标识'">
          <el-input
            v-model="form.permission"
            maxlength="80"
            placeholder="system:carbon:add"
            :disabled="saving"
          />
        </el-form-item>
        <el-form-item label="排序（数值越小越靠前）">
          <el-input-number
            v-model="form.sortOrder"
            :min="0"
            :max="1000000"
            controls-position="right"
            :disabled="saving"
          />
        </el-form-item>
        <el-form-item>
          <el-checkbox v-model="form.enabled">启用节点</el-checkbox>
        </el-form-item>
        <el-space wrap>
          <el-button
            v-permission="'system:menu:edit'"
            type="primary"
            native-type="submit"
            :disabled="saving || loading"
          >
            {{ saving ? '正在保存…' : '保存菜单' }}
          </el-button>
          <el-popconfirm
            v-if="editing"
            :title="'确认删除「' + editing.title + '」？'"
            confirm-button-text="删除"
            cancel-button-text="取消"
            @confirm="remove(editing)"
          >
            <template #reference>
              <el-button
                v-permission="'system:menu:edit'"
                type="danger"
                plain
                :disabled="saving || loading"
              >
                删除菜单
              </el-button>
            </template>
          </el-popconfirm>
        </el-space>
        <p class="muted">有下级节点或被角色引用的菜单无法删除，需要先解除引用。</p>
      </el-form>
    </div>
  </section>
</template>

<style scoped>
.menu-admin {
  display: grid;
  gap: 12px;
}
.section-heading h2 {
  font-size: 17px;
  margin: 0 0 4px;
}
.section-heading code {
  background: var(--ui-fill);
  border-radius: 4px;
  padding: 1px 4px;
}
.management-grid {
  display: grid;
  grid-template-columns: minmax(260px, 1fr) minmax(320px, 2fr);
  gap: 24px;
}
.management-list,
.management-form {
  background: var(--ui-surface);
  padding: 20px;
  border: 1px solid var(--ui-line);
  border-radius: 10px;
}
.management-list header {
  display: flex;
  gap: 12px;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}
.management-form {
  display: grid;
  gap: 6px;
  align-content: start;
}
.record-list {
  width: 100%;
  margin-bottom: 10px;
}
.record {
  display: grid;
  gap: 6px;
  width: 100%;
  text-align: left;
  border: 1px solid var(--ui-border);
  border-radius: 6px;
  background: var(--ui-fill);
  padding: 12px;
  height: auto;
  white-space: normal;
}
.record.active {
  border-color: var(--ui-brand);
  background: var(--ui-brand-soft);
}
.record :deep(> span) {
  display: grid;
  gap: 6px;
  justify-items: start;
  line-height: 1.5;
}
.record-title {
  font-weight: 600;
  display: inline-flex;
  gap: 8px;
  align-items: center;
}
.record-meta,
.muted {
  font-size: 12px;
  color: var(--ui-muted);
  overflow-wrap: anywhere;
  font-weight: 400;
}
.state-block {
  padding: 8px 0;
}
@media (max-width: 900px) {
  .management-grid {
    grid-template-columns: 1fr;
  }
}
</style>
