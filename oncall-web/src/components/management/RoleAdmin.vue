<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { ApiError, errorMessage } from '@/api/client'
import { rbacApi } from '@/api/rbac'
import type { MenuNode, RoleNode } from '@/api/rbac'
import { formatTime } from '@/utils/presentation'

/** 菜单树节点：`title` 已拼接权限标识，勾选时能直接看到按钮级权限。 */
interface MenuOption {
  id: string
  title: string
  children: MenuOption[]
}

interface TreeHandle {
  getCheckedKeys: () => (string | number)[]
  setCheckedKeys: (keys: string[]) => void
}

const props = defineProps<{ authorization: string }>()
const emit = defineEmits<{ unauthorized: [] }>()
const api = rbacApi(props.authorization)
const lifetime = new AbortController()

const roles = ref<RoleNode[]>([])
const menuNodes = ref<MenuNode[]>([])
const loading = ref(true)
const saving = ref(false)
const error = ref('')
const notice = ref('')
const editing = ref<RoleNode>()
const tree = ref<TreeHandle>()
const checked = ref<string[]>([])
const form = reactive({ code: '', name: '', description: '', enabled: true })

const menuTree = computed<MenuOption[]>(() => buildTree(menuNodes.value))
const isBuiltin = computed(() => editing.value?.builtin ?? false)

function buildTree(nodes: MenuNode[]): MenuOption[] {
  const options = new Map<string, MenuOption>()
  for (const node of nodes) {
    const permission = node.permission ? '（' + node.permission + '）' : ''
    options.set(node.id, { id: node.id, title: node.title + permission, children: [] })
  }
  const roots: MenuOption[] = []
  for (const node of nodes) {
    const option = options.get(node.id)
    if (!option) continue
    const parent = node.parentId ? options.get(node.parentId) : undefined
    if (parent) parent.children.push(option)
    else roots.push(option)
  }
  return roots
}

/** 勾选按钮权限时自动补上所属页面菜单，否则账号拿得到权限却看不到入口。 */
function withAncestors(keys: readonly string[]): string[] {
  const byId = new Map(menuNodes.value.map((node) => [node.id, node]))
  const result = new Set(keys)
  for (const key of keys) {
    let cursor = byId.get(key)?.parentId ?? null
    let guard = 0
    while (cursor && guard < 20) {
      result.add(cursor)
      cursor = byId.get(cursor)?.parentId ?? null
      guard += 1
    }
  }
  return [...result]
}

function fail(cause: unknown) {
  if (lifetime.signal.aborted) return
  if (cause instanceof ApiError && [401, 403].includes(cause.status)) {
    error.value = errorMessage(cause)
    if (cause.status === 401) emit('unauthorized')
    return
  }
  error.value = errorMessage(cause)
}

async function load(selectId?: string) {
  loading.value = true
  error.value = ''
  try {
    const [roleList, menuList] = await Promise.all([
      api.roles(lifetime.signal),
      api.menus(lifetime.signal),
    ])
    if (lifetime.signal.aborted) return
    roles.value = roleList
    menuNodes.value = menuList
    const target = selectId ? roleList.find((role) => role.id === selectId) : undefined
    if (target) select(target)
  } catch (cause) {
    fail(cause)
  } finally {
    loading.value = false
  }
}

function select(role?: RoleNode) {
  editing.value = role
  notice.value = ''
  Object.assign(form, {
    code: role?.code ?? '',
    name: role?.name ?? '',
    description: role?.description ?? '',
    enabled: role?.enabled ?? true,
  })
  checked.value = [...(role?.menuIds ?? [])]
  tree.value?.setCheckedKeys(checked.value)
}

async function save() {
  if (saving.value || loading.value) return
  if (!form.code.trim() || !form.name.trim()) {
    error.value = '角色编码与名称不能为空'
    return
  }
  saving.value = true
  error.value = ''
  notice.value = ''
  const id = editing.value?.id ?? newRoleId()
  try {
    const saved = await api.saveRole(
      id,
      {
        expectedVersion: editing.value?.version ?? -1,
        code: form.code.trim(),
        name: form.name.trim(),
        description: form.description.trim() || undefined,
        enabled: form.enabled,
        menuIds: withAncestors(checked.value),
      },
      lifetime.signal,
    )
    // `load()` 内部会 `select()` 并清空提示，所以提示必须写在重载之后。
    saving.value = false
    await load(saved.id)
    notice.value = '角色已保存'
  } catch (cause) {
    fail(cause)
    if (cause instanceof ApiError && cause.status === 409) error.value += '；请刷新列表后重新编辑。'
  } finally {
    saving.value = false
  }
}

async function remove(role: RoleNode) {
  if (saving.value || loading.value) return
  saving.value = true
  error.value = ''
  notice.value = ''
  try {
    await api.deleteRole(role.id, lifetime.signal)
    // `select()` 会清空提示，所以先复位表单再写提示，否则删除成功后用户看不到反馈。
    if (editing.value?.id === role.id) select()
    saving.value = false
    await load()
    notice.value = '角色已删除'
  } catch (cause) {
    fail(cause)
  } finally {
    saving.value = false
  }
}

function syncChecked() {
  checked.value = (tree.value?.getCheckedKeys() ?? []).map(String)
}

function newRoleId(): string {
  const suffix =
    typeof crypto !== 'undefined' && 'randomUUID' in crypto
      ? crypto.randomUUID().replace(/-/g, '').slice(0, 12)
      : Math.random().toString(36).slice(2, 12)
  return 'role-' + suffix
}

onMounted(() => void load())
onUnmounted(() => lifetime.abort())
</script>

<template>
  <section class="role-admin">
    <header class="section-heading">
      <h2>角色</h2>
      <p class="muted">
        角色决定能看哪些菜单（页面）与能点哪些按钮（权限标识）；账号通过绑定角色获得授权。
      </p>
    </header>
    <el-alert v-if="error" type="error" :title="error" :closable="false" show-icon />
    <el-alert v-if="notice" role="status" type="success" :title="notice" :closable="false" show-icon />
    <div class="management-grid">
      <section class="management-list">
        <header>
          <h3>角色列表</h3>
          <el-button :disabled="loading || saving" @click="load()">刷新</el-button>
        </header>
        <div v-if="loading" class="state-block"><el-skeleton :rows="3" animated /></div>
        <el-empty v-else-if="!roles.length" description="暂无角色" :image-size="56" />
        <el-space v-else direction="vertical" fill class="record-list">
          <el-button
            v-for="role in roles"
            :key="role.id"
            class="record"
            :class="{ active: editing?.id === role.id }"
            :disabled="saving"
            @click="select(role)"
          >
            <span class="record-title">{{ role.name }}</span>
            <span class="record-meta">
              {{ role.code }} · {{ role.menuIds.length }} 项菜单 · {{ role.userCount }} 个账号 · v{{
                role.version
              }}
            </span>
            <span class="record-meta">
              {{ role.builtin ? '内置角色' : '自定义角色' }} ·
              {{ role.enabled ? '已启用' : '已停用' }} · {{ formatTime(role.updatedAt) }}
            </span>
          </el-button>
        </el-space>
        <el-button v-permission="'system:role:add'" :disabled="saving" @click="select()">
          新建角色
        </el-button>
      </section>
      <el-form class="management-form" label-position="top" @submit.prevent="save">
        <h3>{{ editing ? '编辑角色' : '新建角色' }}</h3>
        <el-form-item label="角色编码">
          <el-input
            v-model="form.code"
            maxlength="40"
            placeholder="OPERATOR"
            :disabled="saving || isBuiltin"
          />
        </el-form-item>
        <el-form-item label="角色名称">
          <el-input v-model="form.name" maxlength="100" placeholder="普通操作员" />
        </el-form-item>
        <el-form-item label="描述">
          <el-input v-model="form.description" type="textarea" :rows="2" maxlength="500" />
        </el-form-item>
        <el-form-item>
          <el-checkbox v-model="form.enabled">启用角色</el-checkbox>
        </el-form-item>
        <el-card shadow="never" class="menu-card">
          <template #header>菜单与按钮权限</template>
          <div v-if="loading" class="state-block"><el-skeleton :rows="2" animated /></div>
          <el-empty v-else-if="!menuTree.length" description="暂无菜单，请先在菜单页维护" :image-size="48" />
          <el-tree
            v-else
            ref="tree"
            :data="menuTree"
            node-key="id"
            show-checkbox
            check-strictly
            default-expand-all
            :props="{ label: 'title', children: 'children' }"
            :default-checked-keys="checked"
            @check="syncChecked"
          />
          <p class="muted">
            勾选按钮权限时会自动补上所属页面菜单；不勾选任何菜单的角色无法进入工作台。
          </p>
        </el-card>
        <el-space wrap>
          <el-button
            v-permission="'system:role:edit'"
            type="primary"
            native-type="submit"
            :disabled="saving || loading"
          >
            {{ saving ? '正在保存…' : '保存角色' }}
          </el-button>
          <el-popconfirm
            v-if="editing && !isBuiltin"
            :title="'确认删除角色「' + editing.name + '」？'"
            confirm-button-text="删除"
            cancel-button-text="取消"
            @confirm="remove(editing)"
          >
            <template #reference>
              <el-button
                v-permission="'system:role:edit'"
                type="danger"
                plain
                :disabled="saving || loading"
              >
                删除角色
              </el-button>
            </template>
          </el-popconfirm>
        </el-space>
        <p v-if="isBuiltin" class="muted">内置角色的编码不可修改，也不可删除。</p>
      </el-form>
    </div>
  </section>
</template>

<style scoped>
.role-admin {
  display: grid;
  gap: 12px;
}
.section-heading h2 {
  font-size: 17px;
  margin: 0 0 4px;
}
.management-grid {
  display: grid;
  grid-template-columns: minmax(240px, 1fr) minmax(320px, 2fr);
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
}
.record-meta,
.muted {
  font-size: 12px;
  color: var(--ui-muted);
  overflow-wrap: anywhere;
  font-weight: 400;
}
.menu-card {
  margin-bottom: 12px;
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
