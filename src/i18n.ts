/** Interface language: English is the base, Turkish is the second language. */
let turkish = false;

/** For dates and times, e.g. `toLocaleDateString(locale)`. */
export let locale = "en-GB";

/** Must run before the screens are loaded (see main.tsx): some texts are built only once. */
export function setLanguage(lang: string): void {
  turkish = lang === "tr";
  locale = turkish ? "tr-TR" : "en-GB";
  document.documentElement.lang = turkish ? "tr" : "en";
}

/** Returns the text in the current language. */
export function tx(en: string, tr: string): string {
  return turkish ? tr : en;
}

/** 65% in English, %65 in Turkish. */
export function percent(n: number): string {
  return tx(`${Math.round(n)}%`, `%${Math.round(n)}`);
}
