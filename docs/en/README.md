# Fasih for Android user guide

Fasih is a text-to-speech engine for Android. It runs the voices of Riad Assoum's [Fasih](https://github.com/riadassoum/Fasih) project and is developed by the [Planet Blind Tech](https://github.com/PlanetBlindTech) team. It grew out of our earlier app, [RHVoice Arabic](https://github.com/PlanetBlindTech/rhvoice-arabic). This guide explains everything in the app: the voices and how to manage them, the settings, how text is read, the dictionary, updates, and solutions to common problems.

You can also watch the [video tutorial of the app on YouTube](https://youtu.be/DQAPEc34_gU) (in Arabic).

---

## Contents

1. [What is Fasih](#1-what-is-fasih)
2. [Getting started](#2-getting-started)
3. [Voices](#3-voices)
4. [Managing voices](#4-managing-voices)
5. [Settings](#5-settings)
6. [Reading Arabic text](#6-reading-arabic-text)
7. [Mixed text and other languages](#7-mixed-text-and-other-languages)
8. [Pronunciation dictionary](#8-pronunciation-dictionary)
9. [Updates](#9-updates)
10. [Frequently asked questions and troubleshooting](#10-frequently-asked-questions-and-troubleshooting)
11. [Known limits](#11-known-limits)
12. [Credits and contact](#12-credits-and-contact)

---

## 1. What is Fasih

Fasih is a system-wide speech engine, so any app that uses Android's text-to-speech service can speak with it: screen readers such as TalkBack and Jieshuo, book-reading apps, automatic language-switching apps and others.

What sets it apart:

- **Automatic diacritization** of Arabic text before it is spoken, keeping any diacritics you type yourself.
- **Two types of Arabic voices:** standard voices, and Fasih voices in two qualities, Compact and Premium.
- **Bilingual reading:** the Arabic voice reads the Arabic part and a secondary voice reads the part written in another language, within the same sentence.
- **Careful processing of Arabic text:** numbers, dates, times, currencies, units, durations, phone numbers, symbols, punctuation and lone letters.
- **It reads what you wrote:** it expands numbers, symbols and abbreviations, but never corrects your words.
- **It works offline:** all speech is produced on the phone. The internet is used only to download voices and app updates.

---

## 2. Getting started

### Requirements

- Android 5.0 or later.
- A phone with an ARM processor, 32-bit or 64-bit.

### Download and installation

1. Download the latest version from the [Releases page](https://github.com/PlanetBlindTech/Fasih-Android/releases).
2. Install the file like any other app.
3. Choose Fasih as the preferred engine in your phone's text-to-speech settings. The **Go to Text-to-Speech settings** button at the top of the app's Settings screen takes you there directly.

If you prefer to watch, the [video tutorial on YouTube](https://youtu.be/DQAPEc34_gU) (in Arabic) takes you through the whole app.

### Included voices

The app comes with two voices ready to use, with nothing to download:

- **Zayd (Compact):** the Arabic voice.
- **BDL:** the English voice, used as the secondary voice for Latin text.

You can download all other voices from **Manage voices**.

### The main screen

The main screen contains:

- **The "Type text here..." box:** type any text in it to try the voices.
- **Select Primary Voice:** the Arabic voice that reads Arabic text.
- **Select Secondary Voice:** the voice that reads text written in another language.
- **The Listen button:** reads the text you typed, and turns into **Stop** while it reads. The button does not work when the text box is empty.

From the options menu at the top of the screen you reach: **Settings**, **Manage voices**, **Dictionary**, **Check for updates** and **About**.

---

## 3. Voices

The voice catalog has 118 voices in 26 languages, of two types. In none of them does a neural network generate the sound: the only neural part of Fasih is the diacritization of Arabic text.

The voices our team trained (Zayd, Aseel, Reem, Aisha and Adam) are described in [Voices trained by Planet Blind Tech](voices.md).

### Standard RHVoice voices

Statistical voices built with the standard RHVoice architecture. They are small and very fast.

- **Arabic:** Zayd (Compact), Planet Blind Tech's voice, included in the app.
- **Other languages:** 72 voices in 25 languages from the official RHVoice project, such as BDL and SLT in English, plus the English voice Jenny (see [Voices from other sources](#voices-from-other-sources)). Any of them can be used as the secondary voice.

### Fasih voices

Voices built with Riad Assoum's Fasih architecture, in two qualities: 39 Arabic voices, four English voices and a French voice.

#### Compact

Voices trained with the Fasih architecture, Riad Assoum's modified version of RHVoice: statistical models voiced by the WORLD vocoder, for a clearer sound. They are small (about 5 to 45 MB) and fast.

- **Arabic (27 voices):** Aisha, Amani, Amjad, Aseel, Bassel, Faris, Hadi, Haytham, Huda, Jameel, Jameela, Jamal, Jana, Karim, Lamees, Leen, Murad, Nabil, Nour, Rana, Rawan, Reem, Riad, Rima, Sami, Samar and Shahrazad.
- **English:** Evan and Adam.
- **French:** Elise.

Only Fasih Compact voices support the **Advanced settings** (see [Settings](#5-settings)).

#### Premium

Unit-selection voices. Instead of being generated by a model, speech is assembled from pieces of the source recordings themselves, chosen and joined unit by unit. They sound closest to the original speaker, at the cost of a larger download (about 82 to 388 MB).

- **Arabic (12 voices):** Amani, Aseel, Haytham, Jamal, Jameel, Jameela, Jana, Leen, Murad, Rawan, Samar and Zayd.
- **English:** Adam, and Linda (see [Voices from other sources](#voices-from-other-sources)).

### Voices from other sources

Voices that were not trained by our team or by Riad Assoum, and are not published by the official RHVoice project:

- **Jenny (English):** a standard RHVoice voice, taken from [its add-on](https://nvda.ru/nvda-rhvoice) in the Russian NVDA add-on store, [nvda.ru](https://nvda.ru). The add-on names its author only as contributors to the RHVoice project.
- **Linda (Premium, English):** a Premium voice trained by the jff team on [LJ Speech](https://keithito.com/LJ-Speech-Dataset/), a public-domain reading by Linda Johnson for LibriVox. Hosted in [our voices release](https://github.com/PlanetBlindTech/Fasih-Android/releases/tag/voices).

### How to choose

- **For speed and small size:** Fasih Compact voices or Zayd (Compact). They suit fast navigation with a screen reader.
- **For the most human-sounding voice:** Fasih Premium voices. They suit long reading, but they need more storage and can take a moment to start speaking the first time.
- **For English, French or other text:** choose a voice of that language as the secondary voice.

Listen to a sample of each voice in **Manage voices** before you download it. The sources and training of each Arabic voice are described in the [Fasih documentation](https://github.com/riadassoum/Fasih/blob/main/docs/ar/02-voices.md).

---

## 4. Managing voices

Open **Manage voices** from the options menu.

### Choosing a language

The list of languages appears first. Choose a language to see its voices.

### The voice list

Each voice is shown with its name and its state: not downloaded, downloaded, downloaded with an update available, or downloading with its percentage.

- **To download a voice:** tap it.
- **To update a voice that has an update available:** tap it as well.
- **For the other options:** long-press the voice, or use your screen reader's actions menu. The options available for that voice appear:
  - **Listen to sample:** plays a short sample, which the same option can stop.
  - **Use voice:** makes the installed voice the default voice of its language right away.
  - **Update voice.**
  - **Delete.**
  - **Cancel download**, while downloading.

### Filtering voices

The **Filter voices** button shows: All, Downloaded voices, Voices not downloaded, Female voices, Male voices, Compact voices or Premium voices.

### While downloading

- A window shows the percentage and the downloaded MB out of the total size.
- You can press **Download in background** to keep using the app; progress is shown in a notification.
- You can download several voices; the next ones wait their turn.
- Each file is checked for integrity after it is downloaded, and free storage is checked before it is installed. If there is not enough storage, the app tells you about how much is needed.

### Note

The only installed Arabic voice cannot be deleted, because the engine needs at least one Arabic voice.

---

## 5. Settings

Open **Settings** from the options menu. At the top is the **Go to Text-to-Speech settings** button, followed by the settings sections.

### General Settings

If you turn on **Use separate settings for secondary voice**, this section is renamed **Primary Voice Settings** and applies to the Arabic voice only.

- **Allow screen readers to control speech rate and pitch** (on by default): your screen reader controls the speed and pitch of speech. While it is on, the speed and pitch sliders are hidden here.
- **Speed** and **Pitch:** shown when the previous option is off.
- **Volume.**
- **High-pass filter:** reduces the boominess of voices to make them clearer and more consistent with other engines. Raise the slider to turn it on, and set it to 0 to turn it off (0 by default). Set too high, it can reduce the quality of some voices.
- **Punctuation level:** None, Some (default), Most or All. See the details in [Reading Arabic text](#punctuation-and-symbols).
- **Advanced settings:** shown only when the selected voice is a Fasih Compact voice:
  - **Clarity.**
  - **Breathiness:** Natural (recommended), Less, Low or Very low.
  - **Modulation postfilter:** restores part of the voice's natural movement, so voices sound livelier and less muffled. Turn it off to hear the voices as trained.
  - **Consonant sound repair:** only for the voices that include it. It reduces the breathy bursts on letters such as ق ط ش, and can make the voice sound slightly muffled.
- **Use bilingual speech (experimental)** (on by default): see [Mixed text](#7-mixed-text-and-other-languages).
- **Use separate settings for secondary voice:** gives the secondary voice its own settings.
- **Read emojis using the TTS engine** (on by default): the engine reads emojis by their names. To stop them being read completely, turn this option off and turn emoji reading off in your screen reader's settings too.
- **Use voices in 48 kHz:** may not work with all voices.
- **Amplify volume:** makes the voice louder, and may reduce quality.
- **Check for updates automatically** (on by default).

### Secondary Voice Settings

This section appears when **Use separate settings for secondary voice** is on. It gives the secondary voice its own settings: allowing screen readers to control speech rate and pitch, speed, pitch, volume, high-pass filter, punctuation level, advanced settings, 48 kHz voices and volume amplification.

### Voice Customization Settings

- **Preferred voice for reading numbers:** **Read according to text context** (default), or any installed voice you choose to always read numbers.
- **Preferred voice for reading emojis:** works the same way. For it to work, set your screen reader to pass emojis to the engine instead of reading them from its own dictionaries.

### Text Preprocessing Settings

- **Automatically diacritize Arabic text before speech** (on by default).
- **Select Diacritization Model:** shown when diacritization is on.
  - **Rawi** (the default): the Rawi model by TigreGotico.
  - **Barq:** Planet Blind Tech's model, faster and lighter.
- **Sukoon at sentence endings** (on by default): shown when diacritization is on. It puts a sukoon on the last letter of a sentence, and leaves ta marbuta without a vowel while keeping the vowel before it.
- **Phone number reading:** Digit by digit (default), In pairs, Following the number's grouping, or As regular numbers.

---

## 6. Reading Arabic text

### The principle

Fasih reads what you wrote. It expands numbers, symbols and well-known abbreviations, but never corrects your words. For example, «2 ساعة» is read exactly as written.

### Diacritization

- Text is diacritized automatically before it is spoken, and any diacritics you typed yourself are kept.
- If a word is diacritized wrongly, type its diacritics yourself, or add it to the [pronunciation dictionary](#8-pronunciation-dictionary).
- A single word without context is harder to diacritize than a whole sentence.

### Numbers, dates, times and currencies

- Numbers, dates, times, currencies and percentages are read in Arabic.
- Decimals are read with «فاصلة»; version numbers such as 2.5.1 keep «نقطة».
- Data units such as ك.ب، م.ب، غ.ب and ت.ب are read in full.
- Durations such as «3 س 16 د 27 ث» and «03:16:27» are read as hours, minutes and seconds.
- Number words from 3 upwards agree in gender with the noun after them: «3 ساعات» is read «ثلاث ساعات».

### Phone numbers

Phone numbers are read the way you chose under **Phone number reading**: digit by digit, in pairs, following the number's grouping, or as regular numbers.

### Lone letters

Any Arabic letter that stands on its own is read by its name, just as when exploring the keyboard. This includes what screen readers send while typing and deleting, such as «ل، تمّ حذف», which is read «لام، تمّ حذف».

The letter is left as written in these cases, so that ordinary text is not affected:

- **The conjunctions «و» and «ف» before a word:** «أحمد و محمد».
- **A letter next to a number:** «2024 م», «10 ص», «3 س 16 د».
- **Abbreviations with a dot:** «د. محمد», «ق.م», «ص.ب».
- **Prefixes written with tatweel before their word:** «لـ أحمد».
- **A letter with a diacritic:** «لَ».

### Punctuation and symbols

Which symbols are read depends on the **Punctuation level** setting:

- **None:** no symbol is named, and a mention (@) or hashtag (#) is read as its word only.
- **Some (default):** symbols such as # @ & * + = / are named; punctuation only pauses.
- **Most:** brackets, quotation marks and dashes are named too.
- **All:** sentence punctuation is named as well, and still pauses.

At every level:

- Links, e-mail addresses, phone numbers, and symbols between digits (dates, times, arithmetic) are left to their own processing.
- A symbol attached to a word is read in that word's language: «@ahmed» in English, «#رمضان_كريم» in Arabic.
- A symbol that is the whole message is always read by its name, such as the ellipsis «...».

### Emojis

Emojis are read by their Arabic names (about 4,000) when **Read emojis using the TTS engine** is on. Your screen reader must pass them to the engine as they are, not turn them into descriptions itself.

### Decorated text and invisible characters

- Names and text written in decorated Unicode letters are read as normal text.
- Invisible characters (direction marks, the zero-width non-joiner, the zero-width space...) are removed inside text, and read by their names when they come alone.

### The built-in dictionary

Fasih comes with a built-in pronunciation dictionary of about 1,800 entries that corrects common words and names. You can add your own words in the [pronunciation dictionary](#8-pronunciation-dictionary).

---

## 7. Mixed text and other languages

### Bilingual reading

When **Use bilingual speech** is on, text is split by script:

- The Arabic voice reads the Arabic part.
- The secondary voice reads the Latin part.
- Speech moves between them within the same sentence, without a pause.

The secondary voice is BDL by default; you can choose any installed voice under **Select Secondary Voice** on the main screen.

### Numbers next to Latin text

- A number just before a Latin word goes to the secondary voice with it, as in «5 PM» and «1.4 GB».
- Other numbers are read in the language of the text around them.
- You can change this with **Preferred voice for reading numbers**.

### Language rules for English, French, Spanish and Brazilian Portuguese

Voices of these languages read correctly what their engines used to drop, spell out or misread:

- units, currencies, percentages, durations, times and dates;
- ordinals, decimals and large numbers;
- titles and common abbreviations, such as Dr., Mr., Sr., M., Mme and etc.;
- arithmetic signs.

Voices of other languages read numbers and abbreviations the way their RHVoice voices do.

### Automatic language-switching apps

When another app asks for a non-Arabic voice, as automatic language switchers do, that voice reads the whole text with its own processing, and your dictionary still applies.

### Compatibility with screen readers

- Fasih accepts requests in any language, so screen readers do not reject it whatever the phone's language.
- Each installed voice is listed once, under its own language.

---

## 8. Pronunciation dictionary

Open **Dictionary** from the options menu to set how any word or phrase is pronounced.

### Adding an entry

1. Press **Add**.
2. In **Original phrase**, type the word or phrase as it is written.
3. In **Replacement**, type how it should be pronounced.
4. Save.

An entry is not accepted if a field is empty, if the replacement is identical to the original phrase, or if the phrase is already in the dictionary.

### How the dictionary matches text

- **Matching:** an entry matches whole words only, never part of a longer word. Latin entries ignore letter case.
- **An original phrase written without diacritics:** matches the word however it is diacritized in the text, or stretched with tatweel.
- **An original phrase written with diacritics:** matches only that diacritization.
- **A diacritized replacement:** is spoken exactly as you wrote it.
- **A replacement without diacritics:** is diacritized like the rest of the text.

Tip: diacritize the replacement as much as you need to be sure of the pronunciation you want.

### Managing the dictionary

- **Search:** search your entries in the **Search…** field.
- **Edit and delete:** each entry has **Edit** and **Delete**.
- **Delete All:** deletes all entries after you confirm.
- **Export Dictionary:** saves your dictionary to a file, to keep a copy or move it to another phone.
- **Import Dictionary:** adds the entries of a previously exported dictionary file, skipping those you already have.

---

## 9. Updates

### Automatic checks

When **Check for updates automatically** is on, the app looks for a new version once a day when it is opened. If it finds one, a window shows the version number and **What's new:**, with three buttons:

- **Download update.**
- **Cancel:** reminds you again next time.
- **Ignore this update:** never reminds you of this version again.

### Manual checks

Choose **Check for updates** from the options menu. If you have the latest version, the message "You are using the latest version." appears; otherwise the update window appears with two buttons: **Download update** and **Cancel**.

### Installation

- The download window shows the percentage and a **Cancel** button.
- After the download, the file's size and checksum (SHA-256) are verified.
- The app then opens the system package installer directly.
- The first time, Android may ask you to allow the app to install updates.

---

## 10. Frequently asked questions and troubleshooting

**I have a question or a problem that is not covered here.**
Write to our [technical support account on Telegram](https://t.me/PlanetBlindTech).

**A word is pronounced wrongly. What can I do?**
Type its diacritics yourself, or add it to the pronunciation dictionary with a diacritized replacement.

**My screen reader does not change the speech rate.**
Make sure **Allow screen readers to control speech rate and pitch** is on in the General Settings.

**Emojis are not read, are read twice, or are read in another language.**
Turn on **Read emojis using the TTS engine**, and set your screen reader to pass emojis to the engine instead of reading them from its own dictionaries.

**English text is read by the Arabic voice.**
Make sure **Use bilingual speech** is on, and that an installed secondary voice is selected on the main screen.

**A Premium voice is slow on its first sentence.**
This is normal the first time it is loaded, because of its large size. After that it responds quickly.

**I hear no sound, or distortion, after turning on 48 kHz.**
Turn off **Use voices in 48 kHz**. This option may not work with all voices.

**The voice sounds distorted or harsh.**
Turn off **Amplify volume**, or lower the **High-pass filter**.

**I cannot delete an Arabic voice.**
The only installed Arabic voice cannot be deleted. Download another Arabic voice first, then delete it.

**A voice failed to install because there is not enough storage.**
Free the amount of storage the app mentions, then try again.

**The window "An error occurred in the Fasih app" appeared.**
An error occurred; the app recorded it and copied its report to the clipboard. Send it to us so we can fix it, with one of two buttons, both of which write the report out for you:
- **Send by email:** opens your email app with the message ready.
- **Support on Telegram:** opens a chat with our support account with the message already typed.

Either way you press send yourself, and you can write at the top of the message what you were doing when the error occurred. If the error happens while you are in another app, a notification with the same title appears, and tapping it opens the window. The window shows only once for each error.

---

## 11. Known limits

- **Diacritization can be wrong,** most often on a single word read without context, for example when moving word by word.
- **Bilingual reading is still experimental.**
- **Premium voices are large,** and can take a moment to start speaking the first time they are loaded.
- **Some sound options don't suit every voice:** 48 kHz output may not work with all voices, and volume amplification may reduce quality.
- **Advanced settings apply only to Fasih Compact voices,** and consonant sound repair only to the voices that include it.
- **Language rules cover only English, French, Spanish and Brazilian Portuguese.**

---

## 12. Credits and contact

### Credits

- **[Riad Assoum](https://github.com/riadassoum):** developer of the Fasih project, who made its voices, its Arabic language rules and its engine changes, and released them as open source.
- **[Olga Yakovleva](https://github.com/Olga-Yakovleva) and the contributors to [RHVoice](https://github.com/RHVoice/RHVoice):** the engine Fasih is built on.
- **[Jarbas](https://github.com/JarbasAl) of [TigreGotico](https://huggingface.co/TigreGotico):** for the Rawi diacritization model.
- **[mush42](https://github.com/mush42):** for making [mantoq](https://github.com/mush42/mantoq) available. The phoneme set that Zayd's Arabic rules rely on is taken from it.
- **Mr. Aseel Bashir:** for allowing us to use his voice to train the Aseel voice.
- **The app's testers:** for trying it on many phones and Android versions.

### Contact us

From the **About** screen, or directly:

- [App repository on GitHub](https://github.com/PlanetBlindTech/Fasih-Android)
- [Our YouTube channel](https://youtube.com/@planetblindtech?si=PLR4cp13TihMeBNH)
- [Our Telegram channel](https://t.me/mohammad_loay222)
- [Technical support account on Telegram](https://t.me/PlanetBlindTech): for any question or problem with the app.
- [Email](mailto:planetblindtec@gmail.com)

If you want to contribute to the project, with code, translations, pronunciation fixes or anything else, see the [contributing guide](../../CONTRIBUTING.md).
