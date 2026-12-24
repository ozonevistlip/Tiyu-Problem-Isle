<template>
  <el-button type="primary" plain @click="visible = true">批量生成学生账号</el-button>
  <el-dialog v-model="visible" title="批量生成学生账号" width="min(900px, 96vw)" append-to-body
    :close-on-click-modal="false" :before-close="close" :show-close="!saving" @closed="reset">
    <template v-if="!rows.length">
      <el-radio-group v-model="mode">
        <el-radio-button label="逐行填写" value="逐行填写" />
        <el-radio-button label="粘贴账号" value="粘贴账号" />
        <el-radio-button label="连续编号" value="连续编号" />
      </el-radio-group>
      <template v-if="manualEntry">
        <p>每行填写一名学生，空白行会自动跳过。系统将为每人生成独立的 8 位数字密码，创建后可复制。</p>
        <div ref="editor" class="editor">
          <div class="student-line heading"><span>序号</span><span>登录账号</span><span>姓名</span><span>昵称</span><span>操作</span></div>
          <div v-for="(student, i) in students" :key="student.id" class="student-line">
            <span>{{ i + 1 }}</span>
            <el-input v-model="student.username" :aria-label="'第' + (i+1) + '行登录账号'" placeholder="3–30 个字符" />
            <el-input v-model="student.realName" :aria-label="'第' + (i+1) + '行姓名'" placeholder="学生姓名" />
            <el-input v-model="student.nickname" :aria-label="'第' + (i+1) + '行昵称'" placeholder="学生昵称" />
            <el-button link type="danger" @click="removeStudent(i)">删除</el-button>
          </div>
        </div>
        <el-button class="add" plain type="primary" :disabled="students.length >= 200" @click="addStudent">＋ 添加一行</el-button>
        <p>每批最多 200 人。新账号归您管理，加入班级需另行操作。</p>
      </template>
      <el-form v-else label-position="top" @submit.prevent>
        <div v-if="numbered" class="fields">
          <el-form-item label="账号前缀"><el-input v-model.trim="prefix" placeholder="例如 cpp" maxlength="27" /></el-form-item>
          <el-form-item label="起始编号"><el-input v-model.trim="start" maxlength="9" placeholder="001" /></el-form-item>
          <el-form-item label="生成数量"><el-input-number v-model="count" :min="1" :max="200" :precision="0" /></el-form-item>
        </div>
        <p v-if="numbered">例如前缀 cpp、起始编号 001 将生成 cpp001、cpp002 等账号。可按顺序粘贴姓名和昵称。</p>
        <p v-else>每行一个账号，可从 Excel 复制账号、姓名、昵称三列。姓名和昵称选填。</p>
        <el-input v-model="list" type="textarea" :rows="7" :placeholder="numbered ? '姓名、昵称（选填）' : '登录账号、姓名、昵称'" />
        <p>列之间用制表符或逗号分隔。账号长度为 3–30 个字符，每批最多 200 人。新账号归您管理，加入班级需另行操作。</p>
      </el-form>
    </template>
    <template v-else>
      <el-alert :type="created ? 'success' : 'info'" :closable="false" show-icon
        :title="created ? '已创建 ' + rows.length + ' 个学生账号，请在关闭前复制并妥善保存密码。' : '共 ' + rows.length + ' 个账号，密码为 8 位随机数字。确认创建后即可复制。'" />
      <el-table :data="rows" max-height="420" class="preview">
        <el-table-column type="index" width="52" />
        <el-table-column prop="realName" label="姓名" min-width="90" />
        <el-table-column prop="nickname" label="昵称" min-width="90" />
        <el-table-column label="登录账号" min-width="155">
          <template #default="{ row }">
            {{ row.username }}
            <el-button v-if="created" link type="primary" @click="copy(row.username)">复制账号</el-button>
          </template>
        </el-table-column>
        <el-table-column label="初始密码" min-width="165">
          <template #default="{ row }">
            <code>{{ row.password }}</code>
            <el-button v-if="created" link type="primary" @click="copy(row.password)">复制密码</el-button>
          </template>
        </el-table-column>
        <el-table-column v-if="created" label="操作" width="135" fixed="right">
          <template #default="{ row }"><el-button link type="primary" @click="copy(pair(row))">复制账号密码</el-button></template>
        </el-table-column>
      </el-table>
      <p v-if="created">全部复制按名单顺序排列，每行一组账号和密码，中间以制表符分隔。关闭后无法再次查看初始密码。</p>
      <el-input v-if="manual" type="textarea" readonly :model-value="manual" :rows="3" @focus="selectText" />
    </template>
    <template #footer>
      <div class="actions">
        <el-button :disabled="saving" @click="close">{{ created ? '完成' : '取消' }}</el-button>
        <el-button v-if="!rows.length" type="primary" @click="preview">生成随机密码并预览</el-button>
        <template v-else-if="!created">
          <el-button :disabled="saving" @click="rows = []">修改信息</el-button>
          <el-button :disabled="saving" @click="randomize">重新生成全部密码</el-button>
          <el-button type="primary" :loading="saving" @click="save">确认创建</el-button>
        </template>
        <el-button v-else type="primary" @click="copy(rows.map(pair).join('\n'))">全部复制账号密码</el-button>
      </div>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, nextTick, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { createStudentBatchApi, type BatchStudent } from '@/api/teacherStudents'

const emit = defineEmits<{ created: [] }>()
const visible = ref(false), saving = ref(false), created = ref(false)
const mode = ref('逐行填写'), numbered = computed(() => mode.value === '连续编号')
const manualEntry = computed(() => mode.value === '逐行填写')
let nextId = 0
const emptyStudent = () => ({ id: nextId++, username: '', realName: '', nickname: '' })
const students = ref(Array.from({ length: 3 }, emptyStudent))
const editor = ref<HTMLDivElement>()
async function addStudent() {
  if (students.value.length >= 200) return
  students.value.push(emptyStudent())
  await nextTick()
  editor.value?.querySelector<HTMLInputElement>('.student-line:last-child input')?.focus()
}
function removeStudent(index: number) {
  students.value.splice(index, 1)
  if (!students.value.length) students.value.push(emptyStudent())
}
const prefix = ref(''), start = ref('001'), count = ref(10), list = ref('')
const rows = ref<BatchStudent[]>([])
const manual = ref('')

function preview() {
  const lines = list.value.split(/\r?\n/).filter(line => line.trim())
  const size = manualEntry.value ? students.value.length : numbered.value ? count.value : lines.length
  if (!size || size > 200) return ElMessage.warning('每批请填写 1–200 个账号')
  if (numbered.value && (!prefix.value || !/^\d{1,9}$/.test(start.value))) {
    return ElMessage.warning('请填写账号前缀和数字起始编号')
  }
  if (numbered.value && lines.length && lines.length !== size) {
    return ElMessage.warning('名单共 ' + lines.length + ' 人，请将生成数量调整为相同人数')
  }
  const batch: BatchStudent[] = []
  const names = new Set<string>()
  for (let i = 0; i < size; i++) {
    const student = students.value[i]
    const fields = (manualEntry.value
      ? [student.username, student.realName, student.nickname]
      : (lines[i] ?? '').split(/[\t,，]/)).map(x => x.trim())
    if (manualEntry.value && !fields.some(Boolean)) continue
    const username = numbered.value
      ? prefix.value + String(Number(start.value) + i).padStart(start.value.length, '0')
      : fields.shift() || ''
    const [realName = '', nickname = ''] = fields
    const error = (msg: string) => ElMessage.warning('第 ' + (i + 1) + ' 行' + msg)
    if (fields.length > 2 || realName.length > 64 || nickname.length > 64) return error('列数有误或姓名、昵称超过 64 字符')
    if (username.length < 3 || username.length > 30 || /[\t\r\n]/.test(username)) return error('账号格式有误，需 3–30 个字符')
    if (names.has(username.toLowerCase())) return error('账号重复，请检查 ' + username)
    names.add(username.toLowerCase())
    batch.push({ username, realName, nickname, password: '' })
  }
  if (!batch.length) return ElMessage.warning('请至少填写一名学生的登录账号')
  rows.value = batch
  randomize()
}

function randomize() {
  const used = new Set<string>()
  for (const row of rows.value) {
    let password: string
    do {
      // Discard the incomplete range before mapping uniformly to eight digits.
      let n: number
      do { n = crypto.getRandomValues(new Uint32Array(1))[0] } while (n >= 4200000000)
      password = String(n % 100000000).padStart(8, '0')
    } while (used.has(password) || password === row.password)
    used.add(password)
    row.password = password
  }
}

async function save() {
  if (saving.value || created.value) return
  saving.value = true
  try {
    await createStudentBatchApi(rows.value)
    created.value = true
    emit('created')
  } catch {
    // The interceptor shows the error. Keep the preview available for correction.
  } finally { saving.value = false }
}

const pair = (row: BatchStudent) => row.username + '\t' + row.password
function selectText(event: FocusEvent) { (event.target as HTMLTextAreaElement).select() }
async function copy(text: string) {
  manual.value = ''
  try {
    await navigator.clipboard.writeText(text)
  } catch {
    const input = document.createElement('textarea')
    input.value = text
    input.style.cssText = 'position:fixed;left:-9999px'
    document.body.appendChild(input)
    try {
      input.select()
      if (!document.execCommand('copy')) throw new Error()
    } catch {
      manual.value = text
      ElMessage.warning('浏览器未允许复制，请点击下方文本框手动复制')
      return
    } finally { input.remove() }
  }
  ElMessage.success('已复制')
}
async function close() {
  if (saving.value) return
  if (created.value && !await ElMessageBox.confirm('关闭后将无法再次查看本批初始密码，请确认已保存。', '关闭账号清单',
    { confirmButtonText: '已保存，关闭', cancelButtonText: '继续查看' }).catch(() => false)) return
  visible.value = false
}
function reset() {
  rows.value = []
  created.value = false
  manual.value = list.value = prefix.value = ''
  start.value = '001'
  count.value = 10
  students.value = Array.from({ length: 3 }, emptyStudent)
  mode.value = '逐行填写'
}
</script>

<style scoped>
.editor { max-height:38vh; overflow:auto; border:1px solid var(--el-border-color-lighter); border-radius:6px; }
.student-line { display:grid; grid-template-columns:40px 1.3fr 1fr 1fr 44px; align-items:center; gap:10px; padding:8px 12px; min-width:490px; }
.heading { background:var(--el-fill-color-light); position:sticky; top:0; z-index:2; font-weight:600; }
.add { margin-top:12px; }
.fields, .actions { display:flex; flex-wrap:wrap; gap:12px; margin-top:16px; }
.fields > * { flex:1; min-width:155px; margin-bottom:0; }
.actions { justify-content:flex-end; margin-top:0; }
.actions .el-button { margin:0; }
.preview { margin-top:14px; }
code { font-size:15px; letter-spacing:1px; }
p { color:var(--text-muted); line-height:1.6; }
</style>
