const DB_NAME = 'readin-reader-cache'
const STORE_NAME = 'locations'
const DB_VERSION = 1
const IO_TIMEOUT_MS = 2_000

interface CachedLocations {
  locations: string
  tocIndices?: Record<string, number>
}

function openCacheDb(): Promise<IDBDatabase | null> {
  if (typeof indexedDB === 'undefined') return Promise.resolve(null)
  return new Promise((resolve) => {
    const timer = globalThis.setTimeout(() => resolve(null), IO_TIMEOUT_MS)
    try {
      const request = indexedDB.open(DB_NAME, DB_VERSION)
      request.onupgradeneeded = () => {
        const db = request.result
        if (!db.objectStoreNames.contains(STORE_NAME)) {
          db.createObjectStore(STORE_NAME)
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

export async function loadCachedLocations(cacheKey: string): Promise<CachedLocations | null> {
  const db = await openCacheDb()
  if (!db) return null
  return new Promise((resolve) => {
    const timer = globalThis.setTimeout(() => {
      db.close()
      resolve(null)
    }, IO_TIMEOUT_MS)
    try {
      const tx = db.transaction(STORE_NAME, 'readonly')
      const request = tx.objectStore(STORE_NAME).get(cacheKey)
      request.onsuccess = () => {
        globalThis.clearTimeout(timer)
        // Older entries contain only epub.js's serialized 1,000-character locations.
        const result = typeof request.result === 'string' ? { locations: request.result } : request.result
        db.close()
        resolve(typeof result?.locations === 'string' ? result : null)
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

export async function saveCachedLocations(cacheKey: string, value: CachedLocations): Promise<void> {
  const db = await openCacheDb()
  if (!db) return
  return new Promise((resolve) => {
    const timer = globalThis.setTimeout(() => {
      db.close()
      resolve()
    }, IO_TIMEOUT_MS)
    try {
      const tx = db.transaction(STORE_NAME, 'readwrite')
      tx.objectStore(STORE_NAME).put(value, cacheKey)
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
