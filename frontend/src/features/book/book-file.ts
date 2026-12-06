export const MAX_EPUB_BYTES = 20 * 1024 * 1024

export function validateEpubFile(file: File): string | null {
  if (!file.name.toLowerCase().endsWith('.epub')) {
    return '请选择 EPUB 格式的文件'
  }
  if (file.size <= 0) {
    return '文件内容为空'
  }
  if (file.size > MAX_EPUB_BYTES) {
    return 'EPUB 文件不能超过 20MB'
  }
  return null
}
