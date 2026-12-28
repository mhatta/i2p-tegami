// I2P-Tegami web interface. Copyright (C) 2026 Masayuki Hatta. GPL-3.0-or-later.
//
// The language of the page. lang/languages.json names the languages by their code, each in its own words, and
// lang/CODE.json holds the texts of one: {"key": "text with {places}"}. To add a language, add its file and its
// line; no program has to be changed (docs/translating.md). What a language lacks is shown in English.
//
// A text that depends on a number {n} has a key for each form the language has, as Intl.PluralRules names them:
// key_one, key_few, ..., key_other. Texts are only ever set with textContent: there is no markup in them.
'use strict';

const language = { code: 'en', names: { en: 'English' }, texts: {}, english: {} };
const LANGUAGE = 'tegami-language';

async function languageFile(name) {
  const r = await fetch('lang/' + name + '.json');
  if (!r.ok) throw new Error('HTTP ' + r.status);
  return r.json();
}

/** The language chosen in this browser; null if none was, or the browser keeps nothing. */
function chosenLanguage(code) {
  try {
    if (code) localStorage.setItem(LANGUAGE, code);
    return localStorage.getItem(LANGUAGE);
  } catch (e) {
    return null;
  }
}

/** The first of the wanted languages (such as "ja-JP") that there is, or English. */
function bestLanguage(wanted, there) {
  for (const w of wanted) {
    const l = w.toLowerCase();
    const base = l.split('-')[0];
    const found = there.find((c) => c.toLowerCase() === l) || there.find((c) => c.toLowerCase() === base)
      || there.find((c) => c.toLowerCase().split('-')[0] === base);
    if (found) return found;
  }
  return 'en';
}

async function setLanguage(code) {
  language.texts = code === 'en' ? language.english : await languageFile(code);
  language.code = code;
  document.documentElement.lang = code;
  for (const e of document.querySelectorAll('[data-t]')) e.textContent = t(e.dataset.t);
  for (const e of document.querySelectorAll('[data-t-placeholder]')) e.placeholder = t(e.dataset.tPlaceholder);
}

/** Loads the texts; to be done before anything is shown. */
async function startLanguage() {
  language.english = await languageFile('en');
  language.names = await languageFile('languages');
  const there = Object.keys(language.names);
  const chosen = chosenLanguage();
  try {
    await setLanguage(there.includes(chosen) ? chosen : bestLanguage(navigator.languages || [navigator.language], there));
  } catch (e) {
    await setLanguage('en');
  }
}

/** For dates and numbers: as the browser writes them where it has the language shown, such as "en-GB" for "en". */
function locale() {
  const base = language.code.split('-')[0];
  return (navigator.languages || []).find((l) => l.split('-')[0] === base) || language.code;
}

/** Whether there is a text for the key. */
function hasText(key) {
  return key in language.english || key + '_other' in language.english;
}

function pattern(key, args) {
  for (const [texts, code] of [[language.texts, language.code], [language.english, 'en']]) {
    if (args && typeof args.n === 'number') {
      const form = texts[key + '_' + new Intl.PluralRules(code).select(args.n)] ?? texts[key + '_other'];
      if (form !== undefined) return form;
    }
    if (texts[key] !== undefined) return texts[key];
  }
  return key;
}

/** The text for a key, in parts, with what args says in its places: strings, numbers or nodes. */
function parts(key, args) {
  return pattern(key, args).split(/\{(\w+)\}/).map((s, i) => {
    if (i % 2 === 0) return s;
    const v = args ? args[s] : undefined;
    return typeof v === 'number' ? v.toLocaleString(locale()) : v ?? '';
  });
}

/** The text for a key, with the values of args in its places. */
function t(key, args) {
  return parts(key, args).join('');
}
