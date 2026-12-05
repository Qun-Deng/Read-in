import { computed, type Ref } from 'vue'
import { useQuery } from '@tanstack/vue-query'

import { bookApi } from './book-api'
import type { Book, BookDetailState } from './types'

const ACTIVE_PARSE_STATUSES = new Set(['PENDING', 'PARSING', 'INDEXING'])

export function useBookDetails(books: Ref<Book[]>) {
  const bookIds = computed(() => books.value.map((book) => book.id))

  return useQuery({
    queryKey: computed(() => ['book-details', ...bookIds.value]),
    queryFn: async (): Promise<Record<number, BookDetailState>> => {
      const entries = await Promise.all(
        bookIds.value.map(async (bookId) => {
          const [parseResult, progressResult] = await Promise.allSettled([
            bookApi.parseStatus(bookId),
            bookApi.progress(bookId),
          ])
          return [
            bookId,
            {
              parse: parseResult.status === 'fulfilled' ? parseResult.value : null,
              progress: progressResult.status === 'fulfilled' ? progressResult.value : null,
            },
          ] as const
        }),
      )
      return Object.fromEntries(entries)
    },
    enabled: computed(() => bookIds.value.length > 0),
    refetchInterval: (query) => {
      const details = query.state.data as Record<number, BookDetailState> | undefined
      if (!details) {
        return false
      }
      const hasActiveParse = Object.values(details).some(
        (detail) => detail.parse && ACTIVE_PARSE_STATUSES.has(detail.parse.status),
      )
      return hasActiveParse ? 3_000 : false
    },
    refetchIntervalInBackground: false,
  })
}
