<template>
  <main class="auth-layout">
    <div class="sky" aria-hidden="true">
      <div class="stars stars-a" />
      <div class="stars stars-b" />
      <div class="nebula" />
      <div class="orbit" />
    </div>
    <div class="auth-theme">
      <ThemeSwitcher />
    </div>
    <div class="auth-stage">
      <router-view />
    </div>
  </main>
</template>

<script setup lang="ts">
import ThemeSwitcher from '@/components/ThemeSwitcher.vue'
</script>

<style scoped lang="scss">
.auth-layout {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 100vh;
  padding: 92px 20px 44px;
  overflow: hidden;
  background:
    radial-gradient(120% 82% at 50% -12%, color-mix(in srgb, var(--color-primary), #0a1428 62%), transparent 64%),
    radial-gradient(72% 56% at 88% 4%, color-mix(in srgb, var(--color-accent), #0a1428 58%), transparent 58%),
    linear-gradient(165deg, #060e1c 0%, #0a1526 46%, #090f1e 100%);
}

.sky {
  position: absolute;
  inset: 0;
  pointer-events: none;
}

.stars {
  position: absolute;
  inset: -240px;
  background-image: radial-gradient(circle, rgba(255, 255, 255, 0.9) 0 1px, transparent 1.6px);
  background-size: 200px 200px;
  opacity: 0.34;
  will-change: transform;
}

.stars-a {
  animation: drift-a 70s linear infinite;
}

.stars-b {
  background-image: radial-gradient(circle, rgba(255, 255, 255, 0.55) 0 1px, transparent 1.4px);
  background-size: 130px 130px;
  opacity: 0.24;
  animation: drift-b 96s linear infinite;
}

.nebula {
  position: absolute;
  inset: 0;
  background:
    radial-gradient(58% 46% at 20% 26%, color-mix(in srgb, var(--color-primary), transparent 84%), transparent 60%),
    radial-gradient(52% 46% at 82% 74%, color-mix(in srgb, var(--color-accent), transparent 86%), transparent 60%);
  animation: breathe 16s ease-in-out infinite alternate;
  will-change: transform, opacity;
}

.orbit {
  position: absolute;
  top: 50%;
  left: 50%;
  width: 680px;
  height: 680px;
  border: 1px solid color-mix(in srgb, var(--color-primary), transparent 85%);
  border-radius: 50%;
  transform: translate(-50%, -50%) rotateX(66deg) rotateZ(-16deg);
  opacity: 0.4;
  box-shadow: 0 0 90px color-mix(in srgb, var(--color-primary), transparent 92%);
  animation: orbit-float 16s ease-in-out infinite;
}

.auth-theme {
  position: absolute;
  top: 22px;
  right: 26px;
  z-index: 5;
}

.auth-stage {
  position: relative;
  z-index: 2;
  width: min(100%, 440px);
}

@keyframes drift-a {
  from {
    transform: translate3d(0, 0, 0);
  }

  to {
    transform: translate3d(-200px, 200px, 0);
  }
}

@keyframes drift-b {
  from {
    transform: translate3d(0, 0, 0);
  }

  to {
    transform: translate3d(130px, -130px, 0);
  }
}

@keyframes breathe {
  from {
    opacity: 0.7;
    transform: scale(1);
  }

  to {
    opacity: 1;
    transform: scale(1.07);
  }
}

@keyframes orbit-float {
  0%,
  100% {
    opacity: 0.34;
  }

  50% {
    opacity: 0.5;
  }
}

@media (max-width: 560px) {
  .auth-layout {
    padding: 84px 14px 28px;
  }

  .auth-theme {
    top: 14px;
    right: 14px;
  }

  .orbit {
    width: 460px;
    height: 460px;
  }
}
</style>
