export function validateEpubFile(file: File): string | null {
  if (!file.name.toLowerCase().endsWith('.epub')) {
    return '请选择 EPUB 格式的文件'
  }
  if (file.size <= 0) {
    return '文件内容为空'
  }
  return null
}
