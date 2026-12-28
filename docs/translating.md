# Translating Tegami

You need no programming for this: the words are in files of their own. A translation can be sent as a pull
request, or by mail to <mhatta@mhatta.org>.

## The web interface (router plugin and tegami-mail)

The texts are in `tegami-engine/src/web/lang/`, one file for each language, called after its
[language code](https://www.iana.org/assignments/language-subtag-registry): `en.json`, `ja.json`, and so on
(`pt-BR.json` where the region matters).

1. Copy `en.json` to the file of your language, and translate what stands after each colon. The keys before
   the colon stay as they are.
2. Add a line to `languages.json`: the code, and the name of the language in that language.
3. Run `./gradlew :tegami-engine:test`. It tells you if a text is missing or a place in braces was lost. Without
   Java, leave that to the build on GitHub.

What to know about the texts:

- `{name}`, `{n}` and the like are places that the program fills in. They may stand anywhere in the sentence, but all
  of them must be there.
- `\n` begins a new line.
- A key that ends in `_one`, `_other` and so on is a form for a number. Give those that your language has, as
  [CLDR](https://www.unicode.org/cldr/charts/latest/supplemental/language_plural_rules.html) names them (`_zero`, `_one`,
  `_two`, `_few`, `_many`, `_other`); `_other` is always needed. Japanese has only that one, Polish needs `_one`,
  `_few`, `_many` and `_other`.
- Texts are shown as they are: HTML does nothing.
- A text that says what Tegami does *not* hide or protect is there for the user's safety. Please do not make it
  milder.

The page takes the first language of the browser that there is a file for, or English; the list at the top of the page
changes it. A text that a language lacks is shown in English.

## The Android app

Its texts are Android's string resources: copy `android/app/src/main/res/values/strings.xml` to
`values-CODE/strings.xml` beside it, and leave out the lines with `translatable="false"`. Then add the code to
`android/app/src/main/res/xml/locales_config.xml`, so that Android offers the language in its settings.

## Terms

Please use the same words in both. In Japanese: address is アドレス, router is ルータ, relay is 中継, contacts is 連絡先, to
block is 拒否する.
