<script setup lang="ts">
import DefaultTheme from 'vitepress/theme'
import { useData } from 'vitepress'
import DsHome from './components/DsHome.vue'

const { Layout } = DefaultTheme
const { frontmatter } = useData()
</script>

<template>
  <Layout>
    <template #home-hero-before>
      <DsHome v-if="frontmatter.layout === 'home'" />
    </template>
  </Layout>
</template>
