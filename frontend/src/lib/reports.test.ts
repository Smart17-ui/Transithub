import { describe, expect, it } from 'vitest'
import { toCsv } from './reports'

describe('toCsv', () => {
  it('writes rows with a UTF-8 marker and Windows line endings', () => {
    expect(toCsv([['Route', 'Tickets'], ['Lusaka-Livingstone', 12]])).toBe('﻿Route,Tickets\r\nLusaka-Livingstone,12\r\n')
  })

  it('quotes commas, quotes and line breaks', () => {
    expect(toCsv([['Plot 12, Cairo Road', 'He said "hi"', 'two\nlines']]))
      .toBe('﻿"Plot 12, Cairo Road","He said ""hi""","two\nlines"\r\n')
  })

  it('never lets a cell become a spreadsheet formula', () => {
    expect(toCsv([['=HYPERLINK("x")', '+260977', '-2+3', '@SUM(A1)']]))
      .toBe('﻿"\'=HYPERLINK(""x"")",\'+260977,\'-2+3,\'@SUM(A1)\r\n')
  })

  it('leaves numbers alone, including negative amounts', () => {
    expect(toCsv([[-10, 250, '-5.00']])).toBe('﻿-10,250,-5.00\r\n')
  })
})
