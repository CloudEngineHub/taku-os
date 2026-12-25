/** Bundled white glyphs and the variant that stays visible on the light card (BUG-0064). */
const DARK_VARIANTS: Record<string, string> = {
  'asset:feed/icons/sparkle-white.svg': 'asset:feed/icons/sparkle-dark.svg',
  'asset:feed/icons/lightning-white.svg': 'asset:feed/icons/lightning-dark.svg',
  'asset:feed/icons/play-white.svg': 'asset:feed/icons/play-dark.svg',
};

/** Only bundled monochrome glyphs have known colours; photos and app artwork are untouched. */
export function readableIconAsset(src: string): string {
  return DARK_VARIANTS[src] ?? src;
}
