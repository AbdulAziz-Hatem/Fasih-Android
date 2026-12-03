/* Copyright (C) 2013, 2014, 2016, 2019  Olga Yakovleva <yakovleva.o.v@gmail.com> */

/* This program is free software: you can redistribute it and/or modify */
/* it under the terms of the GNU Lesser General Public License as published by */
/* the Free Software Foundation, either version 2.1 of the License, or */
/* (at your option) any later version. */

/* This program is distributed in the hope that it will be useful, */
/* but WITHOUT ANY WARRANTY; without even the implied warranty of */
/* MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the */
/* GNU Lesser General Public License for more details. */

/* You should have received a copy of the GNU Lesser General Public License */
/* along with this program.  If not, see <https://www.gnu.org/licenses/>. */

package org.pbt.fasih;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.util.Log;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Locale;

public final class CheckTTSData extends Activity {
    private static final String TAG = "RHVoiceCheckDataActivity";

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (BuildConfig.DEBUG)
            Log.v(TAG, "checking data");

        ArrayList<String> notInstalledLanguages = new ArrayList<>();
        // Every entry must be "lang[-COUNTRY]" with codes Android can turn into ISO-3 codes. The system
        // TTS settings screen leaves an empty slot for any entry it cannot parse (ar-001, tags with
        // script or -u- extensions such as ar-EG-u-nu-latn) and then crashes on that slot.
        LinkedHashSet<String> available = new LinkedHashSet<>();
        addIfValid(available, "ara", "");
        addIfValid(available, "ara", "EGY");
        addIfValid(available, "ara", "SAU");

        // The engine also answers for the device language, so screen readers that ask for it
        // keep working.
        Locale locale = Locale.getDefault();
        String language = FasihCache.safeIso3Language(locale);
        addIfValid(available, language, "");
        addIfValid(available, language, iso3CountryOrEmpty(locale));
        ArrayList<String> installedLanguages = new ArrayList<>(available);

        Intent resultIntent = new Intent();
        resultIntent.putStringArrayListExtra(TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES, installedLanguages);
        resultIntent.putStringArrayListExtra(TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES, notInstalledLanguages);
        setResult(TextToSpeech.Engine.CHECK_VOICE_DATA_PASS, resultIntent);
        finish();
    }

    private static String iso3CountryOrEmpty(Locale locale) {
        try {
            return locale.getISO3Country();
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** Adds "lang" or "lang-COUNTRY" only when Android's own locale parser accepts it. */
    private static void addIfValid(LinkedHashSet<String> out, String iso3Language, String iso3Country) {
        if (iso3Language == null || iso3Language.isEmpty()) {
            return;
        }
        String country = iso3Country == null ? "" : iso3Country;
        try {
            // TtsEngines.parseLocaleString maps ISO-3 country codes to ISO-2 and then requires
            // both ISO-3 lookups to succeed; mirror that.
            Locale check = new Locale(iso3Language, toIso2Country(country));
            check.getISO3Language();
            check.getISO3Country();
        } catch (Throwable notParseable) {
            return;
        }
        out.add(country.isEmpty() ? iso3Language : iso3Language + "-" + country);
    }

    private static String toIso2Country(String country) {
        if (country.length() != 3) {
            return country;
        }
        for (String iso2 : Locale.getISOCountries()) {
            try {
                if (country.equalsIgnoreCase(new Locale("", iso2).getISO3Country())) {
                    return iso2;
                }
            } catch (Throwable ignored) {
            }
        }
        return country;
    }
}

