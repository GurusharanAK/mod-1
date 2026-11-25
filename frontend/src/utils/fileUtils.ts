/**
 * File utility functions for sanitizing download file names and formatting file sizes.
 * Traceability: F-5A1-02, NFR-01
 */

/**
 * Sanitizes a file name for browser downloading, preventing directory traversal
 * and removing illegal control or reserved characters.
 *
 * @param fileName raw file name
 * @returns sanitized safe file name
 */
export function sanitizeDownloadFileName(fileName?: string): string {
  if (!fileName || !fileName.trim()) {
    return 'attachment';
  }

  // Strip path traversal sequences and directory separators
  let clean = fileName
    .replace(/\.\.+/g, '')
    .replace(/[/\\]+/g, '_');

  // Strip ASCII control characters and non-printable characters without triggering no-control-regex
  clean = Array.from(clean)
    .filter((ch) => {
      const code = ch.charCodeAt(0);
      return code >= 32 && code !== 127 && (code < 128 || code > 159);
    })
    .join('');

  clean = clean.replace(/^[_.\s]+|[_.\s]+$/g, '').trim();

  return clean || 'attachment';
}

/**
 * Formats byte size into human-readable representation (B, KB, MB, GB).
 *
 * @param bytes size in bytes
 * @returns formatted string (e.g. "245.2 KB")
 */
export function formatFileSize(bytes?: number): string {
  if (bytes === undefined || bytes === null || isNaN(bytes) || bytes <= 0) {
    return '0 B';
  }
  if (bytes < 1024) {
    return `${bytes} B`;
  }
  if (bytes < 1024 * 1024) {
    return `${(bytes / 1024).toFixed(1)} KB`;
  }
  if (bytes < 1024 * 1024 * 1024) {
    return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  }
  return `${(bytes / (1024 * 1024 * 1024)).toFixed(1)} GB`;
}
