<template>
  <RouterView v-slot="{ Component }">
    <component :is="Component" v-if="Component" />
    <main v-else class="grid min-h-screen place-items-center bg-[#FCFBF9] text-sm text-[#7A7770]" role="status">
      正在加载…
    </main>
  </RouterView>
</template>
