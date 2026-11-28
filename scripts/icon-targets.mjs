/*
 * Die PNG-Icon-Ziele, geteilt von scripts/render-icons.mjs (rendert sie) und
 * scripts/check-icon-pngs.mjs (CI-Guard: existieren + richtige Kantenlänge, #637).
 */
/** [SVG-Quelle, Zielpfad, Kantenlänge in px] */
export const TARGETS = [
  // — Web / PWA —
  ['favicon.svg', 'web/public/favicon-16.png', 16],
  ['favicon.svg', 'web/public/favicon-32.png', 32],
  ['app-icon.svg', 'web/public/icon-192.png', 192],
  ['app-icon.svg', 'web/public/icon-512.png', 512],
  ['app-icon-maskable.svg', 'web/public/maskable-192.png', 192],
  ['app-icon-maskable.svg', 'web/public/maskable-512.png', 512],
  // iOS maskiert das Apple-Touch-Icon selbst und füllt Transparenz schwarz auf —
  // deshalb bewusst die randlose Variante, nicht die schon gerundete Kachel.
  ['app-icon-maskable.svg', 'web/public/apple-touch-icon.png', 180],
  // — Android Legacy-Launcher-PNGs (API < 26; ab 26 zieht mipmap-anydpi-v26/ic_launcher.xml).
  //   ic_launcher_round ist absichtlich byte-identisch zu ic_launcher (Bestand seit #241).
  ...['mdpi:48', 'hdpi:72', 'xhdpi:96', 'xxhdpi:144', 'xxxhdpi:192'].flatMap((d) => {
    const [dpi, size] = d.split(':')
    return [
      ['app-icon.svg', `android/app/src/main/res/mipmap-${dpi}/ic_launcher.png`, Number(size)],
      ['app-icon.svg', `android/app/src/main/res/mipmap-${dpi}/ic_launcher_round.png`, Number(size)],
    ]
  }),
]
