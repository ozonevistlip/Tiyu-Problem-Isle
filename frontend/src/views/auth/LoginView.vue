<template>
  <section class="login-card">
    <div class="card-accent" />

    <header class="card-brand">
      <div class="brand-mark">C++</div>
      <div class="brand-name">
        <strong>题屿</strong>
        <span>CppKid · 学习星球</span>
      </div>
    </header>

    <div class="card-head">
      <h1>回到你的学习星球</h1>
      <p>继续闯关、比赛和成长记录，把每一个想法写成能跑起来的 C++ 程序。</p>
    </div>

    <el-form ref="formRef" :model="form" :rules="rules" label-position="top" @submit.prevent="submit">
      <el-form-item label="账号" prop="username">
        <el-input v-model.trim="form.username" size="large" autocomplete="username" :prefix-icon="User" placeholder="请输入账号" />
      </el-form-item>
      <el-form-item label="密码" prop="password">
        <el-input
          v-model="form.password"
          size="large"
          type="password"
          autocomplete="current-password"
          :prefix-icon="Lock"
          placeholder="请输入密码"
          show-password
        />
      </el-form-item>
      <el-button type="primary" size="large" :loading="loading" native-type="submit" class="full">
        {{ loading ? '正在进入学习星球' : '进入学习星球' }}
      </el-button>
    </el-form>

    <p class="helper">忘记密码？联系老师重置，你的进度都会为你保留。</p>
    <p v-if="registrationEnabled" class="switch">还没有账号？<router-link to="/register">创建一个新账号</router-link></p>
    <p v-else class="switch muted">当前未开放自主注册：老师请联系超级管理员，学生请联系老师。</p>
  </section>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import { Lock, User } from '@element-plus/icons-vue'
import { useUserStore } from '@/stores/user'
import { publicConfigApi } from '@/api/public'

const user = useUserStore()
const route = useRoute()
const router = useRouter()
const loading = ref(false)
const registrationEnabled = ref(false)
const formRef = ref<FormInstance>()
const form = reactive({ username: '', password: '' })
const rules: FormRules = {
  username: [
    { required: true, message: '再检查一下账号哦', trigger: 'blur' },
    { min: 3, max: 30, message: '账号一般是 3-30 个字符', trigger: 'blur' }
  ],
  password: [
    { required: true, message: '密码还没有填写呢', trigger: 'blur' },
    { min: 6, max: 64, message: '密码长度需要 6-64 个字符', trigger: 'blur' }
  ]
}

async function submit() {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) {
    ElMessage.warning('再检查一下账号和密码哦')
    return
  }
  loading.value = true
  try {
    const info = await user.login(form)
    ElMessage.success('太棒了，登录成功！')
    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : ''
    const roleHome = info.role === 'SUPER_ADMIN' ? '/super-admin' : (info.role === 'teacher' ? '/teacher' : '/student')
    await router.replace(redirect || roleHome)
  } catch {
    ElMessage.error('登录没有成功，再检查一下账号或密码吧')
  } finally {
    loading.value = false
  }
}

onMounted(async () => {
  try { registrationEnabled.value = (await publicConfigApi()).registrationEnabled } catch { /* keep login usable */ }
})
</script>

<style scoped lang="scss">
.login-card {
  position: relative;
  isolation: isolate;
  width: 100%;
  padding: 34px 34px 30px;
  overflow: hidden;
  background: var(--surface-glass);
  border: 1px solid var(--border-soft);
  border-radius: 28px;
  box-shadow: var(--shadow-hover), 0 24px 80px rgba(0, 0, 0, 0.35);
  backdrop-filter: blur(28px) saturate(1.15);
  animation: card-in 0.55s var(--ease-out);
}

.card-accent {
  position: absolute;
  inset: 0 0 auto 0;
  z-index: 1;
  height: 3px;
  background: linear-gradient(90deg, var(--color-primary), var(--color-accent));
  opacity: 0.9;
}

.card-brand {
  display: flex;
  align-items: center;
  gap: 13px;
  margin-bottom: 30px;
}

.brand-mark {
  display: grid;
  width: 46px;
  height: 46px;
  place-items: center;
  color: var(--text-inverse);
  background: linear-gradient(135deg, var(--color-primary), var(--color-accent));
  border-radius: 14px;
  box-shadow: 0 12px 26px color-mix(in srgb, var(--color-primary), transparent 60%);
  font-weight: 900;
  font-size: 13px;
  letter-spacing: -0.5px;
}

.brand-name {
  display: grid;
  gap: 3px;
}

.brand-name strong {
  color: var(--text-primary);
  font-size: 21px;
  line-height: 1.1;
  letter-spacing: 0.01em;
}

.brand-name span {
  color: var(--text-muted);
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.08em;
  text-transform: uppercase;
}

.card-head {
  margin-bottom: 24px;
}

.card-head h1 {
  margin: 0 0 9px;
  color: var(--text-primary);
  font-size: 30px;
  line-height: 1.15;
  letter-spacing: -0.01em;
}

.card-head p {
  margin: 0;
  color: var(--text-muted);
  font-size: 14px;
  line-height: 1.7;
}

.full {
  width: 100%;
  height: 50px;
  margin-top: 8px;
  font-size: 16px;
}

.helper {
  margin: 20px 0 0;
  padding-top: 16px;
  color: var(--text-muted);
  border-top: 1px solid var(--border-soft);
  font-size: 13px;
  line-height: 1.6;
  text-align: center;
}

.switch {
  margin: 16px 0 0;
  color: var(--text-secondary);
  font-size: 14px;
  text-align: center;
}

.switch a {
  color: var(--color-primary);
  font-weight: 800;
}

@keyframes card-in {
  from {
    opacity: 0;
    transform: translateY(18px) scale(0.98);
  }

  to {
    opacity: 1;
    transform: translateY(0) scale(1);
  }
}

@media (max-width: 560px) {
  .login-card {
    padding: 26px 22px 24px;
  }
}
</style>
