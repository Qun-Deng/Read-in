const DB_NAME = 'readin-book-files'
const STORE_NAME = 'files'
const DB_VERSION = 1
const IO_TIMEOUT_MS = 1_500
const MAX_CACHED_BOOKS = 6
const MAX_CACHEABLE_BYTES = 40 * 1024 * 1024

export interface CachedBookFile {
  bookId: number
  fileSize: number
  etag: string | null
  buffer: ArrayBuffer
  savedAt: number
}

function openFileCacheDb(): Promise<IDBDatabase | null> {
  if (typeof indexedDB === 'undefined') return Promise.resolve(null)
  return new Promise((resolve) => {
    const timer = globalThis.setTimeout(() => resolve(null), IO_TIMEOUT_MS)
    try {
      const request = indexedDB.open(DB_NAME, DB_VERSION)
      request.onupgradeneeded = () => {
        const db = request.result
        if (!db.objectStoreNames.contains(STORE_NAME)) {
          db.createObjectStore(STORE_NAME, { keyPath: 'bookId' })
        }
      }
      request.onsuccess = () => {
        globalThis.clearTimeout(timer)
        resolve(request.result)
      }
      request.onerror = () => {
        globalThis.clearTimeout(timer)
        resolve(null)
      }
      request.onblocked = () => {
        globalThis.clearTimeout(timer)
        resolve(null)
      }
    } catch {
      globalThis.clearTimeout(timer)
      resolve(null)
    }
  })
}

export async function loadCachedBookFile(bookId: number): Promise<CachedBookFile | null> {
  const db = await openFileCacheDb()
  if (!db) return null
  return new Promise((resolve) => {
    const timer = globalThis.setTimeout(() => {
      db.close()
      resolve(null)
    }, IO_TIMEOUT_MS)
    try {
      const tx = db.transaction(STORE_NAME, 'readonly')
      const request = tx.objectStore(STORE_NAME).get(bookId)
      request.onsuccess = () => {
        globalThis.clearTimeout(timer)
        const record = request.result as CachedBookFile | undefined
        db.close()
        if (record && record.buffer instanceof ArrayBuffer && record.buffer.byteLength > 0) {
          resolve({ ...record, buffer: record.buffer.slice(0) })
        } else {
          resolve(null)
        }
      }
      request.onerror = () => {
        globalThis.clearTimeout(timer)
        db.close()
        resolve(null)
      }
    } catch {
      globalThis.clearTimeout(timer)
      db.close()
      resolve(null)
    }
  })
}

export async function saveCachedBookFile(entry: Omit<CachedBookFile, 'savedAt'>): Promise<void> {
  if (!(entry.buffer instanceof ArrayBuffer) || entry.buffer.byteLength === 0) return
  if (entry.buffer.byteLength > MAX_CACHEABLE_BYTES) return
  const db = await openFileCacheDb()
  if (!db) return
  return new Promise((resolve) => {
    const timer = globalThis.setTimeout(() => {
      db.close()
      resolve()
    }, IO_TIMEOUT_MS)
    try {
      const tx = db.transaction(STORE_NAME, 'readwrite')
      const store = tx.objectStore(STORE_NAME)
      store.put({
        bookId: entry.bookId,
        fileSize: entry.fileSize,
        etag: entry.etag,
        buffer: entry.buffer.slice(0),
        savedAt: Date.now(),
      } satisfies CachedBookFile)

      // Keep cache bounded to the most recently read MAX_CACHED_BOOKS books.
      const allReq = store.getAll()
      allReq.onsuccess = () => {
        const records = (allReq.result as CachedBookFile[] | undefined) ?? []
        if (records.length > MAX_CACHED_BOOKS) {
          records
            .sort((a, b) => (a.savedAt ?? 0) - (b.savedAt ?? 0))
            .slice(0, records.length - MAX_CACHED_BOOKS)
            .forEach((stale) => store.delete(stale.bookId))
        }
      }

      tx.oncomplete = () => {
        globalThis.clearTimeout(timer)
        db.close()
        resolve()
      }
      tx.onerror = () => {
        globalThis.clearTimeout(timer)
        db.close()
        resolve()
      }
      tx.onabort = () => {
        globalThis.clearTimeout(timer)
        db.close()
        resolve()
      }
    } catch {
      globalThis.clearTimeout(timer)
      db.close()
      resolve()
    }
  })
}
