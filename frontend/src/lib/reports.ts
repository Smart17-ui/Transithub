/**
 * CSV for spreadsheets (Excel, Google Sheets). Cells with commas, quotes or line breaks
 * are quoted; cells that a spreadsheet would run as a formula (=, +, -, @) are prefixed
 * with an apostrophe so a passenger name can never become a formula (CSV injection).
 * Starts with a byte-order mark so Excel opens it as UTF-8 ("→", "Mazabuka" accents).
 */
export function toCsv(rows: (string | number)[][]): string {
  const cell = (value: string | number) => {
    let text = String(value)
    if (typeof value === 'string' && /^[=+\-@\t\r]/.test(text) && !/^-?\d+(\.\d+)?$/.test(text)) text = `'${text}`
    return /[",\r\n]/.test(text) ? `"${text.replace(/"/g, '""')}"` : text
  }
  return '﻿' + rows.map((row) => row.map(cell).join(',')).join('\r\n') + '\r\n'
}
