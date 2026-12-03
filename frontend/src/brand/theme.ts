import { createTheme, type MantineColorsTuple } from '@mantine/core'

/**
 * TransitHub brand theme, light and dark. Deep navy is the foundation,
 * Electric Teal the signature colour, Warm Amber a small accent (attention
 * and "waiting" states), Sky Blue a supporting colour.
 *
 * Contrast (WCAG): white text on #12B8A6 is only 2.5:1, so teal surfaces
 * carry navy text (6.8:1). `autoContrast` with `black` = navy does this for
 * every filled component automatically, in both colour schemes.
 * Tinted ("light") badges and alerts use shade 9 text in light mode and
 * shade 0 in dark mode (Mantine's defaults), which stay readable in both.
 */

// Shade 6 is the exact brand colour; 8–9 are for text on pale backgrounds.
const teal: MantineColorsTuple = ['#E7FAF7', '#C8F1EB', '#97E4D9', '#62D5C6', '#38C9B7', '#1FC1AE', '#12B8A6', '#0E9C8D', '#0B7A6E', '#075B52']
const navy: MantineColorsTuple = ['#EEF2F8', '#DCE3EE', '#B7C3D8', '#8E9EBC', '#6C7FA2', '#4D6189', '#2E4268', '#1E2E50', '#101C35', '#0B1222']
const amber: MantineColorsTuple = ['#FEF6E8', '#FDEBCB', '#FAD79A', '#F7C266', '#F4B24A', '#F3AB3F', '#F2A93B', '#D58E24', '#A66A12', '#7A4D0A']
const sky: MantineColorsTuple = ['#EAF4FE', '#D3E7FD', '#A7CFFB', '#77B5F8', '#52A2F6', '#4299F5', '#3997F5', '#2280E0', '#1765B4', '#0E4C8A']

/**
 * Dark mode surfaces, built from the brand navy rather than neutral grey.
 * Mantine reads: 0 text, 2 dimmed text, 4 borders, 5 hover, 6 inputs,
 * 7 body (modals, menus), 8–9 deeper layers.
 */
const dark: MantineColorsTuple = ['#E6ECF5', '#C9D3E3', '#A9B6CC', '#7F8FAD', '#2E4066', '#25365A', '#1C2B4A', '#16233F', '#101C35', '#0B1222']

export const theme = createTheme({
  colors: { teal, navy, sky, blue: sky, amber, orange: amber, dark },
  primaryColor: 'teal',
  primaryShade: { light: 6, dark: 6 },
  black: '#101C35',
  white: '#FFFFFF',
  autoContrast: true,
  luminanceThreshold: 0.3,
  // GitHub's open-source typefaces (SIL OFL), self-hosted: Mona Sans for text and numbers, Hubot Sans for headings.
  fontFamily: "'Mona Sans Variable', -apple-system, BlinkMacSystemFont, 'Segoe UI', Helvetica, Arial, sans-serif",
  fontFamilyMonospace: "'JetBrains Mono', ui-monospace, 'Cascadia Mono', Consolas, monospace",
  headings: {
    fontFamily: "'Hubot Sans Variable', 'Mona Sans Variable', -apple-system, BlinkMacSystemFont, 'Segoe UI', Helvetica, Arial, sans-serif",
    fontWeight: '700',
    sizes: {
      h1: { fontSize: 'clamp(2rem, 1.4rem + 2.2vw, 2.75rem)', lineHeight: '1.12' },
      h2: { fontSize: 'clamp(1.6rem, 1.25rem + 1.3vw, 2.125rem)', lineHeight: '1.18' },
      h3: { fontSize: '1.375rem', lineHeight: '1.3' },
      h4: { fontSize: '1.125rem', lineHeight: '1.35' },
    },
  },
  fontSizes: { xs: '0.78rem', sm: '0.875rem', md: '1rem', lg: '1.125rem', xl: '1.3rem' },
  lineHeights: { xs: '1.45', sm: '1.5', md: '1.6', lg: '1.6', xl: '1.5' },
  radius: { xs: '6px', sm: '8px', md: '12px', lg: '18px', xl: '28px' },
  defaultRadius: 'md',
  shadows: {
    xs: '0 1px 2px rgba(16, 28, 53, 0.06)',
    sm: '0 1px 3px rgba(16, 28, 53, 0.06), 0 1px 2px rgba(16, 28, 53, 0.04)',
    md: '0 4px 12px -2px rgba(16, 28, 53, 0.08), 0 2px 4px -2px rgba(16, 28, 53, 0.05)',
    lg: '0 12px 32px -8px rgba(16, 28, 53, 0.14), 0 4px 8px -4px rgba(16, 28, 53, 0.06)',
    xl: '0 24px 56px -12px rgba(16, 28, 53, 0.22)',
  },
  cursorType: 'pointer',
  respectReducedMotion: true,
  components: {
    Button: { defaultProps: { fw: 600, radius: 'xl' } },
    ActionIcon: { defaultProps: { radius: 'xl' } },
    Paper: { defaultProps: { radius: 'lg' } },
    Card: { defaultProps: { radius: 'lg' } },
    Badge: { defaultProps: { radius: 'sm', fw: 600 } },
    TextInput: { defaultProps: { radius: 'md' } },
    PasswordInput: { defaultProps: { radius: 'md' } },
    NumberInput: { defaultProps: { radius: 'md' } },
    Select: { defaultProps: { radius: 'md' } },
    Autocomplete: { defaultProps: { radius: 'md' } },
    Textarea: { defaultProps: { radius: 'md' } },
    SegmentedControl: { defaultProps: { radius: 'xl' } },
    Modal: { defaultProps: { radius: 'lg', centered: true, overlayProps: { backgroundOpacity: 0.45, blur: 3 }, transitionProps: { transition: 'pop', duration: 180 } } },
    Menu: { defaultProps: { radius: 'md', shadow: 'lg', transitionProps: { transition: 'pop-top-right', duration: 140 } } },
    Popover: { defaultProps: { radius: 'md', shadow: 'lg' } },
    Tooltip: { defaultProps: { radius: 'sm', openDelay: 250 } },
    Alert: { defaultProps: { radius: 'md' } },
    Tabs: { defaultProps: { radius: 'md' } },
  },
})
