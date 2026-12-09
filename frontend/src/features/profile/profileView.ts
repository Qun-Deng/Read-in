import type {
  ProfileEvidence,
  ProfileEvidenceType,
  ProfileFacetType,
  ProfileStance,
} from './profileApi'
import type { RouteLocationRaw } from 'vue-router'

export const FACET_TYPE_LABELS: Record<ProfileFacetType, string> = {
  TOPIC: '主题',
  GENRE: '类型',
  AUTHOR: '作者',
  LANGUAGE: '语言',
  GOAL: '目标',
  READING_WINDOW: '阅读时段',
  SESSION_LENGTH: '单次时长',
  ENGAGEMENT: '投入方式',
  REFLECTION_STYLE: '思考风格',
}

export const STANCE_LABELS: Record<ProfileStance, string> = {
  LIKE: '喜欢',
  DISLIKE: '避开',
  NEUTRAL: '中性',
}

export const EVIDENCE_TYPE_LABELS: Record<ProfileEvidenceType, string> = {
  READING_SESSION: '阅读记录',
  BOOK: '书目',
  NOTE: '笔记',
  SAVED_ECHO: '互文关联',
}

export function confidencePercent(confidence: number | null): number | null {
  if (confidence === null || !Number.isFinite(confidence)) return null
  return Math.min(100, Math.max(0, Math.round(confidence * 100)))
}

export function formatProfileDate(value: string | null): string {
  if (!value) return '尚未更新'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return ''
  return new Intl.DateTimeFormat('zh-CN', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).format(date)
}

export function evidenceTarget(evidence: ProfileEvidence): RouteLocationRaw | null {
  if (evidence.type === 'BOOK') {
    return evidence.bookId
      ? { name: 'reader', params: { bookId: evidence.bookId } }
      : null
  }
  if (evidence.type === 'READING_SESSION') return { name: 'progress', query: { tab: 'stats' } }
  if (evidence.type === 'NOTE') return evidence.bookId ? { name: 'book', params: { bookId: evidence.bookId } } : null
  if (evidence.type === 'SAVED_ECHO') return { name: 'progress', query: { tab: 'graph' } }
  return null
}
