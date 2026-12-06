package com.gathin.tvhome;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.os.LocaleList;

import java.util.Locale;

abstract class LauncherActivity extends Activity {
    enum Language {
        ENGLISH("en", "English"),
        SIMPLIFIED_CHINESE("zh-CN", "简体中文"),
        TRADITIONAL_CHINESE("zh-TW", "繁體中文"),
        RUSSIAN("ru", "Русский"),
        SYSTEM("", null);

        static final String KEY = "language";
        final String tag;
        private final String nativeName;

        Language(String tag, String nativeName) {
            this.tag = tag;
            this.nativeName = nativeName;
        }

        String label(Context context) {
            return nativeName == null ? context.getString(R.string.language_system) : nativeName;
        }
    }

    private Language language;

    @Override
    protected void attachBaseContext(Context base) {
        String tag = base.getSharedPreferences(Config.SETTINGS_NAME, MODE_PRIVATE)
                .getString(Language.KEY, Language.ENGLISH.tag);
        language = Language.ENGLISH;
        for (Language candidate : Language.values()) {
            if (candidate.tag.equals(tag)) {
                language = candidate;
                break;
            }
        }
        if (language != Language.SYSTEM) {
            Configuration config = new Configuration();
            config.setLocales(new LocaleList(Locale.forLanguageTag(language.tag)));
            base = base.createConfigurationContext(config);
        }
        super.attachBaseContext(base);
    }

    final Language selectedLanguage() {
        return language;
    }
}
